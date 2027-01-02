/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.net.MalformedURLException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import freenet.client.async.USKDateHint;
import freenet.keys.ClientSSK;
import freenet.keys.FreenetURI;
import freenet.keys.USK;
import freenet.support.Logger;

/**
 * {@link LatestEditionLookup} made of single SSK requests of {@link FredEditionFetcher}: real
 * time, one try each, as the requests of editions.
 *
 * <h3>Why not fred's USK lookup</h3>
 * Fred's one-shot {@code USKFetcher} does not fit:
 * <ul>
 * <li>from edition 0 it requests editions 1 to 3 only, never edition 0, so it misses a newcomer
 * who has published one edition;</li>
 * <li>a date hint which it finds only starts a separate bulk request, and the lookup may end
 * with "none found" before the hinted edition is requested;</li>
 * <li>it counts every failure as "data not found", "route not found" included, so a node with few
 * peers finds nothing;</li>
 * <li>from a hint it walks forward 3 editions at a time, while a member present all day inserts
 * 144 presence editions per day and room.</li>
 * </ul>
 *
 * <h3>The search</h3>
 * <ol>
 * <li>The four date hints of the room USK for the current year, month, week and day, inserted by
 * {@link FredEditionInserter}, are requested at once. Each holds an edition number.</li>
 * <li>Starting point: the highest hinted edition which is at least {@code fromEdition} and exists,
 * then the lower ones, then {@code fromEdition} itself. If none of them exists, the lookup ends
 * with "none found": in particular, from edition 0, only when edition 0 is not found.</li>
 * <li>Exponential search: from the latest edition found, editions +1, +2, +4... are requested
 * until one is not found.</li>
 * <li>Binary search between the latest edition found and the first one not found.</li>
 * </ol>
 * This takes about 2 log2(n) requests for n editions after the starting point, at most
 * {@link #MAX_PROBES}. It assumes that the editions have no gaps, as {@link EditionInserter}
 * asks. With a gap, it still gives an edition which exists, but maybe not the latest one: the
 * room engine then requests the next ones as usual.
 *
 * A request of an edition which fails other than by "not found" (for example "route not found")
 * ends the lookup with {@link Callback#onFailed}. A date hint which cannot be fetched is only
 * missing.
 */
final class FredLatestEditionLookup implements LatestEditionLookup {

	/**
	 * The largest number of requests of editions in one lookup. Exponential then binary search over
	 * 2^30 editions takes about 60.
	 */
	static final int MAX_PROBES = 64;

	/** The exponential search does not jump further than this. */
	private static final long MAX_STEP = 1L << 30;

	private final FredNode node;

	private final FredEditionFetcher fetcher;

	private final RequestSet requests;

	FredLatestEditionLookup(FredNode node, FredEditionFetcher fetcher, RequestSet requests) {
		this.node = node;
		this.fetcher = fetcher;
		this.requests = requests;
	}

	@Override
	public Cancellable lookUp(FreenetURI identityRequestURI, String room, long fromEdition,
			long timeoutMillis, Callback callback) {
		if(callback == null)
			throw new NullPointerException("callback");
		if(timeoutMillis <= 0)
			throw new IllegalArgumentException("Timeout not positive: " + timeoutMillis);
		USK usk;
		try {
			usk = USK.create(RoomKeys.roomUSK(identityRequestURI, room, fromEdition));
		} catch(MalformedURLException e) {
			throw new IllegalArgumentException("Not the request URI of a WoT identity: "
				+ identityRequestURI, e);
		}
		Lookup lookup = new Lookup(usk, callback);
		lookup.start(timeoutMillis);
		return lookup;
	}

	/**
	 * Parses a date hint as fred writes it, {@code USKDateHint.getData()}: "HINT", the edition
	 * and the date, on three lines. It reads it as fred's USKFetcher does.
	 *
	 * @return The edition, or -1 if the data is not a valid hint or if the edition is after
	 * 	{@link EditionFetcher#MAX_EDITION}.
	 */
	static long parseDateHint(byte[] data) {
		String[] lines = new String(data, StandardCharsets.UTF_8).split("\n");
		if(lines.length < 3 || !lines[0].startsWith("HINT"))
			return -1;
		try {
			long edition = Long.parseLong(lines[1]);
			return edition >= 0 && edition <= EditionFetcher.MAX_EDITION ? edition : -1;
		} catch(NumberFormatException e) {
			return -1;
		}
	}

	private final class Lookup extends FredRequest {

		private final USK usk;

		private final long fromEdition;

		private final Callback callback;

		/** The timeout and the requests started, to cancel them at the end. Guarded by this. */
		private final List<Cancellable> running = new ArrayList<Cancellable>();

		/** The hints not answered yet. Guarded by this. */
		private int hintsPending;

		/** The hinted editions from {@link #fromEdition} on. Guarded by this. */
		private final List<Long> hints = new ArrayList<Long>();

		/** The editions to try as the starting point, by preference. Guarded by this. */
		private final List<Long> startCandidates = new ArrayList<Long>();

		/** The latest edition found, or -1. Guarded by this. */
		private long found = -1;

		/** The first edition known to be missing after {@link #found}, or -1 while the exponential
		 *  search has not found one. Guarded by this. */
		private long missing = -1;

