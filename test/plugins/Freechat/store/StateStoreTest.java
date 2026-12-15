/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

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

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private File directory;

	@Before
	public void setUp() throws IOException {
		directory = new File(folder.getRoot(), "freechat");
	}

	private StateStore open() throws IOException {
		return new StateStore(directory);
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

	private File membersBackup() {
		return new File(directory, StateStore.MEMBERS_FILE_NAME + StateFile.BACKUP_SUFFIX);
	}

	/** A Random whose draws are always the given value, to check that the delay is drawn once. */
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

	@Test
	public void testNewDirectoryGivesAnEmptyState() throws IOException {
		StateStore store = open();
		assertTrue(directory.isDirectory());
		assertNull(store.getActiveIdentity());
		assertNull(store.getPendingSwitch());
		assertTrue(store.getRooms().isEmpty());
		assertTrue(store.getIgnoredIdentities().isEmpty());
		assertEquals(0, store.getNextMessageNumber(ALICE, ROOM));
		assertEquals(0, store.getNextEdition(ALICE, ROOM));
		assertEquals(StateStore.NO_TIME, store.getLastEditionTime(ALICE, ROOM));
		assertEquals(StateStore.NO_TIME, store.getLastEditionTime(ALICE));
		assertTrue(store.getLastMessages(ALICE, ROOM).isEmpty());
		assertTrue(store.getKnownMembers(ROOM).isEmpty());
		assertNull(store.getKnownMember(ROOM, BOB));
		// Reading writes nothing.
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
		store.recordEditionInserted(ALICE, ROOM, 0, T0 + MINUTE, messages);
		store.recordMemberEdition(ROOM, BOB, 7, T0 + 2 * MINUTE);
		store.recordMemberEdition(OTHER_ROOM, CAROL, 3, T0);

		StateStore reloaded = open();
		assertEquals(ALICE, reloaded.getActiveIdentity());
		assertNull(reloaded.getPendingSwitch());
		assertEquals(new TreeSet<String>(Arrays.asList(OTHER_ROOM, ROOM)), reloaded.getRooms());
		assertEquals(Collections.singleton(CAROL), reloaded.getIgnoredIdentities());
		assertTrue(reloaded.isIgnored(CAROL));
		assertFalse(reloaded.isIgnored(BOB));
		assertEquals(2, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(1, reloaded.getNextEdition(ALICE, ROOM));
		assertEquals(T0 + MINUTE, reloaded.getLastEditionTime(ALICE, ROOM));
		assertEquals(messages, reloaded.getLastMessages(ALICE, ROOM));
		assertEquals(new KnownMember(7, T0 + 2 * MINUTE), reloaded.getKnownMember(ROOM, BOB));
		assertEquals(Collections.singletonMap(CAROL, new KnownMember(3, T0)),
			reloaded.getKnownMembers(OTHER_ROOM));
		// The counters of a room are not those of another.
		assertEquals(0, reloaded.getNextMessageNumber(ALICE, OTHER_ROOM));
		assertEquals(0, reloaded.getNextEdition(BOB, ROOM));
	}

	/** Texts are stored as they are, whatever the characters which SimpleFieldSet treats
	 *  specially elsewhere. */
	@Test
	public void testTextsWithSpecialCharactersSurviveAReload() throws IOException {
		StateStore store = open();
		List<PublishedMessage> messages = Arrays.asList(
			new PublishedMessage(0, T0, "  a=b;c.d ==e # é日本  ", false),
			new PublishedMessage(1, T0, "", false));
		store.recordEditionInserted(ALICE, ROOM, 0, T0, messages);
		store.recordEditionInserted(ALICE, ROOM, 1, T0, Collections.singletonList(
			new PublishedMessage(2, T0, "#=End", false)));
		assertEquals(Arrays.asList(messages.get(1), new PublishedMessage(2, T0, "#=End", false)),
			open().getLastMessages(ALICE, ROOM));
		store.recordEditionInserted(ALICE, ROOM, 2, T0, Collections.singletonList(
			new PublishedMessage(3, T0, "=x", false)));
		assertEquals("=x", open().getLastMessages(ALICE, ROOM).get(1).getText());
	}

	@Test
	public void testLineBreaksAreRefused() throws IOException {
		StateStore store = open();
		for(String bad : new String[] { "a\nb", "a\rb", "" }) {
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
		try {
			new PublishedMessage(0, T0, "two\nlines", false);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}

	@Test
	public void testMessageNumbersNeverGoBack() throws IOException {
		StateStore store = open();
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
		List<PublishedMessage> none = Collections.emptyList();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, none);
		store.recordEditionInserted(ALICE, ROOM, 1, T0 + MINUTE, none);
		assertEquals(2, store.getNextEdition(ALICE, ROOM));
		// An older edition recorded again, for example after a collision.
		store.recordEditionInserted(ALICE, ROOM, 0, T0, none);
		assertEquals(2, store.getNextEdition(ALICE, ROOM));
		assertEquals(T0 + MINUTE, store.getLastEditionTime(ALICE, ROOM));
		// A jump, for example after a collision with an edition inserted before a crash.
		store.recordEditionInserted(ALICE, ROOM, 5, T0 + 2 * MINUTE, none);
		StateStore reloaded = open();
		assertEquals(6, reloaded.getNextEdition(ALICE, ROOM));
		assertEquals(T0 + 2 * MINUTE, reloaded.getLastEditionTime(ALICE, ROOM));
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
		store.recordEditionInserted(ALICE, ROOM, 1, T0,
			Collections.<PublishedMessage>emptyList());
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
		StateStore store = open();
		store.joinRoom(ROOM);
		assertFalse(store.joinRoom(ROOM));
		store.takeMessageNumber(ALICE, ROOM);
		store.recordEditionInserted(ALICE, ROOM, 0, T0,
			Collections.<PublishedMessage>emptyList());
		assertTrue(store.leaveRoom(ROOM));
		assertFalse(store.leaveRoom(ROOM));
		StateStore reloaded = open();
		assertTrue(reloaded.getRooms().isEmpty());
		assertEquals(1, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(1, reloaded.getNextEdition(ALICE, ROOM));
	}

	/** If the write fails, nothing changes in memory either: the number is not handed out, and
	 *  the next call hands out the same one. */
	@Test
	public void testFailedWriteChangesNothing() throws IOException {
		StateStore store = open();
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
			store.joinRoom(ROOM);
			fail();
		} catch(IOException e) {
			// Expected.
		}
		assertEquals(1, store.getNextMessageNumber(ALICE, ROOM));
		assertTrue(store.getRooms().isEmpty());
		assertTrue(temporary.delete());
		assertEquals(1, store.takeMessageNumber(ALICE, ROOM));
		assertEquals(2, open().getNextMessageNumber(ALICE, ROOM));
	}

	@Test
	public void testDamagedFileFallsBackToTheBackupWithoutLosingCounters() throws IOException {
		StateStore store = open();
		for(int i = 0; i < 3; i++)
			store.takeMessageNumber(ALICE, ROOM);
		store.recordEditionInserted(ALICE, ROOM, 4, T0,
			Collections.<PublishedMessage>emptyList());

		byte[] bytes = Files.readAllBytes(stateFile().toPath());
		String text = new String(bytes, StandardCharsets.UTF_8);
		int digit = text.indexOf("NextMessageNumber=3") + "NextMessageNumber=".length();
		bytes[digit] = '0';
		Files.write(stateFile().toPath(), bytes);

		StateStore reloaded = open();
		assertEquals(3, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(5, reloaded.getNextEdition(ALICE, ROOM));
		// The damaged file was replaced at once.
		StateFile.parse(stateFile());
		assertTrue(new File(directory,
			StateStore.STATE_FILE_NAME + StateFile.CORRUPT_SUFFIX).exists());
	}

	@Test
	public void testTruncatedFileFallsBackToTheBackup() throws IOException {
		StateStore store = open();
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
		StateStore store = open();
		store.takeMessageNumber(ALICE, ROOM);
		assertTrue(stateFile().delete());
		assertEquals(1, open().getNextMessageNumber(ALICE, ROOM));
		assertTrue(stateFile().exists());
	}

	/** Starting afresh would number the messages from 0 again: the store refuses to load. */
	@Test
	public void testBothCopiesDamagedIsAnError() throws IOException {
		StateStore store = open();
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

	@Test
	public void testLaterFormatVersionIsRefused() throws IOException {
		open().joinRoom(ROOM);
		SimpleFieldSet later = new SimpleFieldSet(true);
		later.put("Version", StateStore.FORMAT_VERSION + 1);
		new StateFile(directory, StateStore.STATE_FILE_NAME).write(later);
		try {
			open();
			fail();
		} catch(IOException e) {
			// Expected: a downgrade must not overwrite the counters of a later version.
		}
	}

	/** The members only save USK lookups: losing them is logged, not fatal. */
	@Test
	public void testDamagedMembersAreOnlyLost() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 1, T0);
		store.takeMessageNumber(ALICE, ROOM);
		Files.write(membersFile().toPath(), new byte[] { 'x' });
		Files.write(membersBackup().toPath(), new byte[] { 'y' });
		StateStore reloaded = open();
		assertTrue(reloaded.getKnownMembers(ROOM).isEmpty());
		assertEquals(1, reloaded.getNextMessageNumber(ALICE, ROOM));
		reloaded.recordMemberEdition(ROOM, BOB, 2, T0);
		assertEquals(new KnownMember(2, T0), open().getKnownMember(ROOM, BOB));
	}

	@Test
	public void testFirstIdentityIsActiveAtOnce() throws IOException {
		StateStore store = open();
		assertNull(store.switchIdentity(ALICE, fixedRandom(0)));
		assertEquals(ALICE, store.getActiveIdentity());
		// An identity which never published has nothing to expire.
		assertNull(store.switchIdentity(BOB, fixedRandom(0)));
		assertEquals(BOB, open().getActiveIdentity());
	}

	@Test
	public void testSwitchWaitsForTheExpiryOfTheOldIdentity() throws IOException {
		StateStore store = open();
		store.switchIdentity(ALICE, new Random());
		List<PublishedMessage> none = Collections.emptyList();
		store.recordEditionInserted(ALICE, ROOM, 0, T0, none);
		store.recordEditionInserted(ALICE, OTHER_ROOM, 0, T0 + 3 * MINUTE, none);
		// Another identity's editions do not count.
		store.recordEditionInserted(CAROL, ROOM, 0, T0 + 60 * MINUTE, none);
		assertEquals(T0 + 3 * MINUTE, store.getLastEditionTime(ALICE));

		int delay = 123456;
		PendingSwitch pending = store.switchIdentity(BOB, fixedRandom(delay));
		long earliest = T0 + 3 * MINUTE + StateStore.MEMBER_EXPIRY + delay;
		assertEquals(new PendingSwitch(BOB, earliest), pending);
		assertEquals(ALICE, store.getActiveIdentity());

		// The time is stored: a restart does not draw the delay again.
		StateStore reloaded = open();
		assertEquals(pending, reloaded.getPendingSwitch());
		assertEquals(ALICE, reloaded.getActiveIdentity());

		assertFalse(reloaded.completeSwitchIfDue(earliest - 1));
		assertEquals(ALICE, reloaded.getActiveIdentity());
		assertTrue(reloaded.completeSwitchIfDue(earliest));
		assertFalse(reloaded.completeSwitchIfDue(earliest));
		assertEquals(BOB, reloaded.getActiveIdentity());
		assertNull(reloaded.getPendingSwitch());

		StateStore afterSwitch = open();
		assertEquals(BOB, afterSwitch.getActiveIdentity());
		assertNull(afterSwitch.getPendingSwitch());
	}

	@Test
	public void testRandomDelayIsWithinItsBounds() throws IOException {
		Random random = new Random(42);
		for(int i = 0; i < 20; i++) {
			directory = new File(folder.getRoot(), "bounds" + i);
			StateStore store = open();
			store.switchIdentity(ALICE, random);
			store.recordEditionInserted(ALICE, ROOM, 0, T0,
				Collections.<PublishedMessage>emptyList());
			long earliest = store.switchIdentity(BOB, random).getEarliestPublishTime();
			assertTrue(earliest >= T0 + StateStore.MEMBER_EXPIRY);
			assertTrue(earliest <= T0 + StateStore.MEMBER_EXPIRY + StateStore.MAX_SWITCH_DELAY);
		}
	}

	@Test
	public void testChangingOrCancellingAPendingSwitch() throws IOException {
		StateStore store = open();
		store.switchIdentity(ALICE, new Random());
		store.recordEditionInserted(ALICE, ROOM, 0, T0,
			Collections.<PublishedMessage>emptyList());
		PendingSwitch toBob = store.switchIdentity(BOB, fixedRandom(1000));
		// Another target keeps the time: no new draw.
		PendingSwitch toCarol = store.switchIdentity(CAROL, fixedRandom(9999));
		assertEquals(new PendingSwitch(CAROL, toBob.getEarliestPublishTime()), toCarol);
		assertEquals(toCarol, open().getPendingSwitch());
		// Back to the active identity: cancelled.
		assertNull(store.switchIdentity(ALICE, fixedRandom(0)));
		assertNull(store.getPendingSwitch());
		StateStore reloaded = open();
		assertNull(reloaded.getPendingSwitch());
		assertEquals(ALICE, reloaded.getActiveIdentity());
	}

	@Test
	public void testKnownMembersOnlyGrow() throws IOException {
		StateStore store = open();
		store.recordMemberEdition(ROOM, BOB, 5, T0);
		store.recordMemberEdition(ROOM, BOB, 3, T0 + MINUTE);
		assertEquals(new KnownMember(5, T0 + MINUTE), store.getKnownMember(ROOM, BOB));
		store.recordMemberEdition(ROOM, BOB, 6, T0);
		assertEquals(new KnownMember(6, T0 + MINUTE), open().getKnownMember(ROOM, BOB));
		assertNull(store.getKnownMember(OTHER_ROOM, BOB));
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

		assertEquals(3, store.pruneKnownMembers(now));
		assertEquals(0, store.pruneKnownMembers(now));
		StateStore reloaded = open();
		assertEquals(Collections.singleton(CAROL), reloaded.getKnownMembers(ROOM).keySet());
		assertEquals(Collections.singleton(BOB), reloaded.getKnownMembers(OTHER_ROOM).keySet());
		assertTrue(reloaded.getKnownMembers("old-room").isEmpty());
		String content = new String(Files.readAllBytes(membersFile().toPath()),
			StandardCharsets.UTF_8);
		assertFalse(content, content.contains("old-room"));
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
		StateStore store = open();
		store.switchIdentity(ALICE, new Random());
		store.joinRoom(ROOM);
		store.recordEditionInserted(ALICE, ROOM, 0, T0,
			Collections.singletonList(new PublishedMessage(0, T0, "hi", true)));
		String content = new String(Files.readAllBytes(stateFile().toPath()),
			StandardCharsets.UTF_8);
		String expected = "ActiveIdentity=" + ALICE + "\n"
			+ "Version=1\n"
			+ "JoinedRoom.0=" + ROOM + "\n"
			+ "Publication.0.Identity=" + ALICE + "\n"
			+ "Publication.0.LastEditionTime=" + T0 + "\n"
			+ "Publication.0.NextEdition=1\n"
			+ "Publication.0.NextMessageNumber=1\n"
			+ "Publication.0.Room=" + ROOM + "\n"
			+ "Publication.0.Message.0.Action=true\n"
			+ "Publication.0.Message.0.Number=0\n"
			+ "Publication.0.Message.0.Text=hi\n"
			+ "Publication.0.Message.0.Time=" + T0 + "\n"
			+ "End\n";
		assertTrue(content, content.startsWith(expected));
		assertTrue(content, content.substring(expected.length()).matches("CRC32=[0-9a-f]{8}\n"));
	}

	/** Several threads change the store at once: no number is handed out twice, and nothing is
	 *  lost. */
	@Test
	public void testConcurrentUpdates() throws Exception {
		final StateStore store = open();
		final int threads = 8;
		final int perThread = 25;
		ExecutorService executor = Executors.newFixedThreadPool(threads * 2);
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
							store.recordEditionInserted(BOB, "room" + thread, i, T0,
								Collections.<PublishedMessage>emptyList());
							if(i == 0)
								store.joinRoom("room" + thread);
						}
						return null;
					}
				}));
			}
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

		StateStore reloaded = open();
		assertEquals(threads * perThread, reloaded.getNextMessageNumber(ALICE, ROOM));
		assertEquals(threads, reloaded.getRooms().size());
		Map<String, KnownMember> members = reloaded.getKnownMembers(ROOM);
		assertEquals(threads, members.size());
		for(int t = 0; t < threads; t++) {
			assertEquals(new KnownMember(perThread - 1, T0 + perThread - 1),
				members.get("member" + t));
			assertEquals(perThread, reloaded.getNextEdition(BOB, "room" + t));
		}
		assertNull(reloaded.getActiveIdentity());
	}
}
