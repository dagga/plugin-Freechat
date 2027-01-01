/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import plugins.Freechat.transport.Cancellable;

/** The schedules of the author and of the reader, on a simulated clock and network. */
public final class RunTest {

	private static final long START = 1767225600000L;

	@Rule public final TemporaryFolder folder = new TemporaryFolder();

	private final Settings settings = new Settings();
	private final SimulatedExecutor executor = new SimulatedExecutor(START);
	private final SimulatedNetwork network = new SimulatedNetwork(executor);
	private int runs = 0;
	private String endReason;
	private Recorder recorder;

	/** The events of a run: time, event, member, edition, kind, message, duration, code. */
	private List<String[]> run(Transport author) throws IOException {
		return run(author, network);
	}

	private List<String[]> run(Transport author, Transport reader) throws IOException {
		Path directory = folder.getRoot().toPath().resolve("run-" + runs++);
		final Run[] run = new Run[1];
		try(Recorder recorder = new Recorder(settings, executor.currentTimeMillis(),
				directory)) {
			this.recorder = recorder;
			run[0] = new Run(settings, executor, author, reader, recorder, new Runnable() {
				@Override public void run() {
					endReason = run[0].getEndReason();
				}
			});
			run[0].start();
			executor.runUntil(executor.currentTimeMillis() + 48 * 3600 * 1000L);
			recorder.writeResults(executor.currentTimeMillis(), new ArrayList<String>());
		}
		List<String[]> events = new ArrayList<String[]>();
		for(String line : Files.readAllLines(directory.resolve("events.csv"),
				StandardCharsets.UTF_8))
			events.add(line.split(",", -1));
		return events.subList(1, events.size());
	}

	private static List<String[]> select(List<String[]> events, String event, String kind) {
		List<String[]> selected = new ArrayList<String[]>();
		for(String[] fields : events)
			if(fields[1].equals(event) && (kind == null || fields[4].equals(kind)))
				selected.add(fields);
		return selected;
	}

	private static long time(String[] event) {
		return Long.parseLong(event[0]);
	}

	private static void assertBetween(long min, long max, long value) {
		assertTrue(value + " is not from " + min + " to " + max, value >= min && value <= max);
	}

