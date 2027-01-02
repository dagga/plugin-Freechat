/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import freenet.keys.FreenetURI;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.EditionInserter;
import plugins.Freechat.transport.LatestEditionLookup;
import plugins.Freechat.transport.TransportFailure;

/**
 * A network for the tests which join the publishing and the reading sides: what one node inserts,
 * the other one can fetch some time later. It has what matters to the engine:
 * <ul>
 * <li>an edition can be fetched some time after its insert started, and its insert ends later;
 *     with varying times, the editions arrive out of order;</li>
 * <li>a request which finds nothing fails after some time, or ends at once if its edition arrives
 *     meanwhile. It sets ULPR: once the edition arrives, it is in the datastore of the node which
 *     requested it, and never otherwise;</li>
 * <li>an insert under a used key succeeds with the same data, and collides with other data.</li>
 * </ul>
 * The times and the rates of failures are fields which the test sets; the seed gives the draws.
 * The default times are the medians of doc/measurements.md section 8.
 */
final class SimulatedFreenet implements EditionInserter {

	static final long SECOND = 1000;

	/** An insert started, and what became of it. */
	static final class Attempt {
		final long edition;
		final String key;
		final byte[] data;
		final long start;
		/** Null while it runs, if it succeeded, or if it was cancelled. */
		TransportFailure.Kind failure;
		boolean running = true;

		Attempt(long edition, String key, byte[] data, long start) {
			this.edition = edition;
			this.key = key;
			this.data = data;
			this.start = start;
		}
	}

	/** An edition which reached the network. */
	private static final class Stored {
		final byte[] data;
		final long arrival;

		Stored(byte[] data, long arrival) {
			this.data = data;
			this.arrival = arrival;
		}
	}

	/** From the start of an insert until the edition can be fetched, and how much it varies. */
	long reception = 23 * SECOND;
	long receptionJitter = 0;
	/** From the start of an insert to its end, and how much it varies. */
	long insertDuration = 57 * SECOND;
	long insertJitter = 0;
	/** How long a request which finds nothing takes, and one which finds its edition. */
	long requestDuration = 10 * SECOND;
	long foundDuration = SECOND;
	/** The rates of the editions never found, of the inserts which fail, and of the requests which
	 *  end with an overload after {@link #overloadDuration}. */
	double lostRate = 0;
	double insertFailureRate = 0;
	double overloadRate = 0;
	long overloadDuration = 24 * SECOND;

	private final EngineExecutor executor;
	private final Random random;
	/** The IDs of the members, by the routing key of their URIs: the insert URI gives another
	 *  one than the request URI. */
	private final Map<String, String> ids = new HashMap<String, String>();
	private final Map<String, Stored> network = new HashMap<String, Stored>();
	private boolean lastWasLost = false;

	final List<Attempt> attempts = new ArrayList<Attempt>();
	/** The editions which no request finds, by key: at most one in a row. */
	final Set<String> lost = new HashSet<String>();
	int requests = 0;
	int overloads = 0;

	SimulatedFreenet(EngineExecutor executor, long seed) {
		this.executor = executor;
		random = new Random(seed);
	}

	void addMember(String id, FreenetURI insertURI, FreenetURI requestURI) {
		ids.put(name(insertURI), id);
		ids.put(name(requestURI), id);
	}

	private static String name(FreenetURI uri) {
		return uri.toString().split("/", 2)[0];
	}

	String key(FreenetURI identity, String room, long edition) {
		String id = ids.get(name(identity));
		if(id == null)
			throw new AssertionError("Unknown identity: " + identity);
		return id + " " + room + " " + edition;
	}

	private long now() {
		return executor.elapsedMillis();
	}

	private boolean draw(double rate) {
		return random.nextDouble() < rate;
	}

	private long vary(long time, long jitter) {
		return time - jitter + (long) (2 * jitter * random.nextDouble());
	}

	/** The data of an edition which reached the network and is not lost, or null. */
	byte[] findable(String key) {
		Stored stored = network.get(key);
		return stored == null || lost.contains(key) ? null : stored.data;
	}

	// Inserts --------------------------------------------------------------------------------

