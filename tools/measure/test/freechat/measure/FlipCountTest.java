/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import plugins.Freechat.transport.Cancellable;

public final class FlipCountTest {

	/** 2026-01-10 06:00 UTC. */
	private static final long START = 1768024800000L;

	private static final long HOUR = 3600 * 1000;

	@Rule public final TemporaryFolder folder = new TemporaryFolder();

	private final SimulatedExecutor executor = new SimulatedExecutor(START);
	private final Map<String, Transport.Outcome> keys = new HashMap<String, Transport.Outcome>();
	private final StringWriter csv = new StringWriter();
	private int requests = 0;
	private boolean ended = false;

	private final Transport network = new Transport() {
		@Override public Cancellable insert(String uri, byte[] data, Callback callback) {
			throw new AssertionError("The count never inserts");
		}

		@Override public Cancellable fetch(final String uri, FetchKind kind,
				final Callback callback) {
			assertEquals(FetchKind.ANNOUNCEMENT, kind);
			requests++;
			return executor.schedule(new Runnable() {
				@Override public void run() {
					Outcome outcome = keys.get(uri);
					callback.onDone(outcome != null ? outcome
						: new Outcome(Outcome.GET_DATA_NOT_FOUND, false, null));
				}
			}, 1000);
		}
	};

	private static String publicKey() {
		String uri = new ThrowawayKeys().create().getURI().toString();
		return uri.substring(0, uri.indexOf('/') + 1);
	}

	private void announce(String date, int index, String text) {
		keys.put("KSK@flip|" + date + "|Announce|" + index, new Transport.Outcome(
			Transport.Outcome.SUCCESS, false, text.getBytes(StandardCharsets.UTF_8)));
	}

	private FlipCount start(int pastDays, int nextDays) {
		FlipCount count = new FlipCount(executor, network, pastDays, nextDays, HOUR,
			new PrintWriter(csv), new Runnable() {
				@Override public void run() {
					ended = true;
				}
			});
		count.start();
		return count;
	}

	@Test public void countsPastDays() {
		String alice = publicKey();
		String bob = publicKey();
		announce("2026-01-08", 0, alice);
		announce("2026-01-08", 1, bob + "\n");
		// 2 is missing: a failed insert.
		announce("2026-01-08", 3, alice);
		announce("2026-01-09", 0, "not a key");
		keys.put("KSK@flip|2026-01-09|Announce|1", new Transport.Outcome(21, true, null));
		announce("2026-01-09", 2, alice);
		FlipCount count = start(3, 0);
		executor.runUntil(START + HOUR);
		assertTrue(ended);
		assertEquals("date,index,state,user\n"
			+ "2026-01-08,0,valid,user-1\n"
			+ "2026-01-08,1,valid,user-2\n"
			+ "2026-01-08,3,valid,user-1\n"
			+ "2026-01-09,0,invalid,\n"
			+ "2026-01-09,1,invalid,\n"
			+ "2026-01-09,2,valid,user-1\n", csv.toString().replace("\r\n", "\n"));
		assertTrue(count.summary(), count.summary().contains(
			"Announcements: 4, of 2 different users"));
		assertFalse(count.summary().contains(alice));
	}

	@Test public void followsTheNextDaysUntilTheirEnd() {
		FlipCount count = start(0, 2);
		executor.runUntil(START + 5 * HOUR);
		announce("2026-01-10", 0, publicKey());
		executor.runUntil(START + 17 * HOUR);
		// In the last hour of the day.
		announce("2026-01-10", 1, publicKey());
		executor.runUntil(START + 100 * HOUR);
		assertTrue(ended);
		assertTrue(count.summary(), count.summary().contains(
			"Announcements: 2, of 2 different users"));
		assertTrue("" + requests, requests <= FlipCount.plannedRequests(0, 2, HOUR) + 6);
	}

	@Test public void aFloodIsBounded() {
		String key = publicKey();
		for(int i = 0; i < 2000; i++)
			announce("2026-01-09", i, key);
		start(1, 0);
		executor.runUntil(START + 100 * HOUR);
		assertTrue(ended);
		assertEquals(FlipCount.MAX_INDEX, requests);
	}

	/** Through FCP: fred accepts the KSK, and the requests are bulk. */
	@Test(timeout = 30000) public void throughTheCommandLine() throws IOException {
		FakeFcpServer.Network blocks = new FakeFcpServer.Network();
		try(FakeFcpServer node = new FakeFcpServer(blocks, "a")) {
			Path out = folder.getRoot().toPath().resolve("flip");
			assertEquals(0, Main.run(new String[] { "flip-count", "--past-days=1",
				"--node=127.0.0.1:" + node.getAddress().getPort(), "--out=" + out,
				"--" + Main.FETCH_FLAG }, System.out, new Settings()));
			assertEquals("[]", node.errors.toString());
			assertTrue(node.puts.isEmpty());
			assertEquals(FlipCount.WINDOW, node.gets.size());
			assertEquals("false", node.gets.get(0).get("RealTimeFlag"));
			assertTrue(node.gets.get(0).get("URI").startsWith("KSK@flip|2"));
			assertTrue(Files.exists(out.resolve("summary.txt")));
		}
	}
}