	/** One member which joins at once and sends one message after the given time. */
	private void addOneMessage(long sendTime) {
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, new long[] { sendTime }));
	}

	/** Loses the edition of the given number: the inserts succeed, but nobody finds it. */
	private Transport losing(final int edition) {
		return new Transport() {
			@Override public Cancellable insert(String uri,
					byte[] data, Callback callback) {
				if(uri.endsWith("-" + edition))
					network.lost.add(SimulatedNetwork.keyOf(uri));
				return network.insert(uri, data, callback);
			}

			@Override public Cancellable fetch(String uri,
					FetchKind kind, Callback callback) {
				throw new AssertionError("The author fetches nothing");
			}
		};
	}

	@Test public void authorFollowsTheProtocol() throws IOException {
		addOneMessage(300000);
		List<String[]> events = run(network);
		assertEquals("complete", endReason);
		List<String[]> inserts = select(events, "insert-start", null);
		assertEquals("presence", inserts.get(0)[4]);
		assertEquals("Joins at once", 0, time(inserts.get(0)));
		assertEquals("message", inserts.get(1)[4]);
		assertBetween(302000, 308000, time(inserts.get(1)));
		assertEquals("follow-up", inserts.get(2)[4]);
		// As the plugin: from the end of the insert.
		assertBetween(20000, 30000,
			time(inserts.get(2)) - time(inserts.get(1)) - SimulatedNetwork.INSERT);
	}

	@Test public void overlappingAuthorCountsFromTheStart() throws IOException {
		settings.overlap = true;
		addOneMessage(300000);
		List<String[]> inserts = select(run(network), "insert-start", null);
		assertBetween(20000, 30000, time(inserts.get(2)) - time(inserts.get(1)));
		assertEquals("One follow-up only", 1, count(inserts, "follow-up"));
	}

	private static int count(List<String[]> inserts, String kind) {
		int count = 0;
		for(String[] insert : inserts)
			if(insert[4].equals(kind))
				count++;
		return count;
	}

	/** The largest number of inserts running at the same time. */
	private static int maxRunning(List<String[]> events) {
		int running = 0;
		int max = 0;
		for(String[] event : events) {
			if(event[1].equals("insert-start"))
				max = Math.max(max, ++running);
			else if(event[1].equals("insert-end"))
				running--;
		}
		return max;
	}

	@Test public void onlyTheOverlappingAuthorOverlaps() throws IOException {
		settings.addIsolatedStream("20s", 0, 20000, 30);
		assertEquals(1, maxRunning(run(network)));
		settings.overlap = true;
		assertTrue(maxRunning(run(network)) > 1);
	}

	@Test public void presenceEditionsAndProbe() throws IOException {
		addOneMessage(3600000);
		List<String[]> presence = select(run(network), "insert-start", "presence");
		for(int i = 1; i < presence.size() - 1; i++)
			assertBetween(9 * 60000, 11 * 60000,
				time(presence.get(i)) - time(presence.get(i - 1)) - SimulatedNetwork.INSERT);
	}

	@Test public void overlappingPresenceCountsFromTheStart() throws IOException {
		settings.overlap = true;
		addOneMessage(4 * 3600000);
		List<String[]> presence = select(run(network), "insert-start", "presence");
		assertTrue(presence.size() > 15);
		for(int i = 1; i < presence.size() - 1; i++)
			assertBetween(9 * 60000, 11 * 60000,
				time(presence.get(i)) - time(presence.get(i - 1)));
	}

	@Test public void readerIsFasterInAnActiveRoom() throws IOException {
		settings.localChecks = false; // A message found between two rounds moves the next one.
		addOneMessage(1800000);
		List<String[]> events = run(network);
		long received = time(select(events, "received", null).get(0));
		long last = -1;
		int idle = 0;
		int active = 0;
		for(String[] request : select(events, "request-end", "next")) {
			long start = time(request) - Long.parseLong(request[6]);
			boolean found = request[7].equals("0");
			if(last != -1 && start < received) {
				assertBetween(60000, 120000, start - last);
				idle++;
			} else if(last != -1) {
				assertBetween(20000, 30000, start - last);
				active++;
			}
			// After an edition the next one is requested at once: no interval to check.
			last = found ? -1 : time(request);
		}
		assertTrue(idle > 10);
		assertTrue(active > 2);
	}

	@Test public void insertsFallAnywhereInTheRoundsOfTheReader() throws IOException {
		settings.addIsolatedStream("15m", 0, 15 * 60000, 200);
		run(network);
		int[] quarters = new int[4];
		List<String> lines = Files.readAllLines(folder.getRoot().toPath()
			.resolve("run-0/messages.csv"), StandardCharsets.UTF_8);
		for(String line : lines.subList(1, lines.size())) {
			long phase = Long.parseLong(line.split(",")[6]);
			quarters[(int)Math.min(3, phase / 22500)]++;
		}
		for(int count : quarters)
			assertTrue(Arrays.toString(quarters), count >= 20);
	}

	/** An edition which ULPR brought is read before the next round, and no request is added. */
	@Test public void localChecksFindWhatArrivedWithoutMoreRequests() throws IOException {
		settings.addIsolatedStream("15m", 0, 15 * 60000, 40);
		checkLocalGain();
		settings.overlap = true;
		settings.lookAhead = true;
		checkLocalGain();
	}

	private void checkLocalGain() throws IOException {
		double[] latency = new double[2];
		long[] requests = new long[2];
		for(int i = 0; i < 2; i++) {
			settings.localChecks = i == 1;
			List<String[]> received = select(run(network), "received", null);
			assertEquals(40, received.size());
			for(String[] event : received)
				latency[i] += Long.parseLong(event[6]) / 40000.0;
			requests[i] = recorder.getRequests();
		}
		assertTrue(latency[0] + " s without", latency[0] > 40);
		// 18 s to arrive, then at most 5 s, unless no request was made before.
		assertTrue(latency[1] + " s with", latency[1] < 30);
		assertTrue(requests[0] + " then " + requests[1], requests[1] <= requests[0] * 1.05);
	}

	/** The reader of the plugin only finds a follow-up through the probe after 12 min. */
	@Test public void lostEditionWithoutLookAhead() throws IOException {
		addOneMessage(300000);
		List<String[]> events = run(losing(1));
		assertEquals("complete", endReason);
		String[] received = select(events, "received", null).get(0);
		assertEquals("The follow-up edition", "2", received[3]);
		assertTrue(received[6], Long.parseLong(received[6]) > 7 * 60000);
	}

	@Test public void lostEditionWithLookAhead() throws IOException {
		settings.lookAhead = true;
		settings.overlap = true;
		addOneMessage(300000);
		List<String[]> events = run(losing(1));
		String[] received = select(events, "received", null).get(0);
		assertEquals("The follow-up edition", "2", received[3]);
		assertTrue(received[6], Long.parseLong(received[6]) < 3 * 60000);
	}

	/** The numbers of the editions which the reader looked for in the datastore. */
	private final List<Long> looked = new ArrayList<Long>();

	private final Transport lookingReader = new Transport() {
		@Override public Cancellable insert(String uri, byte[] data, Callback callback) {
			throw new AssertionError("The reader inserts nothing");
		}

		@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
			if(kind == FetchKind.LOCAL_EDITION)
				looked.add(Long.parseLong(uri.substring(uri.lastIndexOf('-') + 1)));
			return network.fetch(uri, kind, callback);
		}
	};

	/** The plugin only looks for the awaited edition: 0, then 1, and never 2 if 1 is lost. */
	@Test public void localChecksLookForTheAwaitedEditionOnly() throws IOException {
		addOneMessage(300000);
		settings.maxDuration = 600000;
		run(losing(1), lookingReader);
		assertEquals(Arrays.asList(0L, 1L), distinct(looked));
	}

	private static List<Long> distinct(List<Long> numbers) {
		return new ArrayList<Long>(new TreeSet<Long>(numbers));
	}

	/** With look-ahead, the follow-up replaces a lost edition without waiting for a round. */
	@Test public void localChecksWithLookAheadFindTheFollowUp() throws IOException {
		settings.lookAhead = true;
		settings.overlap = true;
		addOneMessage(300000);
		List<String[]> events = run(losing(1), lookingReader);
		assertEquals("complete", endReason);
		String[] received = select(events, "received", null).get(0);
		assertEquals("The follow-up edition", "2", received[3]);
		// At most 30 s before the follow-up, 18 s to arrive, two requests and one look.
		assertBetween(38000, 60000, Long.parseLong(received[6]));
		assertEquals("Found between two rounds", 1, countLocalFinds(events, "2"));
		assertTrue("Its message was repeated", select(events, "request-end", "gap").isEmpty());
	}

	/** An edition skipped by a local check is read back if a message is missing, but only in the
	 *  next round: a request at once would tell when the later edition arrived. */
	@Test public void skippedEditionIsReadBackInTheNextRound() throws IOException {
		settings.lookAhead = true;
		settings.overlap = true;
		settings.textBytes = 400; // Two messages fill an edition: the first one is not repeated.
		settings.streams.add(new Settings.Stream("m", "m", 0, 0,
			new long[] { 320000, 332000, 332000 }));
		List<String[]> events = run(losing(1), new Transport() {
			@Override public Cancellable insert(String uri, byte[] data, Callback callback) {
				throw new AssertionError("The reader inserts nothing");
			}

			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				if(uri.endsWith("-3"))
					network.lost.clear(); // 2 was found: 1 arrives too, but late.
				return network.fetch(uri, kind, callback);
			}
		});
		assertEquals("complete", endReason);
		List<String[]> received = select(events, "received", null);
		assertEquals(3, received.size());
		assertEquals("2", received.get(0)[3]);
		assertEquals("2", received.get(1)[3]);
		assertEquals("0", received.get(2)[5]);
		assertEquals("1", received.get(2)[3]);
		assertEquals("Found between two rounds", 1, countLocalFinds(events, "2"));
		String[] gap = select(events, "request-end", "gap").get(0);
		assertEquals("1", gap[3]);
		assertTrue(time(gap) - Long.parseLong(gap[6]) - time(received.get(0)) > 1000);
	}

	private static int countLocalFinds(List<String[]> events, String edition) {
		int count = 0;
		for(String[] find : select(events, "local-find", null))
			if(find[3].equals(edition))
				count++;
		return count;
	}

	@Test public void lostMessageIsCountedAsLost() throws IOException {
		addOneMessage(300000);
		Transport nowhere = new Transport() {
			@Override public Cancellable insert(String uri,
					byte[] data, Callback callback) {
				network.lost.add(SimulatedNetwork.keyOf(uri));
				return network.insert(uri, data, callback);
			}

			@Override public Cancellable fetch(String uri,
					FetchKind kind, Callback callback) {
				throw new AssertionError("The author fetches nothing");
			}
		};
		run(nowhere);
		assertEquals("complete", endReason);
		List<String> lines = Files.readAllLines(folder.getRoot().toPath()
			.resolve("run-0/messages.csv"), StandardCharsets.UTF_8);
		assertTrue(lines.get(1), lines.get(1).endsWith(",lost"));
	}

	@Test public void failedInsertIsTriedAgainAtTheSameEdition() throws IOException {
		addOneMessage(300000);
		final boolean[] failed = new boolean[1];
		List<String[]> events = run(new Transport() {
			@Override public Cancellable insert(String uri,
					byte[] data, Callback callback) {
				if(uri.endsWith("-1") && !failed[0]) {
					failed[0] = true;
					network.insertFailures.put(SimulatedNetwork.keyOf(uri), 5);
				}
				return network.insert(uri, data, callback);
			}

			@Override public Cancellable fetch(String uri,
					FetchKind kind, Callback callback) {
				throw new AssertionError("The author fetches nothing");
			}
		});
		assertEquals("complete", endReason);
		List<String[]> inserts = select(events, "insert-start", "message");
		assertEquals(2, inserts.size());
		assertEquals("1", inserts.get(0)[3]);
		assertEquals("1", inserts.get(1)[3]);
		assertBetween(12000, 18000,
			time(inserts.get(1)) - time(inserts.get(0)) - SimulatedNetwork.INSERT);
		String received = select(events, "received", null).get(0)[6];
		assertTrue("Counted from the first try: " + received, Long.parseLong(received) > 86000);
	}

	@Test public void sameSeedSameSchedule() throws IOException {
		assertEquals(schedule(7), schedule(7));
		assertTrue(!schedule(7).equals(schedule(8)));
	}

	private static String schedule(long seed) {
		Settings settings = new Settings();
		settings.seed = seed;
		settings.addRoom(10, 300000, 3600000);
		settings.addIsolatedStream("15m", 0, 900000, 5);
		StringBuilder text = new StringBuilder();
		for(Settings.Stream stream : settings.streams)
			text.append(stream.joinTime).append(Arrays.toString(stream.sendTimes));
		return text.append(new Plan(settings).format()).toString();
	}

	/** The user approves numbers: not one insert or request more, whatever the variant. */
	@Test public void neverExceedsTheLimits() throws IOException {
		settings.addRoom(10, 60000, 3600000);
		for(boolean variant : new boolean[] { false, true }) {
			settings.overlap = variant;
			settings.lookAhead = variant;
			settings.maxInserts = 50;
			settings.maxRequests = Long.MAX_VALUE;
			endReason = null;
			run(network);
			assertEquals(50, recorder.getInserts());
			assertEquals("limit of 50 inserts reached", endReason);
			settings.maxInserts = Long.MAX_VALUE;
			settings.maxRequests = 100;
			endReason = null;
			run(network);
			assertEquals(100, recorder.getRequests());
			assertEquals("limit of 100 requests reached", endReason);
		}
	}

	@Test public void stopsAtTheMaximumDuration() throws IOException {
		settings.addRoom(2, 60000, 3600000);
		settings.maxDuration = 600000;
		run(network);
		assertEquals("limit of 600 s reached", endReason);
	}
}
