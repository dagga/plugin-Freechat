/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.IOException;
import java.util.Locale;

import freenet.crypt.DSAPublicKey;
import freenet.keys.SSKBlock;

/**
 * What a run will cost, found by running it on a {@link SimulatedNetwork}: the real run has the
 * same schedule, but its requests depend on the real latencies and losses.
 */
final class Plan {

	/** An arbitrary time for the simulated clock: 2026-01-01 00:00:00 UTC. */
	private static final long CLOCK_START = 1767225600000L;

	/** The insert of an edition inserts its block once, then twice again
	 *  (ExtraInsertsSingleBlock). */
	private static final int BLOCKS_PER_INSERT = 3;

	/** What a node sends to the next one for an SSK insert, without the overhead of the
	 *  messages. */
	private static final long BYTES_PER_BLOCK = SSKBlock.DATA_LENGTH
		+ SSKBlock.TOTAL_HEADERS_LENGTH + DSAPublicKey.PADDED_SIZE;

	private final Settings settings;
	final Recorder recorder;
	final long duration;

	Plan(Settings settings) {
		this.settings = settings;
		SimulatedExecutor executor = new SimulatedExecutor(CLOCK_START);
		SimulatedNetwork network = new SimulatedNetwork(executor);
		try {
			recorder = new Recorder(settings, CLOCK_START, null);
		} catch(IOException e) {
			throw new IllegalStateException(e); // It writes nothing.
		}
		final SimulatedExecutor finalExecutor = executor;
		new Run(settings, executor, network, network, recorder, new Runnable() {
			@Override public void run() {
				finalExecutor.shutdown();
			}
		}).start();
		executor.runUntil(Long.MAX_VALUE);
		duration = executor.currentTimeMillis() - CLOCK_START;
	}

	/** Bounds the real run: at most about twice the plan, and never more than these limits. */
	void setCeilings(long maxInserts, long maxRequests, long maxDuration) {
		settings.maxInserts = Math.min(maxInserts, 2 * recorder.getInserts() + 20);
		settings.maxRequests = Math.min(maxRequests, 2 * recorder.getRequests() + 100);
		settings.maxDuration = maxDuration;
	}

	private static String hours(long millis) {
		return String.format(Locale.ROOT, "%d h %02d min", millis / 3600000,
			millis / 60000 % 60);
	}

	String format() {
		double minutes = duration / 60000.0;
		long blocks = recorder.getInserts() * BLOCKS_PER_INSERT;
		StringBuilder text = new StringBuilder("PLAN: an estimate, not a measurement\n");
		text.append(String.format(Locale.ROOT,
			"Members: %d, each with its own throwaway key; messages: %d; seed: %d%n",
			settings.streams.size(), settings.messageCount(), settings.seed));
		text.append(String.format(Locale.ROOT, "Author: %s%nReader: %s%n",
			settings.overlap ? "overlapping inserts, follow-up counted from the start of the insert"
				: "as the plugin, one insert at a time, follow-up counted from its end",
			settings.lookAhead ? "also requests the edition after the awaited one in each round"
				: "as the plugin, requests the awaited edition only"));
		text.append(settings.localChecks
			? "  looks in the datastore between two rounds, which sends nothing"
				+ (settings.lookAhead ? ", for these two editions\n" : "\n")
			: "  WITHOUT the looks of the plugin in the datastore between two rounds\n");
		text.append(String.format(Locale.ROOT,
			"Duration: about %s, at most %s if messages are lost or inserts fail%n",
			hours(duration), hours(Math.min(settings.maxDuration,
				settings.lastSendTime() + 2 * settings.grace))));
		text.append(String.format(Locale.ROOT,
			"Author node: %d inserts of editions, %.1f per minute, at most %d in a minute,"
				+ " at most %d at the same time%n", recorder.getInserts(),
			recorder.getInserts() / minutes, recorder.getMaxInsertsPerMinute(),
			recorder.getMaxRunningInserts()));
		text.append(String.format(Locale.ROOT,
			"  = %d SSK blocks with fred's 2 extra inserts, %.1f MiB sent to the first node of"
				+ " each path; the texts of the editions are %.1f KiB%n", blocks,
			blocks * BYTES_PER_BLOCK / 1048576.0, recorder.getEditionBytes() / 1024.0));
		text.append(String.format(Locale.ROOT,
			"Subscriber node: %d requests of an SSK, %.1f per minute, at most %d in a minute%n",
			recorder.getRequests(), recorder.getRequests() / minutes,
			recorder.getMaxRequestsPerMinute()));
		int members = settings.streams.size();
		if(members > 1 && settings.streams.get(0).room == settings.streams.get(1).room) {
			text.append(String.format(Locale.ROOT,
				"In a real room of %d nodes, each node would send 1/%d of these inserts and %d/%d of"
					+ " these requests.%n", members, members, members - 1, members));
		}
		text.append(String.format(Locale.ROOT,
			"Hard limits: %d inserts, %d requests. The run stops instead of exceeding them.%n",
			settings.maxInserts, settings.maxRequests));
		if(recorder.getInserts() > settings.maxInserts
				|| recorder.getRequests() > settings.maxRequests
				|| duration > settings.maxDuration)
			text.append("WARNING: the plan exceeds the limits, the run will not be complete.\n");
		text.append(String.format(Locale.ROOT,
			"Assumed for the count only: an edition can be fetched after %d s, its insert ends"
				+ " after %d s%n(medians of epic #1), a request takes %d s (a guess), and nothing"
				+ " is lost.%n", SimulatedNetwork.RECEPTION / 1000, SimulatedNetwork.INSERT / 1000,
			SimulatedNetwork.REQUEST / 1000));
		return text.toString();
	}
}
