/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import freenet.keys.FreenetURI;
import freenet.support.SimpleFieldSet;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.RoomName;

/** The whole tool against two fake nodes, with every time divided by about 200. */
public final class LiveRunTest {

	@Rule public final TemporaryFolder folder = new TemporaryFolder();

	private final FakeFcpServer.Network network = new FakeFcpServer.Network();
	private FakeFcpServer author;
	private FakeFcpServer subscriber;
	private Path directory;
	private final Settings settings = shortSettings();

	@Before public void setUp() throws IOException {
		author = new FakeFcpServer(network, "author-identity");
		subscriber = new FakeFcpServer(network, "subscriber-identity");
		directory = folder.getRoot().toPath().resolve("results");
	}

	@After public void tearDown() throws IOException {
		author.close();
		subscriber.close();
	}

	static Settings shortSettings() {
		Settings settings = new Settings();
		settings.minInsertDelay = 10;
		settings.maxInsertDelay = 40;
		settings.minFollowUpDelay = 100;
		settings.maxFollowUpDelay = 150;
		settings.minPresenceInterval = 2700;
		settings.maxPresenceInterval = 3300;
		settings.minActivePoll = 20;
		settings.maxActivePoll = 30;
		settings.minIdlePoll = 60;
		settings.maxIdlePoll = 120;
		settings.checkInterval = 10;
		settings.grace = 10000;
		return settings;
	}

	private LiveRun newRun() {
		return new LiveRun(settings, author.getAddress(), subscriber.getAddress(), directory,
			false);
	}

	private String read(String name) throws IOException {
		return new String(Files.readAllBytes(directory.resolve(name)), StandardCharsets.UTF_8);
	}

	private void checkNodes() {
		assertEquals("[]", author.errors.toString());
		assertEquals("[]", subscriber.errors.toString());
		assertEquals(0, author.running.size());
		assertEquals(0, subscriber.running.size());
		assertEquals("Requests left at the disconnection", 0, author.runningAtDisconnect);
		assertEquals("Requests left at the disconnection", 0, subscriber.runningAtDisconnect);
	}

	@Test(timeout = 30000) public void measuresEveryMessage() throws Exception {
		settings.addIsolatedStream("a", 0, 200, 4);
		settings.addRoom(3, 300, 900);
		settings.minLocalCheck = 5;
		settings.maxLocalCheck = 10;
		assertEquals("complete", newRun().execute());
		checkNodes();

		int local = 0;
		for(SimpleFieldSet get : subscriber.gets)
			local += get.get("DSOnly").equals("true") ? 1 : 0;
		assertTrue(local > 10);
		// The requests which the summary tells, and the limits count, are all those which may
		// reach the network.
		assertTrue(read("summary.txt"), read("summary.txt").contains(
			"Requests of the reader: " + (subscriber.gets.size() - local) + ","));
		assertTrue(read("summary.txt"), read("summary.txt").contains(
			"Looks in the datastore, which send nothing: "));

		List<String> messages = Files.readAllLines(directory.resolve("messages.csv"),
			StandardCharsets.UTF_8);
		assertEquals(settings.messageCount() + 1, messages.size());
		for(String line : messages.subList(1, messages.size())) {
			String[] fields = line.split(",");
			assertEquals(line, "received", fields[10]);
			// The fake network needs receptionDelay at least.
			assertTrue(line, Long.parseLong(fields[9]) >= network.receptionDelay - 5);
			assertTrue(line, Long.parseLong(fields[4]) >= Long.parseLong(fields[2]) + 9);
		}
		assertTrue(read("summary.txt"), read("summary.txt").contains("not peers of each other"));

		// The author only inserts, the subscriber only fetches.
		assertTrue(author.gets.isEmpty());
		assertTrue(subscriber.puts.isEmpty());
		for(SimpleFieldSet put : author.puts) {
			assertEquals("true", put.get("RealTimeFlag"));
			assertEquals("connection", put.get("Persistence"));
			assertEquals("10", put.get("MaxRetries"));
			assertNull("A content type would add metadata", put.get("Metadata.ContentType"));
			assertTrue(new FreenetURI(put.get("URI")).isSSK());
		}
		for(SimpleFieldSet get : subscriber.gets) {
			assertEquals("true", get.get("RealTimeFlag"));
			assertEquals("connection", get.get("Persistence"));
			assertEquals("0", get.get("MaxRetries"));
			assertEquals("1024", get.get("MaxSize"));
		}
		for(byte[] block : network.blocks.values()) {
			assertTrue(block.length <= 1024);
			EditionDecoder.decode(block, RoomName.parse("measurement"),
				System.currentTimeMillis() / 1000);
		}
	}

