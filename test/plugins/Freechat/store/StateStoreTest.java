/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import freenet.support.SimpleFieldSet;

public final class StateStoreTest {

	private static final String ALICE = "aliceRoutingKeyBase64~-0123456789abcdefghijk";
	private static final String BOB = "bobRoutingKeyBase64~-0123456789abcdefghijklm";
	private static final String CAROL = "carolRoutingKeyBase64~-0123456789abcdefghijk";
	private static final String ROOM = "hyphanet";
	private static final String OTHER_ROOM = "freechat-dev";
	private static final long T0 = 1797199200000L;
	private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);
	private static final long DAY = TimeUnit.DAYS.toMillis(1);
	private static final List<PublishedMessage> NONE = Collections.emptyList();

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private File directory;

	@Before
	public void setUp() throws IOException {
		directory = new File(folder.getRoot(), "freechat");
	}

	private StateStore open() throws IOException {
		return new StateStore(directory, T0 + DAY);
	}

	/** A store where ALICE publishes. */
	private StateStore openAsAlice() throws IOException {
		StateStore store = open();
		store.switchIdentity(ALICE, new Random());
		return store;
	}

	private File stateFile() {
		return new File(directory, StateStore.STATE_FILE_NAME);
	}

	private File stateBackup() {
		return new File(directory, StateStore.STATE_FILE_NAME + StateFile.BACKUP_SUFFIX);
	}

	private File membersFile() {
		return new File(directory, StateStore.MEMBERS_FILE_NAME);
	}

	private int countCorruptFiles(String name) {
		int count = 0;
		for(String file : directory.list()) {
			if(file.startsWith(name + StateFile.CORRUPT_SUFFIX))
				count++;
		}
		return count;
	}

	/** A Random whose draws are always the given value, to check when the delay is drawn. */
	private static Random fixedRandom(final int value) {
		return new Random() {
			private static final long serialVersionUID = 1L;

			@Override
			public int nextInt(int bound) {
				assertEquals((int) StateStore.MAX_SWITCH_DELAY + 1, bound);
				return value;
			}
		};
	}

	/** A Random which must not be used: the delay was drawn before. */
	private static Random noRandom() {
		return new Random() {
			private static final long serialVersionUID = 1L;

			@Override
			public int nextInt(int bound) {
				throw new AssertionError("The delay was drawn again");
			}
		};
	}

	@Test
	public void testNewDirectoryGivesAnEmptyState() throws IOException {
		StateStore store = open();
		assertTrue(directory.isDirectory());
		assertNull(store.getViewIdentity());
		assertNull(store.getPublishingIdentity());
		assertNull(store.getPendingSwitch());
		assertTrue(store.getRooms().isEmpty());
		assertTrue(store.getIgnoredIdentities().isEmpty());
		assertFalse(store.hasPublicationRecord(ALICE, ROOM));
		assertEquals(0, store.getNextMessageNumber(ALICE, ROOM));
		assertEquals(0, store.getNextEdition(ALICE, ROOM));
		assertEquals(StateStore.NO_TIME, store.getLastEditionTime(ALICE, ROOM));
		assertEquals(StateStore.NO_TIME, store.getLastEditionTime(ALICE));
		assertTrue(store.getLastMessages(ALICE, ROOM).isEmpty());
		assertFalse(store.isInsertInFlight(ALICE, ROOM));
		assertTrue(store.getKnownMembers(ROOM).isEmpty());
		assertNull(store.getKnownMember(ROOM, BOB));
		// Reading writes nothing.
		store.close();
		assertFalse(stateFile().exists());
		assertFalse(membersFile().exists());
	}

	@Test
	public void testEverythingSurvivesAReload() throws IOException {
		StateStore store = open();
		assertNull(store.switchIdentity(ALICE, new Random()));
		assertTrue(store.joinRoom(ROOM));
		assertTrue(store.joinRoom(OTHER_ROOM));
		assertTrue(store.ignore(CAROL));
		assertEquals(0, store.takeMessageNumber(ALICE, ROOM));
		assertEquals(1, store.takeMessageNumber(ALICE, ROOM));
		List<PublishedMessage> messages = Arrays.asList(
			new PublishedMessage(0, T0, "hello", false),
			new PublishedMessage(1, T0 + MINUTE, "waves", true));
		assertEquals(0, store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0 + MINUTE));
		store.recordEditionInserted(ALICE, ROOM, 0, T0 + MINUTE, messages);
		store.recordMemberEdition(ROOM, BOB, 7, T0 + 2 * MINUTE);
		store.recordMemberEdition(OTHER_ROOM, CAROL, 3, T0);
		store.close();

		StateStore reloaded = open();
		assertEquals(ALICE, reloaded.getViewIdentity());
		assertEquals(ALICE, reloaded.getPublishingIdentity());
		assertNull(reloaded.getPendingSwitch());
		assertEquals(new TreeSet<String>(Arrays.asList(OTHER_ROOM, ROOM)), reloaded.getRooms());
		assertEquals(Collections.singleton(CAROL), reloaded.getIgnoredIdentities());
		assertTrue(reloaded.isIgnored(CAROL));
		assertFalse(reloaded.isIgnored(BOB));
		assertTrue(reloaded.hasPublicationRecord(ALICE, ROOM));
		assertEquals(2, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(1, reloaded.getNextEdition(ALICE, ROOM));
		assertFalse(reloaded.isInsertInFlight(ALICE, ROOM));
		assertEquals(T0 + MINUTE, reloaded.getLastEditionTime(ALICE, ROOM));
		assertEquals(messages, reloaded.getLastMessages(ALICE, ROOM));
		assertEquals(new KnownMember(7, T0 + 2 * MINUTE), reloaded.getKnownMember(ROOM, BOB));
		assertEquals(Collections.singletonMap(CAROL, new KnownMember(3, T0)),
			reloaded.getKnownMembers(OTHER_ROOM));
		// The counters of a room are not those of another.
		assertFalse(reloaded.hasPublicationRecord(ALICE, OTHER_ROOM));
		assertEquals(0, reloaded.getNextMessageNumber(ALICE, OTHER_ROOM));
		assertEquals(0, reloaded.getNextEdition(BOB, ROOM));
	}

	/** Texts are stored as they are, whatever the characters which SimpleFieldSet treats
	 *  specially elsewhere. */
	@Test
	public void testTextsWithSpecialCharactersSurviveAReload() throws IOException {
		StateStore store = open();
		List<PublishedMessage> messages = Arrays.asList(
			new PublishedMessage(0, T0, "  a=b;c.d ==e # é日本  😀",
				false),
			new PublishedMessage(1, T0, "", false));
		store.recordEditionInserted(ALICE, ROOM, 0, T0, messages);
		assertEquals(messages, open().getLastMessages(ALICE, ROOM));
		store.recordEditionInserted(ALICE, ROOM, 1, T0, Collections.singletonList(
			new PublishedMessage(2, T0, "#=End", false)));
		assertEquals(Arrays.asList(messages.get(1), new PublishedMessage(2, T0, "#=End", false)),
			open().getLastMessages(ALICE, ROOM));
		store.recordEditionInserted(ALICE, ROOM, 2, T0, Collections.singletonList(
			new PublishedMessage(3, T0, "=x", false)));
		assertEquals("=x", open().getLastMessages(ALICE, ROOM).get(1).getText());
	}

	@Test
	public void testLineBreaksAndLoneSurrogatesAreRefused() throws IOException {
		StateStore store = open();
		for(String bad : new String[] { "a\nb", "a\rb", "", "a\ud83d", "\ude00a",
				"\ude00\ud83d" }) {
			try {
				store.joinRoom(bad);
				fail(bad);
			} catch(IllegalArgumentException e) {
				// Expected.
			}
			try {
				store.ignore(bad);
				fail(bad);
			} catch(IllegalArgumentException e) {
				// Expected.
			}
		}
		for(String bad : new String[] { "two\nlines", "lone \ud83d surrogate" }) {
			try {
				new PublishedMessage(0, T0, bad, false);
				fail(bad);
			} catch(IllegalArgumentException e) {
				// Expected: UTF-8 would write '?' instead.
			}
		}
	}

	/** Times are in milliseconds: seconds, as in the editions, are a bug of the caller. */
	@Test
	public void testTimesWhichAreNotMillisecondsAreRefused() throws IOException {
		StateStore store = openAsAlice();
		long seconds = T0 / 1000;
		try {
			store.recordEditionInserted(ALICE, ROOM, 0, seconds, NONE);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, seconds);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			store.recordMemberEdition(ROOM, BOB, 0, T0 * 1000);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			new PublishedMessage(0, seconds, "x", false);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		assertFalse(store.hasPublicationRecord(ALICE, ROOM));
	}

	@Test
	public void testMessageNumbersNeverGoBack() throws IOException {
		StateStore store = openAsAlice();
		for(long i = 0; i < 5; i++)
			assertEquals(i, store.takeMessageNumber(ALICE, ROOM));
		// A number handed out is on the disk before the method returns.
		assertEquals(5, open().getNextMessageNumber(ALICE, ROOM));
		store = open();
		assertEquals(5, store.takeMessageNumber(ALICE, ROOM));

		// Recording an edition never lowers the next number.
		store.recordEditionInserted(ALICE, ROOM, 0, T0,
			Collections.singletonList(new PublishedMessage(1, T0, "old", false)));
		assertEquals(6, store.getNextMessageNumber(ALICE, ROOM));
		// A message number beyond the counter raises it.
		store.recordEditionInserted(ALICE, ROOM, 1, T0,
			Collections.singletonList(new PublishedMessage(9, T0, "new", false)));
		assertEquals(10, store.getNextMessageNumber(ALICE, ROOM));
		assertEquals(10, open().getNextMessageNumber(ALICE, ROOM));
	}

	@Test
	public void testEditionNumbersAndTimesNeverGoBack() throws IOException {
		StateStore store = open();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		store.recordEditionInserted(ALICE, ROOM, 1, T0 + MINUTE, NONE);
		assertEquals(2, store.getNextEdition(ALICE, ROOM));
		// An older edition recorded again, for example after a collision.
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		assertEquals(2, store.getNextEdition(ALICE, ROOM));
		assertEquals(T0 + MINUTE, store.getLastEditionTime(ALICE, ROOM));
		// A jump, for example after a collision with an edition inserted before a crash.
		store.recordEditionInserted(ALICE, ROOM, 5, T0 + 2 * MINUTE, NONE);
		StateStore reloaded = open();
		assertEquals(6, reloaded.getNextEdition(ALICE, ROOM));
		assertEquals(T0 + 2 * MINUTE, reloaded.getLastEditionTime(ALICE, ROOM));
	}

	/** After the directory was wiped, the engine restores the counters from a USK lookup. */
	@Test
	public void testRaiseCountersNeverLowersThem() throws IOException {
		StateStore store = openAsAlice();
		assertFalse(store.hasPublicationRecord(ALICE, ROOM));
		assertTrue(store.raiseCounters(ALICE, ROOM, 12, 40));
		assertTrue(store.hasPublicationRecord(ALICE, ROOM));
		assertFalse(store.raiseCounters(ALICE, ROOM, 3, 2));
		assertTrue(store.raiseCounters(ALICE, ROOM, 3, 41));
		StateStore reloaded = open();
		assertEquals(12, reloaded.getNextEdition(ALICE, ROOM));
		assertEquals(41, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(12, reloaded.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0));
		// A lookup which found nothing still creates the record.
		assertTrue(reloaded.raiseCounters(ALICE, OTHER_ROOM, 0, 0));
		assertTrue(open().hasPublicationRecord(ALICE, OTHER_ROOM));
		try {
			reloaded.raiseCounters(ALICE, ROOM, -1, 0);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}

	@Test
	public void testOnlyTheLastMessagesAreKeptInOrder() throws IOException {
		StateStore store = open();
		PublishedMessage m0 = new PublishedMessage(0, T0, "zero", false);
		PublishedMessage m1 = new PublishedMessage(1, T0, "one", false);
		PublishedMessage m2 = new PublishedMessage(2, T0, "two", true);
		store.recordEditionInserted(ALICE, ROOM, 0, T0, Arrays.asList(m2, m0, m1));
		assertEquals(StateStore.KEPT_MESSAGES, store.getLastMessages(ALICE, ROOM).size());
		assertEquals(Arrays.asList(m1, m2), store.getLastMessages(ALICE, ROOM));
		// A follow-up edition repeats messages without new ones.
		store.recordEditionInserted(ALICE, ROOM, 1, T0, NONE);
		assertEquals(Arrays.asList(m1, m2), open().getLastMessages(ALICE, ROOM));
		try {
			store.getLastMessages(ALICE, ROOM).clear();
			fail();
		} catch(UnsupportedOperationException e) {
			// Expected: the store's list is not exposed for changes.
		}
	}

	@Test
	public void testLeavingARoomKeepsItsCounters() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		assertFalse(store.joinRoom(ROOM));
		store.takeMessageNumber(ALICE, ROOM);
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		assertTrue(store.leaveRoom(ROOM));
		assertFalse(store.leaveRoom(ROOM));
		StateStore reloaded = open();
		assertTrue(reloaded.getRooms().isEmpty());
		assertEquals(1, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(1, reloaded.getNextEdition(ALICE, ROOM));
	}

	@Test
	public void testOwnTopicIsKeptPerIdentityAndRoom() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		store.joinRoom(OTHER_ROOM);
		assertNull(store.getOwnTopic(ALICE, ROOM));
		store.setOwnTopic(ALICE, ROOM, "build 1507 is out", T0);
		assertEquals(new OwnTopic("build 1507 is out", T0), store.getOwnTopic(ALICE, ROOM));
		assertNull(store.getOwnTopic(ALICE, OTHER_ROOM));
		assertNull(store.getOwnTopic(BOB, ROOM));
		// A later topic replaces it; an empty one clears the topic, which is still repeated.
		store.setOwnTopic(ALICE, ROOM, "", T0 + MINUTE);
		assertEquals(new OwnTopic("", T0 + MINUTE), store.getOwnTopic(ALICE, ROOM));
		// Another identity has its own: a switch keeps Alice's for Alice only.
		store.switchIdentity(BOB, new Random());
		store.setOwnTopic(BOB, ROOM, "  a=b # \u00e9\ud83d\ude00", T0 + 2 * MINUTE);
		store.setOwnTopic(ALICE, OTHER_ROOM, "other", T0);

		StateStore reloaded = open();
		assertEquals(new OwnTopic("", T0 + MINUTE), reloaded.getOwnTopic(ALICE, ROOM));
		assertEquals(new OwnTopic("  a=b # \u00e9\ud83d\ude00", T0 + 2 * MINUTE),
			reloaded.getOwnTopic(BOB, ROOM));
		assertEquals(new OwnTopic("other", T0), reloaded.getOwnTopic(ALICE, OTHER_ROOM));
		assertNull(reloaded.getOwnTopic(BOB, OTHER_ROOM));
		// A topic is not a publication record: the counters must still be looked up.
		assertFalse(reloaded.hasPublicationRecord(BOB, ROOM));
	}

	@Test
	public void testLeavingARoomDropsItsTopics() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		store.joinRoom(OTHER_ROOM);
		store.setOwnTopic(ALICE, ROOM, "alice", T0);
		store.setOwnTopic(BOB, ROOM, "bob", T0);
		store.setOwnTopic(ALICE, OTHER_ROOM, "kept", T0);
		store.takeMessageNumber(ALICE, ROOM);
		assertTrue(store.leaveRoom(ROOM));
		assertNull(store.getOwnTopic(ALICE, ROOM));
		assertNull(store.getOwnTopic(BOB, ROOM));
		assertEquals(new OwnTopic("kept", T0), store.getOwnTopic(ALICE, OTHER_ROOM));
		StateStore reloaded = open();
		assertNull(reloaded.getOwnTopic(ALICE, ROOM));
		assertNull(reloaded.getOwnTopic(BOB, ROOM));
		assertEquals(new OwnTopic("kept", T0), reloaded.getOwnTopic(ALICE, OTHER_ROOM));
		assertEquals(1, reloaded.getNextMessageNumber(ALICE, ROOM));
		// Back in the room, the identity starts without a topic.
		reloaded.joinRoom(ROOM);
		assertNull(reloaded.getOwnTopic(ALICE, ROOM));
	}

	@Test
	public void testInvalidOwnTopicsAreRefused() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		StringBuilder tooLong = new StringBuilder();
		for(int i = 0; i < 67; i++)
			tooLong.append('\u00e9'); // 134 bytes...
		tooLong.append("\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5"
			+ "\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5\u65e5"
			+ "\u65e5\u65e5x"); // ...plus 67: 201 bytes.
		String limit = tooLong.substring(0, tooLong.length() - 1);
		store.setOwnTopic(ALICE, ROOM, limit, T0);
		assertEquals(limit, open().getOwnTopic(ALICE, ROOM).getText());
		for(String bad : new String[] { tooLong.toString(), "a\nb", "a\rb", "tab\t",
				"lone \ud83d surrogate", "\ude00", "\u007f" }) {
			try {
				store.setOwnTopic(ALICE, ROOM, bad, T0);
				fail(bad);
			} catch(IllegalArgumentException e) {
				// Expected.
			}
		}
		try {
			store.setOwnTopic(ALICE, ROOM, null, T0);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			store.setOwnTopic(ALICE, ROOM, "seconds", T0 / 1000);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			store.setOwnTopic(ALICE, OTHER_ROOM, "not joined", T0);
			fail();
		} catch(IllegalStateException e) {
			// Expected.
		}
		assertEquals(limit, store.getOwnTopic(ALICE, ROOM).getText());
		assertNull(store.getOwnTopic(ALICE, OTHER_ROOM));
	}

	/** Writes the state file with a change, and the given backup: a refused main file falls
	 *  back to it. A null value removes the key. */
	private void writeStateWith(byte[] valid, byte[] backup, String[]... changes)
			throws IOException {
		Files.write(stateFile().toPath(), valid);
		SimpleFieldSet changed = StateFile.parse(stateFile());
		for(String[] change : changes) {
			if(change[1] == null)
				changed.removeValue(change[0]);
			else
				changed.putOverwrite(change[0], change[1]);
		}
		new StateFile(directory, StateStore.STATE_FILE_NAME, true).write(changed);
		Files.write(stateBackup().toPath(), backup);
	}

	/** A topic which breaks a rule of the protocol, or of a room not joined, is cosmetic: it is
	 *  dropped, and the counters still load. */
	@Test
	public void testInvalidOwnTopicsAreDroppedOnLoad() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		store.setOwnTopic(ALICE, ROOM, "valid", T0);
		store.setOwnTopic(BOB, ROOM, "other", T0);
		store.takeMessageNumber(ALICE, ROOM);
		byte[] valid = Files.readAllBytes(stateFile().toPath());
		byte[] backup = Files.readAllBytes(stateBackup().toPath());
		StringBuilder tooLong = new StringBuilder();
		for(int i = 0; i < 201; i++)
			tooLong.append('x');
		for(String[] change : new String[][] {
				{ "Topic.0.Time", String.valueOf(T0 / 1000) },
				{ "Topic.0.Time", "4102444800000" },
				{ "Topic.0.Text", tooLong.toString() },
				{ "Topic.0.Text", "tab\t" },
				{ "Topic.0.Room", OTHER_ROOM } }) {
			writeStateWith(valid, backup, change);
			StateStore reloaded = open();
			String what = change[0] + "=" + change[1];
			assertNull(what, reloaded.getOwnTopic(ALICE, ROOM));
			assertEquals(what, new OwnTopic("other", T0), reloaded.getOwnTopic(BOB, ROOM));
			assertEquals(what, 1, reloaded.getNextMessageNumber(ALICE, ROOM));
			assertEquals(what, 0, countCorruptFiles(StateStore.STATE_FILE_NAME));
			// The next write leaves it out.
			reloaded.takeMessageNumber(ALICE, ROOM);
			assertNull(what, open().getOwnTopic(ALICE, ROOM));
		}
	}

	/** A topic entry which cannot be read at all makes the file invalid, as elsewhere. */
	@Test
	public void testBrokenOwnTopicsAreRefusedOnLoad() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		store.setOwnTopic(ALICE, ROOM, "valid", T0);
		byte[] valid = Files.readAllBytes(stateFile().toPath());
		byte[] backup = Files.readAllBytes(stateBackup().toPath());
		int corrupt = 0;
		for(String[] change : new String[][] {
				{ "Topic.0.Time", "-1" },
				{ "Topic.0.Time", "soon" },
				{ "Topic.0.Time", null },
				{ "Topic.0.Text", null },
				{ "Topic.0.Room", "" },
				{ "Topic.0.Identity", "" } }) {
			writeStateWith(valid, backup, change);
			// The main file is refused, and the backup gives the valid topic back.
			assertEquals(change[0] + "=" + change[1], new OwnTopic("valid", T0),
				open().getOwnTopic(ALICE, ROOM));
			assertEquals(++corrupt, countCorruptFiles(StateStore.STATE_FILE_NAME));
		}
	}

	/** Two topics of the same identity and room: neither is chosen, whatever the order in
	 *  which they are read. */
	@Test
	public void testTwiceTheSameOwnTopicIsRefusedOnLoad() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		store.setOwnTopic(ALICE, ROOM, "backup", T0);
		byte[] valid = Files.readAllBytes(stateFile().toPath());
		byte[] backup = Files.readAllBytes(stateBackup().toPath());
		writeStateWith(valid, backup,
			new String[] { "Topic.0.Text", "first" },
			new String[] { "Topic.1.Identity", ALICE },
			new String[] { "Topic.1.Room", ROOM },
			new String[] { "Topic.1.Text", "second" },
			new String[] { "Topic.1.Time", String.valueOf(T0) });
		assertEquals(new OwnTopic("backup", T0), open().getOwnTopic(ALICE, ROOM));
		assertEquals(1, countCorruptFiles(StateStore.STATE_FILE_NAME));
	}

	/** Readers keep the topic with the latest time: a new topic must not get an earlier one. */
	@Test
	public void testOwnTopicTimeNeverGoesBack() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		store.setOwnTopic(ALICE, ROOM, "first", T0 + MINUTE);
		// The clock of the node moved back.
		store.setOwnTopic(ALICE, ROOM, "second", T0);
		assertEquals(new OwnTopic("second", T0 + MINUTE), store.getOwnTopic(ALICE, ROOM));
		assertEquals(new OwnTopic("second", T0 + MINUTE), open().getOwnTopic(ALICE, ROOM));
		store.setOwnTopic(ALICE, ROOM, "third", T0 + 2 * MINUTE);
		assertEquals(new OwnTopic("third", T0 + 2 * MINUTE), open().getOwnTopic(ALICE, ROOM));
		// The time of another identity, or of another room, does not count.
		store.joinRoom(OTHER_ROOM);
		store.setOwnTopic(BOB, ROOM, "bob", T0);
		store.setOwnTopic(ALICE, OTHER_ROOM, "other", T0);
		assertEquals(T0, store.getOwnTopic(BOB, ROOM).getTime());
		assertEquals(T0, store.getOwnTopic(ALICE, OTHER_ROOM).getTime());
	}

	/** If the write fails, nothing changes in memory either: the number is not handed out, and
	 *  the next call hands out the same one. */
	@Test
	public void testFailedWriteChangesNothing() throws IOException {
		StateStore store = openAsAlice();
		assertEquals(0, store.takeMessageNumber(ALICE, ROOM));
		File temporary = new File(directory,
			StateStore.STATE_FILE_NAME + StateFile.TEMPORARY_SUFFIX);
		assertTrue(temporary.mkdir());
		try {
			store.takeMessageNumber(ALICE, ROOM);
			fail();
		} catch(IOException e) {
			// Expected: the temporary file cannot be created.
		}
		try {
			store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0);
			fail();
		} catch(IOException e) {
			// Expected.
		}
		assertEquals(1, store.getNextMessageNumber(ALICE, ROOM));
		assertFalse(store.isInsertInFlight(ALICE, ROOM));
		assertTrue(temporary.delete());
		assertEquals(1, store.takeMessageNumber(ALICE, ROOM));
		assertEquals(2, open().getNextMessageNumber(ALICE, ROOM));
	}

	@Test
	public void testDamagedFileFallsBackToTheBackupWithoutLosingCounters() throws IOException {
		StateStore store = openAsAlice();
		for(int i = 0; i < 3; i++)
			store.takeMessageNumber(ALICE, ROOM);
		store.recordEditionInserted(ALICE, ROOM, 4, T0, NONE);

		byte[] bytes = Files.readAllBytes(stateFile().toPath());
		String text = new String(bytes, StandardCharsets.UTF_8);
		int digit = text.indexOf("NextMessageNumber=3") + "NextMessageNumber=".length();
		bytes[digit] = '0';
		Files.write(stateFile().toPath(), bytes);

		StateStore reloaded = open();
		assertEquals(3, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(5, reloaded.getNextEdition(ALICE, ROOM));
		// The damaged file was replaced at once, and kept aside.
		StateFile.parse(stateFile());
		assertEquals(1, countCorruptFiles(StateStore.STATE_FILE_NAME));

		// A second damage keeps the first damaged file.
		Files.write(stateFile().toPath(), new byte[] { 'x' });
		assertEquals(3, open().getNextMessageNumber(ALICE, ROOM));
		assertEquals(2, countCorruptFiles(StateStore.STATE_FILE_NAME));
	}

	@Test
	public void testDamagedBackupIsRepairedFromTheValidFile() throws IOException {
		StateStore store = openAsAlice();
		store.takeMessageNumber(ALICE, ROOM);
		Files.write(stateBackup().toPath(), new byte[] { 'x' });
		assertEquals(1, open().getNextMessageNumber(ALICE, ROOM));
		assertArrayEquals(Files.readAllBytes(stateFile().toPath()),
			Files.readAllBytes(stateBackup().toPath()));
		assertTrue(stateBackup().delete());
		open();
		assertArrayEquals(Files.readAllBytes(stateFile().toPath()),
			Files.readAllBytes(stateBackup().toPath()));
	}

	@Test
	public void testTruncatedFileFallsBackToTheBackup() throws IOException {
		StateStore store = openAsAlice();
		store.takeMessageNumber(ALICE, ROOM);
		store.joinRoom(ROOM);
		byte[] bytes = Files.readAllBytes(stateFile().toPath());
		Files.write(stateFile().toPath(), Arrays.copyOf(bytes, bytes.length / 2));
		StateStore reloaded = open();
		assertEquals(1, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(Collections.singleton(ROOM), reloaded.getRooms());
	}

	@Test
	public void testMissingFileFallsBackToTheBackup() throws IOException {
		StateStore store = openAsAlice();
		store.takeMessageNumber(ALICE, ROOM);
		assertTrue(stateFile().delete());
		assertEquals(1, open().getNextMessageNumber(ALICE, ROOM));
		assertTrue(stateFile().exists());
	}

	/** Starting afresh would number the messages from 0 again: the store refuses to load. */
	@Test
	public void testBothCopiesDamagedIsAnError() throws IOException {
		StateStore store = openAsAlice();
		store.takeMessageNumber(ALICE, ROOM);
		Files.write(stateFile().toPath(), "Version=1\nEnd\n".getBytes(StandardCharsets.UTF_8));
		assertTrue(stateBackup().delete());
		try {
			open();
			fail();
		} catch(IOException e) {
			// Expected.
		}
	}

	/** Values which pass the checksum but break an invariant make the file invalid. */
	@Test
	public void testInvalidCountersAreRefusedOnLoad() throws IOException {
		StateStore store = openAsAlice();
		store.recordEditionInserted(ALICE, ROOM, 0, T0,
			Collections.singletonList(new PublishedMessage(4, T0, "x", false)));
		StateFile main = new StateFile(directory, StateStore.STATE_FILE_NAME, true);
		byte[] valid = Files.readAllBytes(stateFile().toPath());
		byte[] backup = Files.readAllBytes(stateBackup().toPath());
		for(String[] change : new String[][] {
				{ "Publication.0.NextMessageNumber", "4" },
				{ "Publication.0.NextEdition", "-1" },
				{ "Publication.0.InsertsStarted", "-2" },
				{ "Publication.0.LastEditionTime", "-5" } }) {
			Files.write(stateFile().toPath(), valid);
			SimpleFieldSet invalid = StateFile.parse(stateFile());
			invalid.putOverwrite(change[0], change[1]);
			main.write(invalid);
			Files.write(stateBackup().toPath(), backup);
			StateStore reloaded = open();
			assertEquals(change[0], 5, reloaded.getNextMessageNumber(ALICE, ROOM));
			assertEquals(change[0], 1, reloaded.getNextEdition(ALICE, ROOM));
		}
	}

	@Test
	public void testLaterFormatVersionIsRefusedAndKept() throws IOException {
		openAsAlice().joinRoom(ROOM);
		SimpleFieldSet later = new SimpleFieldSet(true);
		later.put("Version", StateStore.FORMAT_VERSION + 1);
		new StateFile(directory, StateStore.STATE_FILE_NAME, true).write(later);
		byte[] written = Files.readAllBytes(stateFile().toPath());
		try {
			open();
			fail();
		} catch(UnsupportedFormatException e) {
			// Expected: a downgrade must not overwrite the counters of a later version.
		}
		assertArrayEquals(written, Files.readAllBytes(stateFile().toPath()));
	}

	/** A valid file of a later format with an older backup: the backup must not replace it. */
	@Test
	public void testLaterFormatIsNotReplacedByAnOlderBackup() throws IOException {
		openAsAlice().joinRoom(ROOM);
		byte[] backup = Files.readAllBytes(stateBackup().toPath());
		SimpleFieldSet later = new SimpleFieldSet(true);
		later.put("Version", StateStore.FORMAT_VERSION + 1);
		new StateFile(directory, StateStore.STATE_FILE_NAME, true).write(later);
		Files.write(stateBackup().toPath(), backup);
		byte[] written = Files.readAllBytes(stateFile().toPath());
		try {
			open();
			fail();
		} catch(UnsupportedFormatException e) {
			// Expected.
		}
		assertArrayEquals(written, Files.readAllBytes(stateFile().toPath()));
		assertEquals(0, countCorruptFiles(StateStore.STATE_FILE_NAME));
	}

	@Test
	public void testLaterFormatOfTheMembersIsNotOverwritten() throws IOException {
		SimpleFieldSet later = new SimpleFieldSet(true);
		later.put("Version", StateStore.FORMAT_VERSION + 1);
		assertTrue(directory.mkdirs());
		new StateFile(directory, StateStore.MEMBERS_FILE_NAME, false).write(later);
		byte[] written = Files.readAllBytes(membersFile().toPath());
		try {
			open();
			fail();
		} catch(UnsupportedFormatException e) {
			// Expected.
		}
		assertArrayEquals(written, Files.readAllBytes(membersFile().toPath()));
	}

	/** The members only save USK lookups: losing them is logged, not fatal. */
	@Test
	public void testDamagedMembersAreOnlyLost() throws IOException {
		StateStore store = openAsAlice();
		store.recordMemberEdition(ROOM, BOB, 1, T0);
		store.takeMessageNumber(ALICE, ROOM);
		store.close();
		Files.write(membersFile().toPath(), new byte[] { 'x' });
		StateStore reloaded = open();
		assertTrue(reloaded.getKnownMembers(ROOM).isEmpty());
		assertEquals(1, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(1, countCorruptFiles(StateStore.MEMBERS_FILE_NAME));
		reloaded.recordMemberEdition(ROOM, BOB, 2, T0);
		reloaded.close();
		assertEquals(new KnownMember(2, T0), open().getKnownMember(ROOM, BOB));
	}

	/** The members are written by flushMembers() only, in one file without a backup. */
	@Test
	public void testMembersAreWrittenOnlyWhenFlushed() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 1, T0);
		assertFalse(membersFile().exists());
		assertTrue(open().getKnownMembers(ROOM).isEmpty());
		assertTrue(store.flushMembers());
		assertFalse(store.flushMembers());
		assertEquals(new KnownMember(1, T0), open().getKnownMember(ROOM, BOB));
		assertFalse(new File(directory,
			StateStore.MEMBERS_FILE_NAME + StateFile.BACKUP_SUFFIX).exists());
		// Nothing changes: nothing to write.
		store.recordMemberEdition(ROOM, BOB, 1, T0);
		assertFalse(store.flushMembers());
	}

	@Test
	public void testFailedFlushIsRetried() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 1, T0);
		File temporary = new File(directory,
			StateStore.MEMBERS_FILE_NAME + StateFile.TEMPORARY_SUFFIX);
		assertTrue(temporary.mkdir());
		try {
			store.flushMembers();
			fail();
		} catch(IOException e) {
			// Expected.
		}
		assertTrue(temporary.delete());
		assertTrue(store.flushMembers());
		assertEquals(new KnownMember(1, T0), open().getKnownMember(ROOM, BOB));
	}

	@Test
	public void testFirstIdentityMayPublishAtOnce() throws IOException {
		StateStore store = open();
		assertNull(store.switchIdentity(ALICE, noRandom()));
		assertEquals(ALICE, store.getPublishingIdentity());
		// An identity which never started an insert has nothing to expire.
		store.takeMessageNumber(ALICE, ROOM);
		assertNull(store.switchIdentity(BOB, noRandom()));
		StateStore reloaded = open();
		assertEquals(BOB, reloaded.getPublishingIdentity());
		assertEquals(BOB, reloaded.getViewIdentity());
	}

	@Test
	public void testOnlyThePublishingIdentityMayPublish() throws IOException {
		StateStore store = open();
		assertRefused(store, ALICE);
		store.switchIdentity(ALICE, new Random());
		assertRefused(store, BOB);
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0);
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		store.switchIdentity(BOB, new Random());
		// During the switch, neither the previous identity nor the target may publish.
		assertNull(store.getPublishingIdentity());
		assertEquals(BOB, store.getViewIdentity());
		assertRefused(store, ALICE);
		assertRefused(store, BOB);
		assertFalse(store.isInsertInFlight(BOB, ROOM));
		assertEquals(0, store.getNextMessageNumber(BOB, ROOM));
	}

	private static void assertRefused(StateStore store, String identity) throws IOException {
		try {
			store.takeMessageNumber(identity, ROOM);
			fail();
		} catch(IllegalStateException e) {
			// Expected.
		}
		try {
			store.beginInsert(identity, ROOM, StateStore.NEW_EDITION, T0);
			fail();
		} catch(IllegalStateException e) {
			// Expected.
		}
	}

	@Test
	public void testSeveralInsertsInFlightEndInAnyOrder() throws IOException {
		StateStore store = openAsAlice();
		assertEquals(0, store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0));
		assertEquals(1, store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0));
		assertEquals(2, store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0));
		assertEquals(0, store.beginInsert(ALICE, OTHER_ROOM, StateStore.NEW_EDITION, T0));
		try {
			store.beginInsert(ALICE, ROOM, 1, T0);
			fail();
		} catch(IllegalStateException e) {
			// Expected: this edition is in flight.
		}
		store.recordEditionInserted(ALICE, ROOM, 1, T0 + MINUTE,
			Arrays.asList(new PublishedMessage(1, T0, "later", false)));
		assertEquals(2, store.getNextEdition(ALICE, ROOM));
		store.recordInsertFailed(ALICE, ROOM, 2, T0 + MINUTE);
		assertTrue(store.isInsertInFlight(ALICE, ROOM));
		store.recordInsertFailed(ALICE, ROOM, 0, T0 + MINUTE);
		assertFalse(store.isInsertInFlight(ALICE, ROOM));
		// A failed edition is inserted again at its number, before a later one which ended.
		assertEquals(0, store.beginInsert(ALICE, ROOM, 0, T0 + 2 * MINUTE));
		assertEquals(2, store.beginInsert(ALICE, ROOM, 2, T0 + 2 * MINUTE));
		store.recordEditionInserted(ALICE, ROOM, 0, T0 + 3 * MINUTE,
			Arrays.asList(new PublishedMessage(0, T0, "earlier", false)));
		assertEquals(2, store.getNextEdition(ALICE, ROOM));
		assertEquals("earlier", store.getLastMessages(ALICE, ROOM).get(0).getText());
		assertEquals("later", store.getLastMessages(ALICE, ROOM).get(1).getText());
		store.recordEditionInserted(ALICE, ROOM, 2, T0 + 3 * MINUTE, NONE);
		assertEquals(3, store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0 + 4 * MINUTE));
	}

	/** After a stop with several inserts in flight, a later edition may exist, but one insert alone
	 *  only leaves the next edition in doubt. */
	@Test
	public void testLaterEditionMayExistAfterACrash() throws IOException {
		StateStore store = openAsAlice();
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0);
		assertFalse(store.mayHaveLaterEdition(ALICE, ROOM));
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0);
		StateStore reloaded = open();
		assertEquals(0, reloaded.getNextEdition(ALICE, ROOM));
		assertTrue(reloaded.mayHaveLaterEdition(ALICE, ROOM));
		reloaded.raiseCounters(ALICE, ROOM, 2, 0);
		assertFalse(reloaded.mayHaveLaterEdition(ALICE, ROOM));
	}

	@Test
	public void testNumberOfTheLastFailedInsertIsUsedAgain() throws IOException {
		StateStore store = openAsAlice();
		assertEquals(0, store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0));
		store.recordInsertFailed(ALICE, ROOM, 0, T0 + MINUTE);
		assertEquals(0, store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0 + MINUTE));
	}

	/** The switch waits for all of them, and a crash ends them all. */
	@Test
	public void testSwitchWaitsForEveryInsertInFlight() throws IOException {
		StateStore store = openAsAlice();
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0);
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0 + MINUTE);
		store.switchIdentity(BOB, fixedRandom(0));
		store.recordEditionInserted(ALICE, ROOM, 1, T0 + 2 * MINUTE, NONE);
		assertFalse(store.completeSwitchIfDue(T0 + 60 * MINUTE));
		store.recordInsertFailed(ALICE, ROOM, 0, T0 + 3 * MINUTE);
		assertFalse(store.completeSwitchIfDue(T0 + 3 * MINUTE + StateStore.MEMBER_EXPIRY - 1));
		assertTrue(store.completeSwitchIfDue(T0 + 3 * MINUTE + StateStore.MEMBER_EXPIRY));
	}

	@Test
	public void testSwitchWaitsForTheExpiryOfThePreviousIdentity() throws IOException {
		StateStore store = openAsAlice();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		store.recordEditionInserted(ALICE, OTHER_ROOM, 0, T0 + 3 * MINUTE, NONE);
		// Another identity's editions do not count.
		store.recordEditionInserted(CAROL, ROOM, 0, T0 + 60 * MINUTE, NONE);
		assertEquals(T0 + 3 * MINUTE, store.getLastEditionTime(ALICE));

		int delay = 123456;
		PendingSwitch pending = store.switchIdentity(BOB, fixedRandom(delay));
		long earliest = T0 + 3 * MINUTE + StateStore.MEMBER_EXPIRY + delay;
		assertEquals(new PendingSwitch(ALICE, BOB, earliest), pending);
		assertNull(store.getPublishingIdentity());
		assertEquals(BOB, store.getViewIdentity());

		// The time is stored: a restart does not draw the delay again.
		StateStore reloaded = open();
		assertEquals(pending, reloaded.getPendingSwitch());
		assertNull(reloaded.getPublishingIdentity());
		assertEquals(BOB, reloaded.getViewIdentity());

		assertFalse(reloaded.completeSwitchIfDue(earliest - 1));
		assertNull(reloaded.getPublishingIdentity());
		assertTrue(reloaded.completeSwitchIfDue(earliest));
		assertFalse(reloaded.completeSwitchIfDue(earliest));
		assertEquals(BOB, reloaded.getPublishingIdentity());
		assertNull(reloaded.getPendingSwitch());

		StateStore afterSwitch = open();
		assertEquals(BOB, afterSwitch.getPublishingIdentity());
		assertNull(afterSwitch.getPendingSwitch());
	}

	/** The scenario of the review: the previous identity's first insert is still in flight when
	 *  the switch is requested. The switch must wait for it, and for its expiry. */
	@Test
	public void testSwitchWaitsForAnInsertInFlight() throws IOException {
		StateStore store = openAsAlice();
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0);
		int delay = 1000;
		PendingSwitch pending = store.switchIdentity(BOB, fixedRandom(delay));
		assertEquals(new PendingSwitch(ALICE, BOB, T0 + StateStore.MEMBER_EXPIRY + delay),
			pending);
		assertFalse(store.completeSwitchIfDue(T0 + DAY));

		long completed = T0 + 2 * MINUTE;
		store.recordEditionInserted(ALICE, ROOM, 0, completed, NONE);
		long earliest = completed + StateStore.MEMBER_EXPIRY + delay;
		assertEquals(earliest, store.getPendingSwitch().getEarliestPublishTime());
		assertEquals(earliest, open().getPendingSwitch().getEarliestPublishTime());
		assertFalse(store.completeSwitchIfDue(earliest - 1));
		assertTrue(store.completeSwitchIfDue(earliest));
		assertEquals(BOB, store.getPublishingIdentity());
	}

	@Test
	public void testFailedInsertPostponesTheSwitch() throws IOException {
		StateStore store = openAsAlice();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0 + MINUTE);
		store.switchIdentity(BOB, fixedRandom(0));
		store.recordInsertFailed(ALICE, ROOM, 1, T0 + 4 * MINUTE);
		long earliest = T0 + 4 * MINUTE + StateStore.MEMBER_EXPIRY;
		assertEquals(earliest, store.getPendingSwitch().getEarliestPublishTime());
		assertTrue(store.completeSwitchIfDue(earliest));
	}

	/** An insert in flight when the node stopped may have reached the network at any time until
	 *  then: it is counted as failed at the time of loading. */
	@Test
	public void testInsertInFlightAtACrashIsEndedAtLoading() throws IOException {
		StateStore store = openAsAlice();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0 + MINUTE);
		store.switchIdentity(BOB, fixedRandom(0));

		long restart = T0 + 10 * MINUTE;
		StateStore reloaded = new StateStore(directory, restart);
		assertFalse(reloaded.isInsertInFlight(ALICE, ROOM));
		long earliest = restart + StateStore.MEMBER_EXPIRY;
		assertEquals(earliest, reloaded.getPendingSwitch().getEarliestPublishTime());
		// It was written: a later restart does not postpone the switch again.
		StateStore again = new StateStore(directory, restart + 60 * MINUTE);
		assertEquals(earliest, again.getPendingSwitch().getEarliestPublishTime());
		assertEquals(1, again.getNextEdition(ALICE, ROOM));
	}

	@Test
	public void testRandomDelayIsWithinItsBounds() throws IOException {
		Random random = new Random(42);
		for(int i = 0; i < 20; i++) {
			directory = new File(folder.getRoot(), "bounds" + i);
			StateStore store = openAsAlice();
			store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
			long earliest = store.switchIdentity(BOB, random).getEarliestPublishTime();
			assertTrue(earliest >= T0 + StateStore.MEMBER_EXPIRY);
			assertTrue(earliest <= T0 + StateStore.MEMBER_EXPIRY + StateStore.MAX_SWITCH_DELAY);
		}
	}

	@Test
	public void testChangingOrCancellingAPendingSwitch() throws IOException {
		StateStore store = openAsAlice();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		PendingSwitch toBob = store.switchIdentity(BOB, fixedRandom(1000));
		// Another target keeps the time: no new draw.
		PendingSwitch toCarol = store.switchIdentity(CAROL, noRandom());
		assertEquals(new PendingSwitch(ALICE, CAROL, toBob.getEarliestPublishTime()), toCarol);
		assertEquals(toCarol, open().getPendingSwitch());
		assertEquals(toCarol, store.switchIdentity(CAROL, noRandom()));
		// Back to the previous identity: cancelled, it publishes again.
		assertNull(store.switchIdentity(ALICE, noRandom()));
		assertNull(store.getPendingSwitch());
		StateStore reloaded = open();
		assertNull(reloaded.getPendingSwitch());
		assertEquals(ALICE, reloaded.getPublishingIdentity());
	}

	/** Cancelling and requesting again must not draw a new, maybe shorter, delay; an insert of
	 *  the previous identity in between allows a new draw. */
	@Test
	public void testCancelAndRequestAgainKeepsTheDelay() throws IOException {
		StateStore store = openAsAlice();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, NONE);
		PendingSwitch first = store.switchIdentity(BOB, fixedRandom(200000));
		assertNull(store.switchIdentity(ALICE, noRandom()));
		assertEquals(first, store.switchIdentity(BOB, noRandom()));
		assertNull(store.switchIdentity(ALICE, noRandom()));
		// Across a restart too.
		store = open();
		assertEquals(first, store.switchIdentity(BOB, noRandom()));

		assertNull(store.switchIdentity(ALICE, noRandom()));
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0 + MINUTE);
		store.recordEditionInserted(ALICE, ROOM, 1, T0 + MINUTE, NONE);
		assertEquals(new PendingSwitch(ALICE, BOB, T0 + MINUTE + StateStore.MEMBER_EXPIRY + 7),
			store.switchIdentity(BOB, fixedRandom(7)));
	}

	@Test
	public void testKnownMembersOnlyGrow() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 5, T0);
		store.recordMemberEdition(ROOM, BOB, 3, T0 + MINUTE);
		assertEquals(new KnownMember(5, T0 + MINUTE), store.getKnownMember(ROOM, BOB));
		store.recordMemberEdition(ROOM, BOB, 6, T0);
		store.close();
		assertEquals(new KnownMember(6, T0 + MINUTE), open().getKnownMember(ROOM, BOB));
		assertNull(store.getKnownMember(OTHER_ROOM, BOB));
	}

	@Test
	public void testHighestMessageReadNeverGoesBack() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 5, T0);
		assertEquals(KnownMember.NO_MESSAGE,
			store.getKnownMember(ROOM, BOB).getHighestMessageRead());
		store.recordHighestMessageRead(ROOM, BOB, 0);
		assertEquals(0, store.getKnownMember(ROOM, BOB).getHighestMessageRead());
		store.recordHighestMessageRead(ROOM, BOB, 41);
		store.recordHighestMessageRead(ROOM, BOB, 40);
		assertEquals(new KnownMember(5, T0, 41), store.getKnownMember(ROOM, BOB));
		// A new edition keeps it.
		store.recordMemberEdition(ROOM, BOB, 6, T0 + MINUTE);
		assertEquals(new KnownMember(6, T0 + MINUTE, 41), store.getKnownMember(ROOM, BOB));
		// It is per room.
		store.recordMemberEdition(OTHER_ROOM, BOB, 1, T0);
		assertEquals(KnownMember.NO_MESSAGE,
			store.getKnownMember(OTHER_ROOM, BOB).getHighestMessageRead());
		assertTrue(store.flushMembers());

		StateStore reloaded = open();
		assertEquals(new KnownMember(6, T0 + MINUTE, 41), reloaded.getKnownMember(ROOM, BOB));
		assertEquals(new KnownMember(1, T0), reloaded.getKnownMember(OTHER_ROOM, BOB));
		reloaded.recordHighestMessageRead(ROOM, BOB, 3);
		assertFalse(reloaded.flushMembers());
		reloaded.recordHighestMessageRead(ROOM, BOB, 42);
		assertTrue(reloaded.flushMembers());
		assertEquals(42, open().getKnownMember(ROOM, BOB).getHighestMessageRead());
	}

	/** The engine may read an edition which it does not record, for example one too old: the
	 *  message number read is then not recorded either, and the engine goes on. */
	@Test
	public void testMessageReadOfAnUnknownMemberIsNotRecorded() throws IOException {
		StateStore store = open();
		assertFalse(store.recordHighestMessageRead(ROOM, BOB, 0));
		assertNull(store.getKnownMember(ROOM, BOB));
		assertFalse(store.flushMembers());
		store.recordMemberEdition(ROOM, BOB, 0, T0);
		assertTrue(store.recordHighestMessageRead(ROOM, BOB, 0));
		assertTrue(store.recordHighestMessageRead(ROOM, BOB, 0));
		assertFalse(store.recordHighestMessageRead(OTHER_ROOM, BOB, 0));
		try {
			store.recordHighestMessageRead(ROOM, BOB, -1);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			new KnownMember(0, T0, -2);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		assertEquals(new KnownMember(0, T0, 0), store.getKnownMember(ROOM, BOB));
		assertNull(store.getKnownMember(OTHER_ROOM, BOB));
	}

	/** A damaged members file is set aside and read as empty, see
	 *  {@link #testDamagedMembersAreOnlyLost()}. */
	@Test
	public void testInvalidMessagesReadAreRefusedOnLoad() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 1, T0);
		store.recordHighestMessageRead(ROOM, BOB, 3);
		store.close();
		StateFile file = new StateFile(directory, StateStore.MEMBERS_FILE_NAME, false);
		byte[] valid = Files.readAllBytes(membersFile().toPath());
		int corrupt = 0;
		for(String value : new String[] { "-1", "-2", "x", "" }) {
			Files.write(membersFile().toPath(), valid);
			assertEquals(3, open().getKnownMember(ROOM, BOB).getHighestMessageRead());
			SimpleFieldSet invalid = StateFile.parse(membersFile());
			invalid.putOverwrite("Room.0.Member.0.HighestMessageRead", value);
			file.write(invalid);
			assertTrue(value, open().getKnownMembers(ROOM).isEmpty());
			assertEquals(value, ++corrupt, countCorruptFiles(StateStore.MEMBERS_FILE_NAME));
		}
	}

	@Test
	public void testPruningForgetsTheMessagesReadWithTheMember() throws IOException {
		StateStore store = open();
		long now = T0 + 40 * DAY;
		store.recordMemberEdition(ROOM, BOB, 1, now - 31 * DAY);
		store.recordHighestMessageRead(ROOM, BOB, 9);
		store.recordMemberEdition(ROOM, CAROL, 1, now - 29 * DAY);
		store.recordHighestMessageRead(ROOM, CAROL, 7);
		assertEquals(1, store.pruneKnownMembers(now));
		assertNull(store.getKnownMember(ROOM, BOB));
		store.close();
		StateStore reloaded = open();
		assertNull(reloaded.getKnownMember(ROOM, BOB));
		assertEquals(7, reloaded.getKnownMember(ROOM, CAROL).getHighestMessageRead());
	}

	@Test
	public void testPruningForgetsMembersAfter30Days() throws IOException {
		StateStore store = open();
		long now = T0 + 40 * DAY;
		store.recordMemberEdition(ROOM, BOB, 1, now - 31 * DAY);
		store.recordMemberEdition(ROOM, CAROL, 1, now - 29 * DAY);
		store.recordMemberEdition(OTHER_ROOM, BOB, 1, now - 30 * DAY);
		store.recordMemberEdition(OTHER_ROOM, CAROL, 1, now - 30 * DAY - 1);
		store.recordMemberEdition("old-room", ALICE, 1, now - 35 * DAY);
		store.close();

		assertEquals(3, store.pruneKnownMembers(now));
		assertEquals(0, store.pruneKnownMembers(now));
		assertTrue(store.flushMembers());
		StateStore reloaded = open();
		assertEquals(Collections.singleton(CAROL), reloaded.getKnownMembers(ROOM).keySet());
		assertEquals(Collections.singleton(BOB), reloaded.getKnownMembers(OTHER_ROOM).keySet());
		assertTrue(reloaded.getKnownMembers("old-room").isEmpty());
		String content = new String(Files.readAllBytes(membersFile().toPath()),
			StandardCharsets.UTF_8);
		assertFalse(content, content.contains("old-room"));
	}

	@Test
	public void testLookupsWhichFoundNothingAreKept() throws IOException {
		StateStore store = open();
		assertEquals(StateStore.NO_TIME, store.getNoEditionFoundTime(ROOM, BOB));
		store.recordNoEditionFound(ROOM, BOB, T0 + MINUTE);
		assertEquals(T0 + MINUTE, store.getNoEditionFoundTime(ROOM, BOB));
		// The time never goes back.
		store.recordNoEditionFound(ROOM, BOB, T0);
		assertEquals(T0 + MINUTE, store.getNoEditionFoundTime(ROOM, BOB));
		store.recordNoEditionFound(OTHER_ROOM, CAROL, T0);
		assertEquals(StateStore.NO_TIME, store.getNoEditionFoundTime(OTHER_ROOM, BOB));
		// It is not a known member: it is not polled as one (protocol, section 6.1).
		assertNull(store.getKnownMember(ROOM, BOB));
		assertTrue(store.getKnownMembers(ROOM).isEmpty());
		assertTrue(store.flushMembers());
		assertFalse(store.flushMembers());

		StateStore reloaded = open();
		assertEquals(T0 + MINUTE, reloaded.getNoEditionFoundTime(ROOM, BOB));
		assertEquals(T0, reloaded.getNoEditionFoundTime(OTHER_ROOM, CAROL));
		reloaded.recordNoEditionFound(ROOM, BOB, T0 + 2 * MINUTE);
		assertTrue(reloaded.flushMembers());
		assertEquals(T0 + 2 * MINUTE, open().getNoEditionFoundTime(ROOM, BOB));
		try {
			reloaded.recordNoEditionFound(ROOM, BOB, T0 / 1000);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}

	@Test
	public void testAnEditionReceivedEndsTheLookupsWhichFoundNothing() throws IOException {
		StateStore store = open();
		store.recordNoEditionFound(ROOM, BOB, T0);
		store.recordNoEditionFound(OTHER_ROOM, BOB, T0);
		store.recordMemberEdition(ROOM, BOB, 0, T0 + MINUTE);
		assertEquals(StateStore.NO_TIME, store.getNoEditionFoundTime(ROOM, BOB));
		assertEquals(T0, store.getNoEditionFoundTime(OTHER_ROOM, BOB));
		// A member known in the room did publish there.
		store.recordNoEditionFound(ROOM, BOB, T0 + 2 * MINUTE);
		assertEquals(StateStore.NO_TIME, store.getNoEditionFoundTime(ROOM, BOB));
		store.close();
		StateStore reloaded = open();
		assertEquals(StateStore.NO_TIME, reloaded.getNoEditionFoundTime(ROOM, BOB));
		assertEquals(new KnownMember(0, T0 + MINUTE), reloaded.getKnownMember(ROOM, BOB));
		assertEquals(T0, reloaded.getNoEditionFoundTime(OTHER_ROOM, BOB));
		assertTrue(reloaded.getKnownMembers(OTHER_ROOM).isEmpty());
	}

	/** The time of the last lookup which found nothing counts, with a retention shorter than
	 *  the one of the known members. */
	@Test
	public void testPruningForgetsTheLookupsWhichFoundNothingAfter7Days() throws IOException {
		assertEquals(7 * DAY, StateStore.NO_EDITION_RETENTION);
		StateStore store = open();
		long now = T0 + 40 * DAY;
		store.recordNoEditionFound(ROOM, BOB, now - 8 * DAY);
		store.recordNoEditionFound(ROOM, CAROL, now - 7 * DAY);
		store.recordNoEditionFound("old-room", BOB, now - 7 * DAY - 1);
		store.recordMemberEdition(ROOM, ALICE, 1, now - 32 * DAY);
		// A later lookup which finds nothing again renews it.
		store.recordNoEditionFound(OTHER_ROOM, BOB, now - 10 * DAY);
		store.recordNoEditionFound(OTHER_ROOM, BOB, now - DAY);
		store.close();

		assertEquals(3, store.pruneKnownMembers(now));
		assertEquals(0, store.pruneKnownMembers(now));
		assertTrue(store.flushMembers());
		StateStore reloaded = open();
		assertEquals(StateStore.NO_TIME, reloaded.getNoEditionFoundTime(ROOM, BOB));
		assertEquals(now - 7 * DAY, reloaded.getNoEditionFoundTime(ROOM, CAROL));
		assertEquals(now - DAY, reloaded.getNoEditionFoundTime(OTHER_ROOM, BOB));
		assertEquals(StateStore.NO_TIME, reloaded.getNoEditionFoundTime("old-room", BOB));
		assertNull(reloaded.getKnownMember(ROOM, ALICE));
		String content = new String(Files.readAllBytes(membersFile().toPath()),
			StandardCharsets.UTF_8);
		assertFalse(content, content.contains("old-room"));
	}

	@Test
	public void testInvalidLookupsWhichFoundNothingAreRefusedOnLoad() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 1, T0);
		store.recordNoEditionFound(ROOM, CAROL, T0);
		store.close();
		StateFile file = new StateFile(directory, StateStore.MEMBERS_FILE_NAME, false);
		byte[] valid = Files.readAllBytes(membersFile().toPath());
		int corrupt = 0;
		for(String[] change : new String[][] {
				{ "Room.0.NoEditionFound.0.Time", "-1" },
				{ "Room.0.NoEditionFound.0.Time", String.valueOf(T0 / 1000) },
				{ "Room.0.NoEditionFound.0.Time", "4102444800000" },
				{ "Room.0.NoEditionFound.0.Time", "" },
				{ "Room.0.NoEditionFound.0.Identity", "" },
				{ "Room.0.NoEditionFound.0.Identity", BOB },
				{ "Room.0.NoEditionFound.1.Identity", CAROL } }) {
			Files.write(membersFile().toPath(), valid);
			assertEquals(T0, open().getNoEditionFoundTime(ROOM, CAROL));
			SimpleFieldSet invalid = StateFile.parse(membersFile());
			invalid.putOverwrite(change[0], change[1]);
			if(change[0].startsWith("Room.0.NoEditionFound.1."))
				invalid.putOverwrite("Room.0.NoEditionFound.1.Time", String.valueOf(T0));
			file.write(invalid);
			StateStore reloaded = open();
			assertEquals(change[0] + "=" + change[1], StateStore.NO_TIME,
				reloaded.getNoEditionFoundTime(ROOM, CAROL));
			assertNull(reloaded.getKnownMember(ROOM, BOB));
			assertEquals(++corrupt, countCorruptFiles(StateStore.MEMBERS_FILE_NAME));
		}
	}

	/** The files written before the topics, the messages read and the lookups which found
	 *  nothing were kept still load: these keys are optional. */
	@Test
	public void testFilesWithoutTheOptionalKeysLoad() throws IOException {
		assertTrue(directory.mkdirs());
		SimpleFieldSet state = new SimpleFieldSet(true);
		state.put("Version", 1);
		state.putSingle("Identity", ALICE);
		state.putSingle("JoinedRoom.0", ROOM);
		state.putSingle("Publication.0.Identity", ALICE);
		state.putSingle("Publication.0.Room", ROOM);
		state.put("Publication.0.NextMessageNumber", 3);
		state.put("Publication.0.NextEdition", 2);
		state.put("Publication.0.InsertsStarted", 2);
		state.put("Publication.0.LastEditionTime", T0);
		new StateFile(directory, StateStore.STATE_FILE_NAME, true).write(state);
		SimpleFieldSet members = new SimpleFieldSet(true);
		members.put("Version", 1);
		members.putSingle("Room.0.Name", ROOM);
		members.putSingle("Room.0.Member.0.Identity", BOB);
		members.put("Room.0.Member.0.Edition", 7);
		members.put("Room.0.Member.0.Received", T0);
		new StateFile(directory, StateStore.MEMBERS_FILE_NAME, false).write(members);

		StateStore store = open();
		assertEquals(ALICE, store.getPublishingIdentity());
		assertEquals(3, store.getNextMessageNumber(ALICE, ROOM));
		assertNull(store.getOwnTopic(ALICE, ROOM));
		assertEquals(new KnownMember(7, T0), store.getKnownMember(ROOM, BOB));
		assertEquals(KnownMember.NO_MESSAGE,
			store.getKnownMember(ROOM, BOB).getHighestMessageRead());
		assertEquals(StateStore.NO_TIME, store.getNoEditionFoundTime(ROOM, BOB));
		assertEquals(0, countCorruptFiles(StateStore.STATE_FILE_NAME));
		assertEquals(0, countCorruptFiles(StateStore.MEMBERS_FILE_NAME));

		// The new values are added to them.
		store.setOwnTopic(ALICE, ROOM, "topic", T0);
		store.recordHighestMessageRead(ROOM, BOB, 12);
		store.recordNoEditionFound(ROOM, CAROL, T0);
		store.close();
		StateStore reloaded = open();
		assertEquals(new OwnTopic("topic", T0), reloaded.getOwnTopic(ALICE, ROOM));
		assertEquals(new KnownMember(7, T0, 12), reloaded.getKnownMember(ROOM, BOB));
		assertEquals(T0, reloaded.getNoEditionFoundTime(ROOM, CAROL));
	}

	/** An earlier version of Freechat which read a room with only NoEditionFound entries keeps
	 *  it as a room without members, and writes its name alone. */
	@Test
	public void testMembersFileWithARoomWithoutEntriesLoads() throws IOException {
		assertTrue(directory.mkdirs());
		SimpleFieldSet members = new SimpleFieldSet(true);
		members.put("Version", 1);
		members.putSingle("Room.0.Name", OTHER_ROOM);
		members.putSingle("Room.1.Name", ROOM);
		members.putSingle("Room.1.Member.0.Identity", BOB);
		members.put("Room.1.Member.0.Edition", 7);
		members.put("Room.1.Member.0.Received", T0);
		new StateFile(directory, StateStore.MEMBERS_FILE_NAME, false).write(members);
		StateStore store = open();
		assertEquals(0, countCorruptFiles(StateStore.MEMBERS_FILE_NAME));
		assertTrue(store.getKnownMembers(OTHER_ROOM).isEmpty());
		assertEquals(new KnownMember(7, T0), store.getKnownMember(ROOM, BOB));
		// The empty room is not written again.
		store.recordMemberEdition(ROOM, BOB, 8, T0);
		store.close();
		String content = new String(Files.readAllBytes(membersFile().toPath()),
			StandardCharsets.UTF_8);
		assertFalse(content, content.contains(OTHER_ROOM));
		assertEquals(new KnownMember(8, T0), open().getKnownMember(ROOM, BOB));
	}

	/** The layout of the members file: the optional keys are absent when unset, and every
	 *  member keeps the keys Identity, Edition and Received, which an earlier version of
	 *  Freechat requires. */
	@Test
	public void testMembersFileFormatIsReadable() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 7, T0);
		store.recordHighestMessageRead(ROOM, BOB, 12);
		store.recordMemberEdition(ROOM, CAROL, 2, T0);
		store.recordNoEditionFound(ROOM, ALICE, T0 + MINUTE);
		store.recordNoEditionFound(OTHER_ROOM, BOB, T0);
		store.close();
		String content = new String(Files.readAllBytes(membersFile().toPath()),
			StandardCharsets.UTF_8);
		String expected = "Version=1\n"
			+ "Room.0.Name=" + OTHER_ROOM + "\n"
			+ "Room.0.NoEditionFound.0.Identity=" + BOB + "\n"
			+ "Room.0.NoEditionFound.0.Time=" + T0 + "\n"
			+ "Room.1.Name=" + ROOM + "\n"
			+ "Room.1.Member.0.Edition=7\n"
			+ "Room.1.Member.0.HighestMessageRead=12\n"
			+ "Room.1.Member.0.Identity=" + BOB + "\n"
			+ "Room.1.Member.0.Received=" + T0 + "\n"
			+ "Room.1.Member.1.Edition=2\n"
			+ "Room.1.Member.1.Identity=" + CAROL + "\n"
			+ "Room.1.Member.1.Received=" + T0 + "\n"
			+ "Room.1.NoEditionFound.0.Identity=" + ALICE + "\n"
			+ "Room.1.NoEditionFound.0.Time=" + (T0 + MINUTE) + "\n"
			+ "End\n";
		assertTrue(content, content.startsWith(expected));
	}

	@Test
	public void testIgnoreList() throws IOException {
		StateStore store = open();
		assertTrue(store.ignore(BOB));
		assertFalse(store.ignore(BOB));
		assertTrue(store.ignore(CAROL));
		assertTrue(store.unignore(BOB));
		assertFalse(store.unignore(BOB));
		StateStore reloaded = open();
		assertEquals(Collections.singleton(CAROL), reloaded.getIgnoredIdentities());
		assertFalse(reloaded.isIgnored(BOB));
	}

	@Test
	public void testFileFormatIsReadable() throws IOException {
		StateStore store = openAsAlice();
		store.joinRoom(ROOM);
		store.beginInsert(ALICE, ROOM, StateStore.NEW_EDITION, T0);
		store.recordEditionInserted(ALICE, ROOM, 0, T0,
			Collections.singletonList(new PublishedMessage(0, T0, "hi", true)));
		store.setOwnTopic(ALICE, ROOM, "", T0);
		String content = new String(Files.readAllBytes(stateFile().toPath()),
			StandardCharsets.UTF_8);
		String expected = "Identity=" + ALICE + "\n"
			+ "Version=1\n"
			+ "JoinedRoom.0=" + ROOM + "\n"
			+ "Publication.0.Identity=" + ALICE + "\n"
			+ "Publication.0.InsertsStarted=1\n"
			+ "Publication.0.LastEditionStarted=0\n"
			+ "Publication.0.LastEditionTime=" + T0 + "\n"
			+ "Publication.0.NextEdition=1\n"
			+ "Publication.0.NextMessageNumber=1\n"
			+ "Publication.0.Room=" + ROOM + "\n"
			+ "Publication.0.Message.0.Action=true\n"
			+ "Publication.0.Message.0.Number=0\n"
			+ "Publication.0.Message.0.Text=hi\n"
			+ "Publication.0.Message.0.Time=" + T0 + "\n"
			+ "Topic.0.Identity=" + ALICE + "\n"
			+ "Topic.0.Room=" + ROOM + "\n"
			+ "Topic.0.Text=\n"
			+ "Topic.0.Time=" + T0 + "\n"
			+ "End\n";
		assertTrue(content, content.startsWith(expected));
		assertTrue(content, content.substring(expected.length()).matches("CRC32=[0-9a-f]{8}\n"));
	}

	/** Several threads change the store at once: no number is handed out twice, and nothing is
	 *  lost. */
	@Test
	public void testConcurrentUpdates() throws Exception {
		final StateStore store = openAsAlice();
		final int threads = 8;
		final int perThread = 25;
		ExecutorService executor = Executors.newFixedThreadPool(threads * 2 + 1);
		final CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<List<Long>>> numbers = new ArrayList<Future<List<Long>>>();
			List<Future<Void>> others = new ArrayList<Future<Void>>();
			for(int t = 0; t < threads; t++) {
				final int thread = t;
				numbers.add(executor.submit(new Callable<List<Long>>() {
					@Override
					public List<Long> call() throws Exception {
						start.await();
						List<Long> taken = new ArrayList<Long>();
						for(int i = 0; i < perThread; i++)
							taken.add(store.takeMessageNumber(ALICE, ROOM));
						return taken;
					}
				}));
				others.add(executor.submit(new Callable<Void>() {
					@Override
					public Void call() throws Exception {
						start.await();
						for(int i = 0; i < perThread; i++) {
							store.recordMemberEdition(ROOM, "member" + thread, i, T0 + i);
							String room = "room" + thread;
							assertEquals(i, store.beginInsert(ALICE, room, StateStore.NEW_EDITION, T0));
							store.recordEditionInserted(ALICE, room, i, T0, NONE);
							if(i == 0)
								store.joinRoom(room);
						}
						return null;
					}
				}));
			}
			others.add(executor.submit(new Callable<Void>() {
				@Override
				public Void call() throws Exception {
					start.await();
					for(int i = 0; i < perThread; i++)
						store.flushMembers();
					return null;
				}
			}));
			start.countDown();
			Set<Long> all = new HashSet<Long>();
			for(Future<List<Long>> future : numbers) {
				for(Long number : future.get(60, TimeUnit.SECONDS))
					assertTrue("Handed out twice: " + number, all.add(number));
			}
			for(Future<Void> future : others)
				future.get(60, TimeUnit.SECONDS);
			assertEquals(threads * perThread, all.size());
			assertEquals(threads * perThread - 1, (long) Collections.max(all));
		} finally {
			executor.shutdownNow();
		}
		store.close();

		StateStore reloaded = open();
		assertEquals(threads * perThread, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(threads, reloaded.getRooms().size());
		Map<String, KnownMember> members = reloaded.getKnownMembers(ROOM);
		assertEquals(threads, members.size());
		for(int t = 0; t < threads; t++) {
			assertEquals(new KnownMember(perThread - 1, T0 + perThread - 1),
				members.get("member" + t));
			assertEquals(perThread, reloaded.getNextEdition(ALICE, "room" + t));
		}
		assertEquals(ALICE, reloaded.getPublishingIdentity());
	}
}