	@Override public Cancellable insert(FreenetURI identity, String room, long edition,
			byte[] data, boolean isPresenceEdition, final Callback callback) {
		String key = key(identity, room, edition);
		final Attempt attempt = new Attempt(edition, key, data, now());
		attempts.add(attempt);
		Stored old = network.get(key);
		final TransportFailure.Kind failure;
		if(old != null && !Arrays.equals(old.data, data))
			failure = TransportFailure.Kind.COLLISION;
		else
			failure = draw(insertFailureRate) ? TransportFailure.Kind.TRANSIENT : null;
		// An insert which fails may have reached the network all the same.
		if(old == null && (failure == null || draw(0.5))) {
			network.put(key, new Stored(data, now() + vary(reception, receptionJitter)));
			lastWasLost = !lastWasLost && draw(lostRate);
			if(lastWasLost)
				lost.add(key);
		}
		final Cancellable end = executor.schedule(new Runnable() {
			@Override public void run() {
				attempt.running = false;
				attempt.failure = failure;
				if(failure == null)
					callback.onInserted(executor.currentTimeMillis());
				else
					callback.onFailed(new TransportFailure(failure, "simulated"));
			}
		}, vary(insertDuration, insertJitter) / (failure == null ? 1 : 2));
		return new Cancellable() {
			@Override public void cancel() {
				attempt.running = false;
				end.cancel();
			}
		};
	}

	/** The inserts which run now. */
	int running() {
		int count = 0;
		for(Attempt attempt : attempts)
			if(attempt.running)
				count++;
		return count;
	}

	// Requests -------------------------------------------------------------------------------

	/** One node which requests: it has a datastore of its own. */
	final class Node implements EditionFetcher, LatestEditionLookup {
		/** The keys requested on the network, which ULPR brings to the datastore. */
		private final Set<String> requested = new HashSet<String>();

		@Override public Cancellable fetch(FreenetURI identity, String room, final long edition,
				final EditionFetcher.Callback callback) {
			requests++;
			final String key = key(identity, room, edition);
			if(!isLocal(key) && draw(overloadRate)) {
				overloads++;
				return executor.schedule(new Runnable() {
					@Override public void run() {
						callback.onFailed(edition, new TransportFailure(
							TransportFailure.Kind.TRANSIENT, "simulated overload"));
					}
				}, overloadDuration);
			}
			long duration = isLocal(key) ? 1 : foundDuration;
			requested.add(key);
			return wait(key, edition, now() + Math.max(duration, requestDuration), duration,
				callback);
		}

		/** Ends the request once the edition is there, at the deadline at the latest. */
		private Cancellable wait(final String key, final long edition, final long deadline,
				long delay, final EditionFetcher.Callback callback) {
			final Cancellable[] timer = new Cancellable[1];
			Runnable look = new Runnable() {
				@Override public void run() {
					byte[] data = arrived(key);
					if(data != null)
						callback.onFetched(edition, data);
					else if(now() >= deadline)
						callback.onNotFound(edition);
					else
						timer[0] = executor.schedule(this, Math.min(100, deadline - now()));
				}
			};
			timer[0] = executor.schedule(look, delay);
			return new Cancellable() {
				@Override public void cancel() {
					timer[0].cancel();
				}
			};
		}

		private byte[] arrived(String key) {
			Stored stored = network.get(key);
			return stored == null || lost.contains(key) || stored.arrival > now() ? null
				: stored.data;
		}

		private boolean isLocal(String key) {
			return requested.contains(key) && arrived(key) != null;
		}

		@Override public Cancellable fetchLocally(FreenetURI identity, String room,
				final long edition, final EditionFetcher.Callback callback) {
			final String key = key(identity, room, edition);
			return executor.schedule(new Runnable() {
				@Override public void run() {
					if(isLocal(key))
						callback.onFetched(edition, arrived(key));
					else
						callback.onNotFound(edition);
				}
			}, 5);
		}

		/** Finds the latest edition which can be fetched, as the date hints would allow. */
		@Override public Cancellable lookUp(final FreenetURI identity, final String room,
				final long from, long timeout, final LatestEditionLookup.Callback callback) {
			return executor.schedule(new Runnable() {
				@Override public void run() {
					String prefix = key(identity, room, 0);
					prefix = prefix.substring(0, prefix.length() - 1);
					TreeMap<Long, String> editions = new TreeMap<Long, String>();
					for(String key : network.keySet())
						if(key.startsWith(prefix) && arrived(key) != null)
							editions.put(Long.parseLong(key.substring(prefix.length())), key);
					if(editions.isEmpty() || editions.lastKey() < from)
						callback.onNoneFound();
					else {
						requested.add(editions.lastEntry().getValue());
						callback.onFound(editions.lastKey());
					}
				}
			}, requestDuration);
		}
	}
}
