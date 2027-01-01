/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.transport.Cancellable;

/**
 * A network without a node, for the plan and the tests: an edition can be fetched a fixed time
 * after its insert started, and the insert completes later. It says nothing about the latency of
 * the real network: its times are assumptions, only good for counting the requests of a run.
 */
final class SimulatedNetwork implements Transport {

	/** The medians of the first measurement, epic #1 section 2, in real time. */
	static final long RECEPTION = 18 * 1000;
	static final long INSERT = 74 * 1000;

	/** How long a request takes: an assumption, never measured. */
	static final long REQUEST = 2 * 1000;

	/** How long a look in the datastore takes. */
	static final long LOCAL = 5;

	private final EngineExecutor executor;

	/** The data by {@link #keyOf(String)}, and since when it can be fetched. */
	private final Map<String, byte[]> data = new HashMap<String, byte[]>();
	private final Map<String, Long> availableFrom = new HashMap<String, Long>();

	/** The keys requested before: once available, ULPR brings them to the datastore. */
	private final Set<String> requested = new HashSet<String>();

	/** The keys which are inserted but never found, for the tests. */
	final Set<String> lost = new HashSet<String>();

	/** The results of the next inserts, by key, for the tests: a failure code of fred. */
	final Map<String, Integer> insertFailures = new HashMap<String, Integer>();

	SimulatedNetwork(EngineExecutor executor) {
		this.executor = executor;
	}

	/**
	 * The part which the insert URI and the request URI of an SSK have in common: the crypto key
	 * and the document name. Each member has a crypto key of its own.
	 */
	static String keyOf(String uri) {
		String[] parts = uri.split(",", 3);
		return parts.length < 3 ? uri : parts[1] + uri.substring(uri.indexOf('/'));
	}

	@Override public Cancellable insert(String insertURI, byte[] bytes, final Callback callback) {
		String uri = keyOf(insertURI);
		final Integer failure = insertFailures.remove(uri);
		if(failure == null) {
			byte[] old = data.put(uri, bytes);
			if(old != null && !Arrays.equals(old, bytes))
				throw new IllegalStateException("Collision at " + uri);
			if(!availableFrom.containsKey(uri))
				availableFrom.put(uri, executor.currentTimeMillis() + RECEPTION);
		}
		return done(callback, INSERT, new Outcome(failure == null ? Outcome.SUCCESS : failure,
			false, null));
	}

	@Override public Cancellable fetch(String requestURI, FetchKind kind, Callback callback) {
		String uri = keyOf(requestURI);
		Long from = availableFrom.get(uri);
		boolean found = from != null && from <= executor.currentTimeMillis()
			&& !lost.contains(uri);
		boolean local = kind == FetchKind.LOCAL_EDITION;
		if(local)
			found &= requested.contains(uri);
		else
			requested.add(uri);
		return done(callback, local ? LOCAL : REQUEST, found
			? new Outcome(Outcome.SUCCESS, false, data.get(uri))
			: new Outcome(Outcome.GET_DATA_NOT_FOUND, false, null));
	}

	private Cancellable done(final Callback callback, long delay, final Outcome outcome) {
		return executor.schedule(new Runnable() {
			@Override public void run() {
				callback.onDone(outcome);
			}
		}, delay);
	}
}