		/** The next jump of the exponential search. Guarded by this. */
		private long step = 1;

		/** Guarded by this. */
		private int probes = 0;

		Lookup(USK usk, Callback callback) {
			super(requests);
			this.usk = usk;
			this.fromEdition = usk.suggestedEdition;
			this.callback = callback;
		}

		void start(long timeoutMillis) {
			keep(node.schedule(new Runnable() {
				@Override public void run() {
					onTimeout();
				}
			}, timeoutMillis));
			ClientSSK[] hintKeys = USKDateHint.now().getRequestURIs(usk);
			synchronized(this) {
				hintsPending = hintKeys.length;
			}
			for(ClientSSK key : hintKeys)
				keep(fetcher.fetchKey(key.getURI(), -1, new HintCallback()));
		}

		/** Records a request to cancel at the end, or cancels it if the lookup has ended. */
		private void keep(Cancellable request) {
			synchronized(this) {
				if(!isFinished()) {
					running.add(request);
					return;
				}
			}
			request.cancel();
		}

		/** Cancels the timeout and the requests. */
		private void stopAll() {
			List<Cancellable> toCancel;
			synchronized(this) {
				toCancel = new ArrayList<Cancellable>(running);
				running.clear();
			}
			for(Cancellable request : toCancel)
				request.cancel();
		}

		@Override
		void onCancelledByFreechat() {
			stopAll();
		}

		private void onTimeout() {
			if(!finish())
				return;
			long latest;
			synchronized(this) {
				latest = found;
			}
			Logger.normal(this, "Lookup of " + usk + " timed out, latest edition found: " + latest);
			// The callback first: stopping the requests calls fred, which may fail.
			callback.onTimedOut(latest);
			stopAll();
		}

		private void onHint(long hint) {
			List<Long> candidates;
			synchronized(this) {
				if(hint >= fromEdition && !hints.contains(hint))
					hints.add(hint);
				if(--hintsPending > 0 || isFinished())
					return;
				Collections.sort(hints, Collections.<Long>reverseOrder());
				startCandidates.addAll(hints);
				if(!startCandidates.contains(fromEdition))
					startCandidates.add(fromEdition);
				candidates = startCandidates;
			}
			if(Logger.shouldLog(Logger.LogLevel.MINOR, this))
				Logger.minor(this, "Lookup of " + usk + ", starting points: " + candidates);
			probeNext();
		}

		/** Requests the next edition of the search, or ends it. */
		private void probeNext() {
			long edition;
			boolean noneFound = false;
			boolean done = false;
			synchronized(this) {
				if(isFinished())
					return;
				if(found < 0) {
					if(startCandidates.isEmpty())
						noneFound = true;
					edition = noneFound ? -1 : startCandidates.get(0);
				} else if(probes >= MAX_PROBES || found >= EditionFetcher.MAX_EDITION) {
					done = true;
					edition = -1;
				} else if(missing < 0) {
					edition = Math.min(found + step, EditionFetcher.MAX_EDITION);
				} else if(missing - found <= 1) {
					done = true;
					edition = -1;
				} else {
					edition = found + (missing - found) / 2;
				}
				if(edition >= 0)
					probes++;
			}
			if(noneFound) {
				if(finish()) {
					stopAll();
					callback.onNoneFound();
				}
			} else if(done) {
				long latest;
				synchronized(this) {
					latest = found;
				}
				if(finish()) {
					stopAll();
					callback.onFound(latest);
				}
			} else {
				Cancellable probe;
				try {
					probe = fetcher.fetchKey(usk.getSSK(edition).getURI(), edition,
						new ProbeCallback());
				} catch(IllegalStateException e) {
					return; // Terminated meanwhile: the lookup was cancelled.
				}
				keep(probe);
			}
		}

		private void onProbeFound(long edition) {
			synchronized(this) {
				if(found < 0) {
					step = 1;
				} else if(missing < 0) {
					step = Math.min(step * 2, MAX_STEP);
				}
				found = Math.max(found, edition);
			}
			probeNext();
		}

		private void onProbeNotFound(long edition) {
			synchronized(this) {
				if(found < 0)
					startCandidates.remove(Long.valueOf(edition));
				else if(missing < 0 || edition < missing)
					missing = edition;
			}
			probeNext();
		}

		private void onProbeFailed(TransportFailure failure) {
			if(!finish())
				return;
			Logger.normal(this, "Lookup of " + usk + " failed: " + failure);
			callback.onFailed(failure);
			stopAll();
		}

		private final class HintCallback implements EditionFetcher.Callback {
			@Override public void onFetched(long edition, byte[] data) {
				long hint = parseDateHint(data);
				if(hint < 0)
					Logger.normal(this, "Invalid date hint for " + usk);
				onHint(hint);
			}

			@Override public void onNotFound(long edition) {
				onHint(-1);
			}

			@Override public void onFailed(long edition, TransportFailure failure) {
				onHint(-1);
			}
		}

		private final class ProbeCallback implements EditionFetcher.Callback {
			@Override public void onFetched(long edition, byte[] data) {
				onProbeFound(edition);
			}

			@Override public void onNotFound(long edition) {
				onProbeNotFound(edition);
			}

			@Override public void onFailed(long edition, TransportFailure failure) {
				onProbeFailed(failure);
			}
		}
	}
}
