/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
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

	/** The plugin until 2027-01-02. */
	private void asBefore() {
		settings.overlap = false;
		settings.lookAhead = false;
		settings.fixes = false;
	}

	/** One member which joins at once and sends one message after the given time. */
	private void addOneMessage(long sendTime) {
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, new long[] { sendTime }));
	}

	/** Loses the edition of the given number: the inserts succeed, but nobody finds it. */
	private Transport losing(final Long... editions) {
		return new Transport() {
			@Override public Cancellable insert(String uri,
					byte[] data, Callback callback) {
				if(Arrays.asList(editions).contains(editionOf(uri)))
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
		assertBetween(20000, 30000, time(inserts.get(2)) - time(inserts.get(1)));
		assertEquals("One follow-up only", 1, count(inserts, "follow-up"));
	}

	@Test public void followUpCountedFromTheEndWithoutOverlap() throws IOException {
		asBefore();
		addOneMessage(300000);
		List<String[]> inserts = select(run(network), "insert-start", null);
		assertBetween(20000, 30000,
			time(inserts.get(2)) - time(inserts.get(1)) - SimulatedNetwork.INSERT);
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
		assertTrue(maxRunning(run(network)) > 1);
		settings.overlap = false;
		assertEquals(1, maxRunning(run(network)));
	}

	/** As the plugin: a burst of messages never fills more than five inserts. */
	@Test public void insertsInFlightAreLimited() throws IOException {
		settings.textBytes = 400;
		long[] times = new long[20];
		for(int i = 0; i < times.length; i++)
			times[i] = 200000 + 5000 * i;
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, times));
		List<String[]> events = run(network);
		assertEquals("complete", endReason);
		assertEquals(5, maxRunning(events));
		assertEquals(20, select(events, "received", null).size());
		settings.fixes = false;
		assertTrue(maxRunning(run(network)) > 5);
	}

	/** The first edition and a presence edition are alone. */
	@Test public void firstAndPresenceEditionsDoNotOverlap() throws IOException {
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, new long[] { 5000, 4000000 }));
		List<String[]> events = run(network);
		List<String[]> inserts = select(events, "insert-start", null);
		assertEquals(SimulatedNetwork.INSERT, time(inserts.get(1)));
		int running = 0;
		int presences = 0;
		for(String[] event : events) {
			if(event[1].equals("insert-start")) {
				if(event[4].equals("presence")) {
					assertEquals(0, running);
					presences++;
				}
				running++;
			} else if(event[1].equals("insert-end"))
				running--;
		}
		assertTrue(presences > 3);
	}

	/** As the plugin: inserts which were in flight together fail for the same reason. So the second
	 *  failure does not double the delay after the first one. */
	@Test public void oneOutageCountsOnce() throws IOException {
		settings.minFollowUpDelay = 200000; // Nothing else is in flight.
		settings.maxFollowUpDelay = 210000;
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, new long[] { 200000, 209000 }));
		List<String[]> events = run(failingOnce(1L, 2L));
		assertEquals("complete", endReason);
		long first = time(select(events, "insert-start", null).get(1)) + SimulatedNetwork.INSERT;
		long second = time(select(events, "insert-start", null).get(2)) + SimulatedNetwork.INSERT;
		assertTrue(second > first);
		String[] retry = select(events, "insert-start", null).get(3);
		assertEquals("1", retry[3]);
		assertBetween(Math.max(second, first + 12000), Math.max(second, first + 18000),
			time(retry));
	}

	/** But a retry which fails is a new failure. */
	@Test public void delayDoublesWithEachFailedRetry() throws IOException {
		settings.minFollowUpDelay = 1000000;
		settings.maxFollowUpDelay = 1100000;
		addOneMessage(200000);
		List<String[]> inserts =
			select(run(failingOnce(1L, 1L, 1L)), "insert-start", "message");
		assertEquals(4, inserts.size());
		for(int i = 0; i < 3; i++) {
			long delay = time(inserts.get(i + 1)) - time(inserts.get(i))
				- SimulatedNetwork.INSERT;
			assertBetween(12000 << i, 18000 << i, delay);
		}
	}

	/** Even if the insert of the follow-up lasts longer than the interval of the presence. */
	@Test public void presenceWaitsForASlowInsert() throws IOException {
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, new long[] { 200000, 3000000 }));
		List<String[]> events = run(new Transport() {
			@Override public Cancellable insert(final String uri, final byte[] data,
					final Callback callback) {
				return executor.schedule(new Runnable() {
					@Override public void run() {
						network.insert(uri, data, callback);
					}
				}, uri.endsWith("-2") ? 900000 : 0);
			}

			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				throw new AssertionError("The author fetches nothing");
			}
		});
		long end = time(select(events, "insert-end", "follow-up").get(0));
		assertBetween(9 * 60000, 11 * 60000,
			time(select(events, "insert-start", "presence").get(1)) - end);
	}

	/** An author whose inserts of the given editions fail once each. */
	private Transport failingOnce(final Long... editions) {
		final List<Long> left = new ArrayList<Long>(Arrays.asList(editions));
		return new Transport() {
			@Override public Cancellable insert(String uri, byte[] data, Callback callback) {
				if(left.remove(editionOf(uri)))
					network.insertFailures.put(SimulatedNetwork.keyOf(uri), 5);
				return network.insert(uri, data, callback);
			}

			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				throw new AssertionError("The author fetches nothing");
			}
		};
	}

	private static Long editionOf(String uri) {
		return Long.valueOf(uri.substring(uri.lastIndexOf('-') + 1));
	}

	/** As the plugin: after a failure, the inserts in flight end, then the failed editions are
	 *  inserted again one at a time, in order, before anything new. */
	@Test public void failedInsertsAreSettledBeforeAnythingNew() throws IOException {
		settings.streams.add(new Settings.Stream("m", "m", 0, 0,
			new long[] { 200000, 210000, 220000, 290000, 300000 }));
		List<String[]> events = run(failingOnce(1L, 2L));
		assertEquals("complete", endReason);
		assertEquals(5, select(events, "received", null).size());
		List<Long> order = new ArrayList<Long>();
		int running = 0;
		boolean settling = false;
		for(String[] event : events) {
			long edition = event[3].isEmpty() ? -1 : Long.parseLong(event[3]);
			if(event[1].equals("insert-start")) {
				if(settling) {
					assertEquals("Edition " + edition + " is alone", 0, running);
					order.add(edition);
				}
				running++;
			} else if(event[1].equals("insert-end")) {
				running--;
				if(!event[7].equals("0"))
					settling = true;
				else if(order.contains(2L) && edition == 2)
					settling = false;
			}
		}
		assertEquals(Arrays.asList(1L, 2L), order);
	}

	@Test public void presenceEditionsAndProbe() throws IOException {
		addOneMessage(3600000);
		List<String[]> presence = select(run(network), "insert-start", "presence");
		for(int i = 1; i < presence.size() - 1; i++)
			assertBetween(9 * 60000, 11 * 60000,
				time(presence.get(i)) - time(presence.get(i - 1)) - SimulatedNetwork.INSERT);
	}

	@Test public void presenceCountsFromTheStartWithoutTheFixes() throws IOException {
		settings.fixes = false;
		addOneMessage(4 * 3600000);
		List<String[]> presence = select(run(network), "insert-start", "presence");
		assertTrue(presence.size() > 15);
		for(int i = 1; i < presence.size() - 1; i++)
			assertBetween(9 * 60000, 11 * 60000,
				time(presence.get(i)) - time(presence.get(i - 1)));
	}

	@Test public void readerIsFasterInAnActiveRoom() throws IOException {
		settings.localChecks = false; // A message found between two rounds moves the next one.
		settings.lookAhead = false;
		settings.streams.add(new Settings.Stream("m", "m", 0, 0,
			new long[] { 1800000, 2100000 }));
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
		settings.fixes = false;
		checkLocalGain();
		asBefore();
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

	/** Without look-ahead, a follow-up is only found through the probe after 12 min. */
	@Test public void lostEditionWithoutLookAhead() throws IOException {
		asBefore();
		addOneMessage(300000);
		List<String[]> events = run(losing(1L));
		assertEquals("complete", endReason);
		String[] received = select(events, "received", null).get(0);
		assertEquals("The follow-up edition", "2", received[3]);
		assertTrue(received[6], Long.parseLong(received[6]) > 7 * 60000);
	}

	@Test public void lostEditionWithLookAhead() throws IOException {
		addOneMessage(300000);
		List<String[]> events = run(losing(1L));
		String[] received = select(events, "received", null).get(0);
		assertEquals("The follow-up edition", "2", received[3]);
		assertTrue(received[6], Long.parseLong(received[6]) < 3 * 60000);
		assertEquals("Nothing is missing", 0, select(events, "request-end", "gap").size());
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

	/** Without look-ahead: 0, then 1, and never 2 if 1 is lost. */
	@Test public void localChecksLookForTheAwaitedEditionOnly() throws IOException {
		settings.lookAhead = false;
		addOneMessage(300000);
		settings.maxDuration = 600000;
		run(losing(1L), lookingReader);
		assertEquals(Arrays.asList(0L, 1L), distinct(looked));
	}

	private static List<Long> distinct(List<Long> numbers) {
		return new ArrayList<Long>(new TreeSet<Long>(numbers));
	}

	/** With look-ahead, the follow-up replaces a lost edition without waiting for a round. */
	@Test public void localChecksWithLookAheadFindTheFollowUp() throws IOException {
		addOneMessage(300000);
		List<String[]> events = run(losing(1L), lookingReader);
		assertEquals("complete", endReason);
		String[] received = select(events, "received", null).get(0);
		assertEquals("The follow-up edition", "2", received[3]);
		// At most 30 s before the follow-up, 18 s to arrive, two requests and one look.
		assertBetween(38000, 60000, Long.parseLong(received[6]));
		assertEquals("Found between two rounds", 1, countLocalFinds(events, "2"));
		assertTrue("Its message was repeated", select(events, "request-end", "gap").isEmpty());
	}

	/** A reader to which a test adds delays and failures. */
	private abstract class ChangedReader implements Transport {
		@Override public Cancellable insert(String uri, byte[] data, Callback callback) {
			throw new AssertionError("The reader inserts nothing");
		}

		Cancellable fail(final Callback callback, final int code, long delay) {
			return executor.schedule(new Runnable() {
				@Override public void run() {
					callback.onDone(new Outcome(code, false, null));
				}
			}, delay);
		}
	}

	/** Three messages: the first one is in edition 1 only, since two of them fill an edition. */
	private void addMessagesWithoutRepetition() {
		settings.textBytes = 400;
		settings.streams.add(new Settings.Stream("m", "m", 0, 0,
			new long[] { 320000, 332000, 332000 }));
	}

	/** Without the fixes, an edition skipped by a local check is read back in the next round. */
	@Test public void skippedEditionIsReadBackOnceWithoutTheFixes() throws IOException {
		settings.fixes = false;
		addMessagesWithoutRepetition();
		List<String[]> events = run(losing(1L), new ChangedReader() {
			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				if(uri.endsWith("-3"))
					network.lost.clear(); // 2 was found: 1 arrives too, but late.
				return network.fetch(uri, kind, callback);
			}
		});
		assertEquals("complete", endReason);
		List<String[]> received = select(events, "received", null);
		assertEquals(3, received.size());
		assertEquals("Found between two rounds", 1, countLocalFinds(events, "2"));
		assertEquals("0", received.get(2)[5]);
		assertEquals("1", received.get(2)[3]);
		String[] gap = select(events, "request-end", "gap").get(0);
		assertEquals("1", gap[3]);
		assertTrue(time(gap) - Long.parseLong(gap[6]) - time(received.get(0)) > 1000);
	}

	/** An edition which arrives minutes after the later ones is not given up, and a local check
	 *  finds it. Without the fixes, its message is lost. */
	@Test public void skippedEditionIsRequestedAgainInLaterRounds() throws IOException {
		addMessagesWithoutRepetition();
		settings.localChecks = false;
		executor.schedule(new Runnable() {
			@Override public void run() {
				network.lost.clear();
			}
		}, 560000);
		List<String[]> events = run(losing(1L));
		assertEquals("complete", endReason);
		assertEquals(3, select(events, "received", null).size());
		List<String[]> gaps = select(events, "request-end", "gap");
		assertTrue(gaps.size() + " requests", gaps.size() > 4);
		for(int i = 0; i < gaps.size(); i++) {
			assertEquals("1", gaps.get(i)[3]);
			assertEquals(i == gaps.size() - 1 ? "0" : "13", gaps.get(i)[7]);
			if(i > 0) // Once per round.
				assertTrue(time(gaps.get(i)) - time(gaps.get(i - 1)) >= 20000);
		}

		settings.localChecks = true;
		network.lost.clear();
		executor.schedule(new Runnable() {
			@Override public void run() {
				network.lost.clear();
			}
		}, 560000);
		events = run(losing(1L));
		assertEquals(1, countLocalFinds(events, "1"));
		String[] last = select(events, "received", null).get(2);
		assertEquals("1", last[3]);
		assertBetween(0, 7000, time(last) - 560000);

		settings.fixes = false;
		network.lost.clear();
		events = run(losing(1L));
		assertEquals(2, select(events, "received", null).size());
	}

	/** An edition which never comes stops costing requests after 10 min. */
	@Test public void skippedEditionIsGivenUp() throws IOException {
		addMessagesWithoutRepetition();
		List<String[]> events = run(losing(1L));
		List<String[]> gaps = select(events, "request-end", "gap");
		long first = time(select(events, "received", null).get(0));
		assertTrue(gaps.size() + " requests", gaps.size() > 8);
		assertBetween(first + 480000, first + 602000, time(gaps.get(gaps.size() - 1)));
		assertTrue("The run goes on", time(events.get(events.size() - 1)) > first + 900000);
	}

	/** One edition of two is lost: the rounds request the eight latest ones at most. */
	@Test public void skippedEditionsAreLimited() throws IOException {
		settings.textBytes = 400;
		long[] times = new long[40];
		for(int i = 0; i < times.length; i++)
			times[i] = 300000 + 15000 * (i / 2); // Two messages fill an edition.
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, times));
		List<String[]> events = run(losing(1L, 3L, 5L, 7L, 9L, 11L, 13L, 15L, 17L, 19L));
		int inARow = 0;
		int most = 0;
		for(String[] request : select(events, "request-end", null)) {
			inARow = request[4].equals("gap") ? inARow + 1 : 0;
			most = Math.max(most, inARow);
		}
		assertEquals(8, most);
	}

	/** Code 15, overload: three rounds after 20 to 30 s, then the delay of the idle room. */
	@Test public void failedRoundsAreTriedAgainSoonButNotForever() throws IOException {
		addOneMessage(900000);
		ChangedReader overloaded = new ChangedReader() {
			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				return kind == FetchKind.LOCAL_EDITION ? network.fetch(uri, kind, callback)
					: fail(callback, 15, 24000);
			}
		};
		settings.maxDuration = 800000;
		List<String[]> ends = select(run(network, overloaded), "request-end", null);
		assertTrue(ends.size() > 6);
		for(int i = 1; i < ends.size(); i++) {
			long delay = time(ends.get(i)) - time(ends.get(i - 1)) - 24000;
			if(i <= 3)
				assertBetween(20000, 30000, delay);
			else
				assertBetween(60000, 120000, delay);
		}
		settings.fixes = false;
		ends = select(run(network, overloaded), "request-end", null);
		for(int i = 1; i < ends.size(); i++)
			assertBetween(60000, 120000, time(ends.get(i)) - time(ends.get(i - 1)) - 24000);
	}

	/** A round of which a part only failed is a failed one: what it did not find does not forget the
	 *  failures. A whole round does. */
	@Test public void onlyAWholeRoundForgetsTheFailures() throws IOException {
		addOneMessage(3000000);
		settings.maxDuration = 1500000;
		final long start = executor.currentTimeMillis();
		List<String[]> events = run(network, new ChangedReader() {
			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				long time = executor.currentTimeMillis() - start;
				return kind == FetchKind.EDITION && uri.endsWith("-2")
						&& (time < 600000 || time > 900000) ? fail(callback, 15, 24000)
					: network.fetch(uri, kind, callback);
			}
		});
		List<String[]> ends = select(events, "request-end", null);
		int inARow = 0;
		int outages = 0;
		for(int i = 0; i + 1 < ends.size(); i++) {
			String[] end = ends.get(i);
			if(!end[7].equals("15")) {
				if(end[3].equals("2"))
					inARow = 0;
				continue;
			}
			if(++inARow == 1)
				outages++;
			long next = time(ends.get(i + 1)) - Long.parseLong(ends.get(i + 1)[6]);
			if(inARow <= 3)
				assertBetween(20000, 30000, next - time(end));
			else
				assertBetween(60000, 120000, next - time(end));
		}
		assertEquals(2, outages);
		assertTrue("The last ones in a row: " + inARow, inARow > 3);
	}

	/** Messages 0 to 3 are in edition 1, which is lost with 0 and 1. Edition 3 is lost too, but 4
	 *  repeats its message, so it can hold nothing which is missing. */
	@Test public void skippedEditionWithoutAMissingMessageIsNotRequested() throws IOException {
		settings.textBytes = 150;
		settings.minFollowUpDelay = 200000;
		settings.maxFollowUpDelay = 210000;
		settings.streams.add(new Settings.Stream("m", "m", 0, 0,
			new long[] { 300000, 300000, 300000, 300000, 330000, 360000, 390000 }));
		List<String[]> events = run(losing(1L, 3L));
		List<String[]> received = select(events, "received", null);
		assertEquals(5, received.size());
		assertEquals("2", received.get(0)[3]);
		assertEquals("4", received.get(4)[3]);
		List<String[]> gaps = select(events, "request-end", "gap");
		assertTrue(gaps.size() > 4);
		for(String[] gap : gaps)
			assertEquals("1", gap[3]);
	}

	/** The same when one round finds 2, 4 and 6: 5 lost the messages 7 and 8, and 3, which is lost
	 *  too, comes before them. */
	@Test public void skippedEditionBeforeTheMissingMessagesIsNotRequested() throws IOException {
		settings.textBytes = 150;
		settings.localChecks = false;
		settings.minFollowUpDelay = 200000;
		settings.maxFollowUpDelay = 210000;
		settings.minActivePoll = settings.minIdlePoll = 200000;
		settings.maxActivePoll = settings.maxIdlePoll = 210000;
		settings.streams.add(new Settings.Stream("m", "m", 0, 0, new long[] { 300000, 300000,
			300000, 300000, 330000, 360000, 390000, 420000, 420000, 420000, 420000, 450000 }));
		TreeSet<Long> gaps = new TreeSet<Long>();
		for(settings.seed = 1; settings.seed <= 10; settings.seed++) {
			for(String[] gap : select(run(losing(1L, 3L, 5L)), "request-end", "gap"))
				gaps.add(Long.valueOf(gap[3]));
			network.lost.clear();
		}
		assertEquals("[1, 5]", gaps.toString());
	}

	/** The answer of a request counts, even if the edition would be given up meanwhile. */
	@Test public void skippedEditionStaysUntilTheAnswer() throws IOException {
		addMessagesWithoutRepetition();
		settings.maxIdlePoll = 65000;
		settings.skippedRetry = 100000;
		final boolean[] skipped = new boolean[1];
		List<String[]> events = run(losing(1L), new ChangedReader() {
			@Override public Cancellable fetch(final String uri, final FetchKind kind,
					final Callback callback) {
				if(uri.endsWith("-3"))
					skipped[0] = true;
				if(kind == FetchKind.LOCAL_EDITION || !uri.endsWith("-1") || !skipped[0])
					return network.fetch(uri, kind, callback);
				return executor.schedule(new Runnable() {
					@Override public void run() {
						network.lost.clear();
						network.fetch(uri, kind, callback);
					}
				}, 120000);
			}
		});
		assertEquals(3, select(events, "received", null).size());
		List<String[]> gaps = select(events, "request-end", "gap");
		assertEquals(1, gaps.size());
		assertEquals("0", gaps.get(0)[7]);
	}

	/** The time from a local find between two rounds to the next round, and from the round before
	 *  to the next one; null if a request ran. */
	private static long[] aroundLocalFind(List<String[]> events, String edition) {
		long found = -1;
		for(String[] find : select(events, "local-find", null))
			if(find[3].equals(edition))
				found = time(find);
		if(found < 0)
			return null;
		long before = 0;
		for(String[] end : select(events, "request-end", null)) {
			long start = time(end) - Long.parseLong(end[6]);
			if(time(end) <= found)
				before = time(end);
			else
				return start <= found ? null : new long[] { start - found, start - before };
		}
		return null;
	}

	/** In an idle room, as the plugin: only the awaited edition, found between two rounds, makes
	 *  them faster. Otherwise the time of a request would tell when an edition arrived. */
	@Test public void onlyTheAwaitedEditionMovesTheRounds() throws IOException {
		addOneMessage(300000);
		int awaited = 0;
		int ahead = 0;
		boolean late = false;
		for(settings.seed = 1; settings.seed <= 20; settings.seed++) {
			long[] times = aroundLocalFind(run(network), "1");
			if(times != null) {
				assertBetween(0, 30000, times[0]);
				awaited++;
			}
			network.lost.clear();
			times = aroundLocalFind(run(losing(1L)), "2");
			if(times != null) {
				assertBetween(60000, 120000, times[1]);
				late |= times[0] > 30000;
				ahead++;
			}
			network.lost.clear();
		}
		assertTrue(awaited + " and " + ahead, awaited > 5 && ahead > 5 && late);
	}

	/** After the edition ahead, which did not move the rounds, the next awaited one does. */
	@Test public void theNextAwaitedEditionMovesTheRounds() throws IOException {
		settings.minIdlePoll = 200000;
		settings.maxIdlePoll = 210000;
		settings.streams.add(new Settings.Stream("m", "m", 0, 0,
			new long[] { 300000, 312000, 324000 }));
		// As if the editions reached the datastore without a request of this reader.
		ChangedReader brought = new ChangedReader() {
			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				return network.fetch(uri, FetchKind.EDITION, callback);
			}
		};
		int checked = 0;
		for(settings.seed = 1; settings.seed <= 20; settings.seed++) {
			List<String[]> events = run(losing(1L), brought);
			boolean ahead = aroundLocalFind(events, "2") != null;
			long[] awaited = aroundLocalFind(events, "3");
			network.lost.clear();
			if(!ahead || awaited == null)
				continue;
			assertBetween(0, 30000, awaited[0]);
			checked++;
		}
		assertTrue(String.valueOf(checked), checked > 3);
	}

	/** A slow request of 1 hides neither 2, found in the datastore, nor 1 itself at its end. */
	@Test public void localChecksGoOnDuringARequest() throws IOException {
		addMessagesWithoutRepetition();
		final boolean[] slow = new boolean[1];
		final long start = executor.currentTimeMillis();
		ChangedReader reader = new ChangedReader() {
			@Override public Cancellable fetch(final String uri, final FetchKind kind,
					final Callback callback) {
				if(kind == FetchKind.LOCAL_EDITION && slow[0])
					assertFalse("The one requested", uri.endsWith("-1"));
				if(kind == FetchKind.LOCAL_EDITION || !uri.endsWith("-1")
						|| executor.currentTimeMillis() - start < 250000 || slow[0])
					return network.fetch(uri, kind, callback);
				slow[0] = true;
				return executor.schedule(new Runnable() {
					@Override public void run() {
						slow[0] = false;
						network.fetch(uri, kind, callback);
					}
				}, 200000);
			}
		};
		List<String[]> events = run(network, reader);
		assertEquals("complete", endReason);
		List<String[]> received = select(events, "received", null);
		assertEquals(3, received.size());
		assertEquals("2", received.get(0)[3]);
		assertBetween(18000, 24000, Long.parseLong(received.get(0)[6]));
		assertEquals("The end of the slow request", "1", received.get(2)[3]);
		assertEquals(0, countLocalFinds(events, "1"));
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
		for(int variant = 0; variant < 3; variant++) {
			settings.fixes = variant == 0;
			settings.overlap = variant != 2;
			List<String[]> events = run(failingOnce(1L));
			assertEquals("complete", endReason);
			List<String[]> inserts = select(events, "insert-start", "message");
			assertEquals(2, inserts.size());
			assertEquals("1", inserts.get(0)[3]);
			assertEquals("1", inserts.get(1)[3]);
			long failure = time(inserts.get(0)) + SimulatedNetwork.INSERT;
			if(variant == 0) // The follow-up was in flight.
				assertEquals(time(select(events, "insert-end", "follow-up").get(0)),
					time(inserts.get(1)));
			else
				assertBetween(12000, 18000, time(inserts.get(1)) - failure);
			String received = select(events, "received", null).get(0)[6];
			long delay = Long.parseLong(received);
			// Counted from the first try; the follow-up, which did not fail, may come first.
			assertTrue("Received after " + delay, delay > (variant == 2 ? 86000 : 20000));
		}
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
		for(int variant = 0; variant < 3; variant++) {
			settings.fixes = variant == 0;
			settings.overlap = variant != 2;
			settings.lookAhead = variant != 2;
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

	/** The same when the nodes fail at random: the retries count too. */
	@Test public void neverExceedsTheLimitsWithFailures() throws IOException {
		settings.textBytes = 400;
		settings.addRoom(5, 20000, 3600000);
		final Random random = new Random(3);
		final int[] started = new int[2];
		ChangedReader failing = new ChangedReader() {
			@Override public Cancellable insert(String uri, byte[] data, Callback callback) {
				started[0]++;
				return random.nextInt(3) == 0 ? fail(callback, 5, 30000)
					: network.insert(uri, data, callback);
			}

			@Override public Cancellable fetch(String uri, FetchKind kind, Callback callback) {
				if(kind == FetchKind.LOCAL_EDITION)
					return network.fetch(uri, kind, callback);
				started[1]++;
				if(random.nextInt(4) == 0)
					network.lost.add(SimulatedNetwork.keyOf(uri));
				return random.nextInt(4) == 0 ? fail(callback, 15, 24000)
					: network.fetch(uri, kind, callback);
			}
		};
		settings.maxInserts = 80;
		run(failing, failing);
		assertEquals("limit of 80 inserts reached", endReason);
		assertEquals(80, started[0]);
		settings.maxInserts = Long.MAX_VALUE;
		settings.maxRequests = 300;
		started[1] = 0;
		endReason = null;
		run(failing, failing);
		assertEquals("limit of 300 requests reached", endReason);
		assertEquals(300, started[1]);
	}

	@Test public void stopsAtTheMaximumDuration() throws IOException {
		settings.addRoom(2, 60000, 3600000);
		settings.maxDuration = 600000;
		run(network);
		assertEquals("limit of 600 s reached", endReason);
	}
}