	@Test(timeout = 30000) public void writesNeitherKeysNorAddresses() throws Exception {
		settings.addIsolatedStream("a", 0, 50, 2);
		newRun().execute();
		for(String name : new String[] { "events.csv", "messages.csv", "summary.txt" }) {
			String text = read(name);
			assertFalse(text, text.contains("SSK@"));
			assertFalse(text, text.contains("identity"));
			assertFalse(text, text.contains(String.valueOf(author.getAddress().getPort())));
			for(SimpleFieldSet put : author.puts)
				assertFalse(text.contains(put.get("URI").substring(4, 40)));
		}
	}

	@Test(timeout = 30000) public void stopLeavesNoRequest() throws Exception {
		// Inserts which would take an hour.
		network.insertDelay = 3600 * 1000;
		settings.addRoom(5, 100, 60000);
		final LiveRun run = newRun();
		Thread stopper = new Thread() {
			@Override public void run() {
				try {
					while(author.running.size() < 5)
						sleep(5);
				} catch(InterruptedException e) {
					return;
				}
				run.stop("by the test");
			}
		};
		stopper.start();
		assertEquals("by the test", run.execute());
		checkNodes();
		assertTrue(author.removals >= 5);
		assertTrue(read("summary.txt").contains("End: by the test"));
	}

	@Test(timeout = 30000) public void lostNodeEndsTheRunWithResults() throws Exception {
		settings.addRoom(2, 50, 60000);
		Thread dropper = new Thread() {
			@Override public void run() {
				try {
					while(subscriber.gets.size() < 20)
						sleep(5);
					subscriber.dropConnections();
				} catch(InterruptedException | IOException e) {
					// The test fails by its timeout.
				}
			}
		};
		dropper.start();
		String reason = newRun().execute();
		assertTrue(reason, reason.startsWith("connection lost"));
		assertTrue(read("summary.txt").contains("connection lost"));
		assertEquals("The other node is left cleanly", 0, author.runningAtDisconnect);
	}

	@Test(timeout = 30000) public void refusesPeersAndUncheckedPeers() throws Exception {
		settings.addIsolatedStream("a", 0, 50, 2);
		author.peers = Arrays.asList("another", "subscriber-identity");
		assertRefused("DIRECT PEERS");
		author.peers = Arrays.asList("another");
		subscriber.peers = Arrays.asList("author-identity");
		assertRefused("DIRECT PEERS");
		subscriber.peers = null;
		assertRefused("Cannot check");
		assertTrue(author.puts.isEmpty());
		assertTrue(subscriber.gets.isEmpty());
	}

	@Test(timeout = 30000) public void refusesTheSameNodeUnderTwoAddresses() throws Exception {
		settings.addIsolatedStream("a", 0, 50, 2);
		subscriber.close();
		subscriber = new FakeFcpServer(network, "author-identity");
		assertRefused("THE SAME NODE");
		assertTrue(author.puts.isEmpty());
	}

	private void assertRefused(String message) {
		try {
			newRun().execute();
			fail("Not refused");
		} catch(IOException e) {
			assertTrue(e.getMessage(), e.getMessage().contains(message));
		}
	}
}
