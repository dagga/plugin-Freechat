/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import plugins.Freechat.engine.ReaderFakes.Directory;
import plugins.Freechat.engine.ReaderFakes.Fetch;
import plugins.Freechat.engine.ReaderFakes.Fetcher;
import plugins.Freechat.engine.ReaderFakes.Listener;
import plugins.Freechat.engine.ReaderFakes.Lookup;
import plugins.Freechat.engine.ReaderFakes.Lookups;
import plugins.Freechat.engine.ReaderFakes.Member;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.Topic;
import plugins.Freechat.store.KnownMember;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.WoTClient;
import plugins.Freechat.wot.WoTException;

public final class RoomReaderTest {

	private static final RoomName ROOM = RoomName.parse("hyphanet");
	private static final RoomName OTHER_ROOM = RoomName.parse("freechat-dev");
	private static final long SECOND = TimeUnit.SECONDS.toMillis(1);
	private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);
	private static final long DAY = TimeUnit.DAYS.toMillis(1);

	private static final Member VIEW = new Member("view", 1);
	private static final Member ALICE = new Member("alice", 2);
	private static final Member BOB = new Member("bob", 3);
	private static final Member CAROL = new Member("carol", 4);
	private static final Member VIEW2 = new Member("view2", 5);

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private File directoryFile;
	private ManualExecutor executor;
	private Fetcher fetcher;
	private Lookups lookups;
	private Directory directory;
	private StateStore store;
	private Listener listener;
	private List<Runnable> flushJobs;
	private RoomReader reader;

	@Before
	public void setUp() throws IOException {
		directoryFile = new File(folder.getRoot(), "freechat");
		executor = new ManualExecutor();
		fetcher = new Fetcher();
		lookups = new Lookups();
		directory = new Directory();
		directory.own.add(VIEW.own());
		directory.own.add(VIEW2.own());
		store = new StateStore(directoryFile);
		store.switchIdentity(VIEW.id, new Random(1));
		store.joinRoom(ROOM.toString());
		listener = new Listener(VIEW, ALICE, BOB, CAROL, VIEW2);
		flushJobs = new ArrayList<Runnable>();
		reader = new RoomReader(executor, fetcher, lookups, directory, store, new Random(42),
			listener, flushJobs::add);
	}

	// Helpers --------------------------------------------------------------------------------

	private long nowSeconds() {
		return TimeUnit.MILLISECONDS.toSeconds(executor.currentTimeMillis());
	}

	private static List<Identity> identities(String view, Member... members) {
		List<Identity> list = new ArrayList<Identity>();
		for(Member member : members)
			list.add(member.identity(view, 10));
		return list;
	}

	/** Starts the reader, and gives it the members which WoT accepts. */
	private void start(Member... accepted) {
		reader.start();
		executor.runReady();
		assertEquals(Arrays.asList(VIEW.id), directory.memberViews);
		directory.lastMemberReply().complete(identities(VIEW.id, accepted));
		executor.runReady();
	}

	/** A member whose last edition was read just now. */
	private void known(Member member, long lastEdition) {
		store.recordMemberEdition(ROOM.toString(), member.id, lastEdition, ManualExecutor.START);
	}

	/** A member whose last edition was read a day ago. */
	private void knownLongAgo(Member member, long lastEdition) {
		store.recordMemberEdition(ROOM.toString(), member.id, lastEdition,
			ManualExecutor.START - DAY);
	}

	private byte[] edition(long time, Presence presence, Topic topic, List<Message> messages,
			List<String> seen) {
		return EditionEncoder.encode(new Edition(ROOM, time, presence, topic, messages, seen));
	}

	private byte[] here(Message... messages) {
		return edition(nowSeconds(), Presence.HERE, null, Arrays.asList(messages),
			Collections.<String>emptyList());
	}

	private byte[] hereSeeing(Member... seen) {
		List<String> ids = new ArrayList<String>();
		for(Member member : seen)
			ids.add(member.id);
		return edition(nowSeconds(), Presence.HERE, null, Collections.<Message>emptyList(), ids);
	}

	private byte[] withTopic(String text, long time) {
		return edition(nowSeconds(), Presence.HERE, new Topic(text, time),
			Collections.<Message>emptyList(), Collections.<String>emptyList());
	}

	private Message message(long number, long time, String text) {
		return new Message(number, time, text, false);
	}

	private Fetch onlyFetch(Member member) {
		List<Fetch> pending = fetcher.pending(member, ROOM);
		assertEquals("Pending fetches of " + member.name, 1, pending.size());
		return pending.get(0);
	}

	private Lookup onlyLookup(Member member) {
		List<Lookup> pending = lookups.pending(member, ROOM);
		assertEquals("Pending lookups of " + member.name, 1, pending.size());
		return pending.get(0);
	}

	private void fetched(Member member, byte[] data) {
		Fetch fetch = onlyFetch(member);
		fetch.answered = true;
		fetch.callback.onFetched(fetch.edition, data);
		executor.runReady();
	}

	private void notFound(Member member) {
		Fetch fetch = onlyFetch(member);
		fetch.answered = true;
		fetch.callback.onNotFound(fetch.edition);
		executor.runReady();
	}

	private void failed(Member member, TransportFailure.Kind kind) {
		Fetch fetch = onlyFetch(member);
		fetch.answered = true;
		fetch.callback.onFailed(fetch.edition, new TransportFailure(kind, "test"));
		executor.runReady();
	}

	private void found(Member member, long edition) {
		Lookup lookup = onlyLookup(member);
		lookup.answered = true;
		lookup.callback.onFound(edition);
		executor.runReady();
	}

	/**
	 * Lets time pass, answering every fetch with "not found", except a fetch of the given
	 * edition of the given member, if any: it stops when that one is pending.
	 */
	private void idle(long millis, Member member, long edition) {
		long end = executor.currentTimeMillis() + millis;
		while(true) {
			boolean answered = false;
			for(Fetch fetch : fetcher.pending()) {
				if(member != null && fetch.uri.equals(member.requestURI)
						&& fetch.edition == edition)
					return;
				fetch.answered = true;
				fetch.callback.onNotFound(fetch.edition);
				answered = true;
			}
			executor.runReady();
			if(answered)
				continue;
			long next = executor.delayToNext();
			long left = end - executor.currentTimeMillis();
			if(next < 0 || next > left) {
				executor.advance(left);
				return;
			}
			executor.advance(next);
		}
	}

	private void idle(long millis) {
		idle(millis, null, -1);
	}

	/** Checks that the next fetch of a member comes between min and max from now. */
	private void assertNextFetchWithin(Member member, long min, long max) {
		executor.advance(min - 1);
		assertTrue("Fetched too soon", fetcher.pending(member, ROOM).isEmpty());
		executor.advance(max - min + 1);
		onlyFetch(member);
	}

	private void assertNextLookupWithin(Member member, long min, long max) {
		executor.advance(min - 1);
		assertTrue("Looked up too soon", lookups.pending(member, ROOM).isEmpty());
		executor.advance(max - min + 1);
		onlyLookup(member);
	}

	/** Alice, known at edition 4, becomes present with edition 5. */
	private void alicePresent(Member... accepted) {
		known(ALICE, 4);
		start(accepted.length == 0 ? new Member[] {ALICE} : accepted);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		assertEquals(5, onlyFetch(ALICE).edition);
		fetched(ALICE, here());
		assertEquals(Arrays.asList("joined #hyphanet alice"), listener.take());
	}

	/** Alice's next edition lists the given members, and the reader catches up with her. */
	private void aliceSees(Member... seen) {
		for(int i = 0; fetcher.pending(ALICE, ROOM).isEmpty(); i++) {
			assertTrue("Alice is not polled", i < 1800);
			for(Lookup lookup : lookups.pending(ALICE, ROOM)) {
				// Expired, so looked up: found where the lookup starts.
				lookup.answered = true;
				lookup.callback.onFound(lookup.edition);
			}
			executor.advance(SECOND);
		}
		fetched(ALICE, hereSeeing(seen));
		notFound(ALICE);
	}

	private <T> T onEngine(final Callable<T> call) {
		final List<T> result = new ArrayList<T>();
		executor.execute(new Runnable() {
			@Override public void run() {
				try {
					result.add(call.call());
				} catch(Exception e) {
					throw new RuntimeException(e);
				}
			}
		});
		executor.runReady();
		return result.get(0);
	}

	private ReadRoomState state(RoomName room) throws Exception {
		CompletableFuture<ReadRoomState> state = reader.getRoomState(room);
		executor.runReady();
		return state.get(0, TimeUnit.SECONDS);
	}

	private void switchView() throws IOException {
		store.switchIdentity(VIEW2.id, new Random(1));
		reader.viewIdentityChanged();
		executor.runReady();
	}

	// Polling --------------------------------------------------------------------------------

	@Test
	public void knownMemberIsFetchedWithinAMinuteFromItsNextEdition() {
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		Fetch fetch = onlyFetch(ALICE);
		assertEquals(5, fetch.edition);
		assertEquals(ALICE.requestURI, fetch.uri);
		assertTrue(lookups.requests.isEmpty());
	}

	@Test
	public void knownMemberIsPolledEveryTenMinutes() {
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		notFound(ALICE);
		assertNextFetchWithin(ALICE, 9 * MINUTE, 11 * MINUTE);
		assertEquals(5, onlyFetch(ALICE).edition);
	}

	@Test
	public void callbacksOnTheCallersThreadAreHandled() {
		fetcher.notFoundAtOnce = true;
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		assertEquals(Arrays.asList(5L), fetcher.editions(ALICE));
		executor.advance(8 * MINUTE - 1);
		assertEquals(1, fetcher.requests.size());
		executor.advance(3 * MINUTE + 1);
		assertEquals(Arrays.asList(5L, 5L), fetcher.editions(ALICE));
	}

	@Test
	public void firstRequestOfAnOtherMemberIsALookupThenFetches() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		assertTrue(fetcher.requests.isEmpty());
		Lookup lookup = onlyLookup(BOB);
		assertEquals(0, lookup.edition);
		assertEquals(RoomReader.LOOKUP_TIMEOUT, lookup.timeout);
		found(BOB, 7);
		assertEquals(7, onlyFetch(BOB).edition);
		fetched(BOB, here());
		assertEquals(Arrays.asList("joined #hyphanet bob"), listener.take());
		assertEquals(8, onlyFetch(BOB).edition);
		assertEquals(7, store.getKnownMember(ROOM.toString(), BOB.id).getLastEdition());
	}

	@Test
	public void otherMemberWithoutEditionsIsPolledEveryHourFromEditionZero() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		Lookup lookup = onlyLookup(BOB);
		lookup.answered = true;
		lookup.callback.onNoneFound();
		executor.runReady();
		assertNextFetchWithin(BOB, 54 * MINUTE, 66 * MINUTE);
		assertEquals(0, onlyFetch(BOB).edition);
		assertEquals(1, lookups.requests.size());
	}

	@Test
	public void timedOutLookupIsTriedAgainLater() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		Lookup lookup = onlyLookup(BOB);
		lookup.answered = true;
		lookup.callback.onTimedOut(-1);
		executor.runReady();
		assertNextLookupWithin(BOB, 54 * MINUTE, 66 * MINUTE);
		assertEquals(0, onlyLookup(BOB).edition);
	}

	@Test
	public void failedLookupIsRetriedAndAFatalOneBacksOffForADay() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		Lookup lookup = onlyLookup(BOB);
		lookup.answered = true;
		lookup.callback.onFailed(new TransportFailure(TransportFailure.Kind.TRANSIENT, "test"));
		executor.runReady();
		assertNextLookupWithin(BOB, 54 * MINUTE, 66 * MINUTE);
		lookup = onlyLookup(BOB);
		lookup.answered = true;
		lookup.callback.onFailed(new TransportFailure(TransportFailure.Kind.FATAL, "test"));
		executor.runReady();
		assertNextLookupWithin(BOB, RoomReader.LOOKUP_REFRESH, RoomReader.LOOKUP_REFRESH);
		assertEquals(3, lookups.requests.size());
	}

	@Test
	public void presentMemberIsPolledEveryOneToTwoMinutesAndFasterWhenActive() {
		alicePresent();
		assertEquals(6, onlyFetch(ALICE).edition);
		notFound(ALICE);
		assertNextFetchWithin(ALICE, RoomReader.PRESENT_IDLE_MIN, RoomReader.PRESENT_IDLE_MAX);
		fetched(ALICE, here(message(0, nowSeconds(), "hi")));
		assertEquals(Arrays.asList("message #hyphanet alice 0 hi"), listener.take());
		assertEquals(7, onlyFetch(ALICE).edition);
		notFound(ALICE);
		assertNextFetchWithin(ALICE, RoomReader.PRESENT_ACTIVE_MIN,
			RoomReader.PRESENT_ACTIVE_MAX);
	}

	/** Answers the pending look in the datastore. */
	private void local(byte[] dataOrNull) {
		assertEquals(1, fetcher.pendingLocal().size());
		Fetch check = fetcher.pendingLocal().get(0);
		check.answered = true;
		if(dataOrNull == null)
			check.callback.onNotFound(check.edition);
		else
			check.callback.onFetched(check.edition, dataOrNull);
		executor.runReady();
	}

	/** An edition which arrives between two polls is read within seconds, and the polls stay as
	 *  they were: nothing on the network tells when it arrived. */
	@Test
	public void editionInTheDatastoreIsReadBeforeTheNextPollWithoutMovingIt() {
		alicePresent();
		fetched(ALICE, here(message(0, nowSeconds(), "one")));
		notFound(ALICE); // The room is active: next poll in 20 to 30 s.
		listener.take();
		int requests = fetcher.requests.size();
		executor.advance(RoomReader.LOCAL_CHECK_MIN - 1);
		assertTrue(fetcher.pendingLocal().isEmpty());
		executor.advance(RoomReader.LOCAL_CHECK_MAX - RoomReader.LOCAL_CHECK_MIN + 1);
		assertEquals(7, fetcher.pendingLocal().get(0).edition);
		local(null);
		executor.advance(RoomReader.LOCAL_CHECK_MAX);
		local(here(message(1, nowSeconds(), "two")));
		assertEquals(Arrays.asList("message #hyphanet alice 1 two"), listener.take());
		// The next one may be there too: looked for at once, in the datastore only.
		assertEquals(8, fetcher.pendingLocal().get(0).edition);
		local(here(message(2, nowSeconds(), "three")));
		assertEquals(Arrays.asList("message #hyphanet alice 2 three"), listener.take());
		local(null);
		assertEquals(requests, fetcher.requests.size());
		// 10 s passed since the last poll: the next one is still due 20 to 30 s after it.
		assertNextFetchWithin(ALICE, 10 * SECOND, 20 * SECOND);
		assertEquals(9, onlyFetch(ALICE).edition);
		assertTrue("No local check during a request", fetcher.pendingLocal().isEmpty());
	}

	@Test
	public void onlyPresentMembersAreLookedForInTheDatastore() {
		known(ALICE, 4);
		known(BOB, 2);
		start(ALICE, BOB);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		fetched(ALICE, here());
		notFound(ALICE);
		notFound(BOB);
		executor.advance(RoomReader.LOCAL_CHECK_MAX);
		assertEquals(1, fetcher.local.size());
		assertEquals(ALICE.requestURI, fetcher.local.get(0).uri);
		// Alice leaves: her next editions are only polled.
		local(edition(nowSeconds(), Presence.LEAVING, null, Collections.<Message>emptyList(),
			Collections.<String>emptyList()));
		executor.advance(RoomReader.PRESENT_IDLE_MIN - RoomReader.LOCAL_CHECK_MAX - 1);
		assertEquals(1, fetcher.local.size());
	}

	/** A look in the datastore says nothing about the network, nor about a lost edition. */
	@Test
	public void failedLocalChecksDoNotCountAsNetworkFailures() {
		alicePresent();
		notFound(ALICE);
		listener.take();
		int requests = fetcher.requests.size();
		for(int i = 0; i < 10; i++) {
			executor.advance(RoomReader.LOCAL_CHECK_MAX);
			assertEquals(1, fetcher.pendingLocal().size());
			Fetch check = fetcher.pendingLocal().get(0);
			check.answered = true;
			check.callback.onFailed(check.edition,
				new TransportFailure(TransportFailure.Kind.TRANSIENT, "test"));
			executor.runReady();
		}
		assertEquals(Collections.emptyList(), listener.take());
		assertEquals(requests, fetcher.requests.size());
		// Unreadable: left to the next poll, which drops it.
		executor.advance(RoomReader.LOCAL_CHECK_MAX);
		Fetch check = fetcher.pendingLocal().get(0);
		check.answered = true;
		check.callback.onFailed(check.edition,
			new TransportFailure(TransportFailure.Kind.FATAL, "test"));
		int checks = fetcher.local.size();
		executor.advance(RoomReader.PRESENT_IDLE_MAX);
		assertEquals(checks, fetcher.local.size());
		assertEquals(6, onlyFetch(ALICE).edition);
	}

	/** A result which comes after the poll started is that of an edition requested already. */
	@Test
	public void localResultAfterThePollStartedIsIgnored() {
		alicePresent();
		notFound(ALICE);
		executor.advance(RoomReader.LOCAL_CHECK_MAX);
		Fetch check = fetcher.pendingLocal().get(0);
		executor.advance(RoomReader.PRESENT_IDLE_MAX);
		assertTrue(check.cancelled);
		check.callback.onFetched(check.edition, here(message(0, nowSeconds(), "hi")));
		executor.runReady();
		assertEquals(Collections.emptyList(), listener.take());
		fetched(ALICE, here(message(0, nowSeconds(), "hi")));
		assertEquals(Arrays.asList("message #hyphanet alice 0 hi"), listener.take());
	}

	@Test
	public void receivedMessageSpeedsUpThePollsOfThePresentMembers() {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		fetched(BOB, here());
		listener.take();
		notFound(BOB); // Next poll of Bob in 1 to 2 min.
		fetched(ALICE, here(message(0, nowSeconds(), "hi")));
		executor.advance(RoomReader.PRESENT_ACTIVE_MAX);
		assertEquals(4, onlyFetch(BOB).edition);
	}

	@Test
	public void messagesOfIgnoredMembersMakeTheRoomActiveToo() throws Exception {
		store.ignore(BOB.id);
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		notFound(ALICE); // Next poll of Alice in 1 to 2 min.
		fetched(BOB, here(message(0, nowSeconds(), "hidden")));
		assertEquals(Arrays.asList("joined #hyphanet bob"), listener.take());
		assertTrue(state(ROOM).isActive());
		executor.advance(RoomReader.PRESENT_ACTIVE_MAX);
		assertEquals(6, onlyFetch(ALICE).edition);
	}

	@Test
	public void sentMessageMakesTheRoomActiveWithoutMovingThePolls() {
		alicePresent();
		notFound(ALICE);
		reader.messageSent(ROOM);
		executor.runReady();
		assertNextFetchWithin(ALICE, RoomReader.PRESENT_IDLE_MIN, RoomReader.PRESENT_IDLE_MAX);
		notFound(ALICE);
		assertNextFetchWithin(ALICE, RoomReader.PRESENT_ACTIVE_MIN,
			RoomReader.PRESENT_ACTIVE_MAX);
	}

	@Test
	public void absentMemberIsLookedUpAgainAfterADay() {
		known(ALICE, 4);
		start(ALICE);
		idle(RoomReader.LOOKUP_REFRESH + RoomReader.KNOWN_INTERVAL + RoomReader.KNOWN_JITTER);
		assertEquals(5, onlyLookup(ALICE).edition);
		found(ALICE, 8);
		// The latest edition first; without messages, nothing is missing before it.
		assertEquals(8, onlyFetch(ALICE).edition);
		fetched(ALICE, here());
		assertEquals(9, onlyFetch(ALICE).edition);
	}

	// Presence -------------------------------------------------------------------------------

	@Test
	public void presenceExpiresAfter25MinutesThenTheNextEditionsAreLookedUp() {
		alicePresent();
		idle(RoomReader.MEMBER_EXPIRY - 1);
		assertTrue(listener.take().isEmpty());
		idle(1);
		assertEquals(Arrays.asList("left #hyphanet alice EXPIRED"), listener.take());
		// Edition 6 may be lost: the lookup starts after it.
		assertEquals(7, onlyLookup(ALICE).edition);
		found(ALICE, 9);
		assertEquals(9, onlyFetch(ALICE).edition);
	}

	/** NTP may set the clock back after the start of the node. */
	@Test
	public void presenceExpiresInTimeAfterTheClockMovedBack() {
		alicePresent();
		notFound(ALICE);
		executor.moveClock(-3 * 60 * MINUTE);
		idle(RoomReader.MEMBER_EXPIRY - SECOND);
		assertEquals(Collections.emptyList(), listener.take());
		idle(SECOND);
		assertEquals(Arrays.asList("left #hyphanet alice EXPIRED"), listener.take());
	}

	@Test
	public void seenEntryActsAfterTheClockMovedBack() {
		known(BOB, 7);
		alicePresent(ALICE, BOB);
		notFound(BOB); // Next poll of Bob in 9 to 11 min.
		executor.moveClock(-3 * 60 * MINUTE);
		executor.advance(RoomReader.SEEN_MIN_GAP);
		fetched(ALICE, hereSeeing(BOB));
		notFound(ALICE);
		assertEquals(8, onlyFetch(BOB).edition);
	}

	@Test
	public void presenceCountsFromTheTimeOfTheEdition() {
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		fetched(ALICE, edition(nowSeconds() - TimeUnit.MINUTES.toSeconds(20), Presence.HERE,
			null, Collections.<Message>emptyList(), Collections.<String>emptyList()));
		assertEquals(Arrays.asList("joined #hyphanet alice"), listener.take());
		idle(5 * MINUTE - 1);
		assertTrue(listener.take().isEmpty());
		idle(1);
		assertEquals(Arrays.asList("left #hyphanet alice EXPIRED"), listener.take());
	}

	@Test
	public void newEditionExtendsPresence() {
		alicePresent();
		idle(20 * MINUTE);
		executor.advance(RoomReader.PRESENT_IDLE_MAX);
		fetched(ALICE, here());
		idle(20 * MINUTE);
		assertTrue(listener.take().isEmpty());
	}

	@Test
	public void leavingEndsPresenceAfterItsMessages() {
		alicePresent();
		fetched(ALICE, edition(nowSeconds(), Presence.LEAVING, null,
			Arrays.asList(message(0, nowSeconds(), "bye")), Collections.<String>emptyList()));
		assertEquals(Arrays.asList("message #hyphanet alice 0 bye",
			"left #hyphanet alice LEAVING"), listener.take());
		idle(RoomReader.MEMBER_EXPIRY);
		assertTrue(listener.take().isEmpty());
	}

	@Test
	public void oldEditionMakesNobodyPresentButCountsForTopicAndStore() {
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		long old = nowSeconds() - TimeUnit.MINUTES.toSeconds(30);
		fetched(ALICE, edition(old, Presence.HERE, new Topic("old topic", old),
			Arrays.asList(message(3, old, "old")), Arrays.asList(BOB.id)));
		assertEquals(Arrays.asList("topic #hyphanet alice old topic"), listener.take());
		KnownMember known = store.getKnownMember(ROOM.toString(), ALICE.id);
		assertEquals(5, known.getLastEdition());
		// Catching up with old editions: the reader jumps to the latest one.
		assertEquals(6, onlyLookup(ALICE).edition);
		found(ALICE, 6);
		fetched(ALICE, here(message(3, old, "old"), message(4, nowSeconds(), "new")));
		assertEquals(Arrays.asList("joined #hyphanet alice", "message #hyphanet alice 4 new"),
			listener.take());
		notFound(ALICE);
		assertTrue(directory.identityRequests.isEmpty()); // Seen of an old edition ignored.
	}

	@Test
	public void editionOlderThan30DaysIsNotRecorded() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		found(BOB, 2);
		fetched(BOB, edition(nowSeconds() - TimeUnit.DAYS.toSeconds(40), Presence.LEAVING, null,
			Collections.<Message>emptyList(), Collections.<String>emptyList()));
		assertNull(store.getKnownMember(ROOM.toString(), BOB.id));
		assertEquals(3, onlyFetch(BOB).edition);
		notFound(BOB);
		assertNextFetchWithin(BOB, 54 * MINUTE, 66 * MINUTE); // Not known: hourly.
	}

	// Lost editions and catching up ----------------------------------------------------------

	@Test
	public void lostEditionOfAPresentMemberIsSkippedAfterASilence() {
		alicePresent();
		fetched(ALICE, here(message(0, nowSeconds(), "zero")));
		listener.take();
		long start = executor.currentTimeMillis();
		// Edition 7 is lost: Alice publishes edition 8.
		idle(RoomReader.MEMBER_EXPIRY, ALICE, 8);
		long waited = executor.currentTimeMillis() - start;
		assertTrue("Waited " + waited, waited >= RoomReader.SILENCE_PROBE
			&& waited <= RoomReader.SILENCE_PROBE + RoomReader.PRESENT_IDLE_MAX);
		fetched(ALICE, here(message(2, nowSeconds(), "two")));
		assertEquals(Arrays.asList("message #hyphanet alice 2 two"), listener.take());
		// Message 1 is missing: edition 7 is tried again, then the reader goes forward.
		assertEquals(7, onlyFetch(ALICE).edition);
		notFound(ALICE);
		assertEquals(9, onlyFetch(ALICE).edition);
	}

	@Test
	public void editionsSkippedByAJumpAreReadBackForMissingMessages() {
		alicePresent();
		fetched(ALICE, here(message(0, nowSeconds(), "zero")));
		idle(RoomReader.MEMBER_EXPIRY);
		listener.take();
		found(ALICE, 10); // From edition 7; edition 6 was awaited.
		fetched(ALICE, here(message(3, nowSeconds(), "three")));
		assertEquals(9, onlyFetch(ALICE).edition);
		fetched(ALICE, here(message(2, nowSeconds() - 60, "two")));
		assertEquals(8, onlyFetch(ALICE).edition);
		fetched(ALICE, here(message(1, nowSeconds() - 120, "one")));
		// Nothing is missing any more: forward.
		assertEquals(11, onlyFetch(ALICE).edition);
		assertEquals(Arrays.asList("joined #hyphanet alice", "message #hyphanet alice 3 three",
			"message #hyphanet alice 2 two", "message #hyphanet alice 1 one"), listener.take());
	}

	@Test
	public void restartWithAnOldKnownMemberJumpsToTheLatestEdition() {
		knownLongAgo(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		assertEquals(5, onlyLookup(ALICE).edition);
		assertTrue(fetcher.requests.isEmpty());
		found(ALICE, 300);
		fetched(ALICE, here(message(50, nowSeconds(), "latest")));
		long old = nowSeconds() - TimeUnit.HOURS.toSeconds(1);
		// Read back while current: this one is old, so the reader goes forward.
		fetched(ALICE, edition(old, Presence.HERE, null, Arrays.asList(message(49, old, "old")),
			Collections.<String>emptyList()));
		assertEquals(Arrays.asList(300L, 299L, 301L), fetcher.editions(ALICE));
		assertEquals(Arrays.asList("joined #hyphanet alice", "message #hyphanet alice 50 latest"),
			listener.take());
	}

	// Across restarts ------------------------------------------------------------------------

	/** Stops as the node would: terminates the reader, then closes the store. */
	private void stop() throws IOException {
		reader.terminate();
		executor.runReady();
		store.close();
	}

	/** Opens the store again from its directory, and starts a new reader with it. */
	private void startAgain(Member... accepted) throws IOException {
		store = new StateStore(directoryFile);
		reader = new RoomReader(executor, fetcher, lookups, directory, store, new Random(43),
			listener, flushJobs::add);
		reader.start();
		executor.runReady();
		directory.lastMemberReply().complete(identities(VIEW.id, accepted));
		executor.runReady();
	}

	@Test
	public void repeatedMessagesAreNotShownAgainAfterARestart() throws IOException {
		alicePresent();
		fetched(ALICE, here(message(0, nowSeconds(), "zero"), message(1, nowSeconds(), "one")));
		assertEquals(Arrays.asList("message #hyphanet alice 0 zero",
			"message #hyphanet alice 1 one"), listener.take());
		assertEquals(1, store.getKnownMember(ROOM.toString(), ALICE.id)
			.getHighestMessageRead());
		notFound(ALICE);
		stop();
		startAgain(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		assertEquals(7, onlyFetch(ALICE).edition);
		fetched(ALICE, here(message(0, nowSeconds(), "zero"), message(1, nowSeconds(), "one"),
			message(2, nowSeconds(), "two")));
		assertEquals(Arrays.asList("joined #hyphanet alice", "message #hyphanet alice 2 two"),
			listener.take());
		assertEquals(2, store.getKnownMember(ROOM.toString(), ALICE.id)
			.getHighestMessageRead());
	}

	@Test
	public void highestMessageReadOfAMemberUnknownToTheStoreIsRecordedLater() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		found(BOB, 2);
		long old = nowSeconds() - TimeUnit.DAYS.toSeconds(40);
		// Too old to be recorded: the store does not know Bob, so his number is not recorded.
		fetched(BOB, edition(old, Presence.HERE, null, Arrays.asList(message(3, old, "old")),
			Collections.<String>emptyList()));
		assertNull(store.getKnownMember(ROOM.toString(), BOB.id));
		// The next edition repeats the message: not shown, but its number is recorded now.
		fetched(BOB, here(message(3, old, "old")));
		assertEquals(Arrays.asList("joined #hyphanet bob"), listener.take());
		KnownMember known = store.getKnownMember(ROOM.toString(), BOB.id);
		assertEquals(3, known.getLastEdition());
		assertEquals(3, known.getHighestMessageRead());
	}

	@Test
	public void emptyLookupIsRememberedForADayAcrossARestart() throws IOException {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		Lookup lookup = onlyLookup(BOB);
		assertEquals(0, lookup.edition);
		long lookupTime = executor.currentTimeMillis();
		lookup.answered = true;
		lookup.callback.onNoneFound();
		executor.runReady();
		assertEquals(lookupTime, store.getNoEditionFoundTime(ROOM.toString(), BOB.id));
		stop();
		executor.advance(12 * TimeUnit.HOURS.toMillis(1));
		startAgain(BOB);
		// At the first poll, within OTHER_INTERVAL: edition 0, without a lookup.
		executor.advance(RoomReader.OTHER_INTERVAL);
		assertEquals(0, onlyFetch(BOB).edition);
		assertTrue(lookups.pending(BOB, ROOM).isEmpty());
		// Looked up again a day after the lookup which found nothing, not after the restart.
		idle(lookupTime + RoomReader.LOOKUP_REFRESH - executor.currentTimeMillis() - 1);
		assertTrue(lookups.pending(BOB, ROOM).isEmpty());
		idle(RoomReader.OTHER_INTERVAL + RoomReader.OTHER_JITTER + 1);
		assertEquals(0, onlyLookup(BOB).edition);
	}

	@Test
	public void emptyLookupOlderThanADayIsForgottenAfterARestart() throws IOException {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		Lookup lookup = onlyLookup(BOB);
		lookup.answered = true;
		lookup.callback.onNoneFound();
		executor.runReady();
		stop();
		executor.advance(RoomReader.LOOKUP_REFRESH);
		startAgain(BOB);
		// The store still has it, but the reader does not trust it any more.
		assertTrue(store.getNoEditionFoundTime(ROOM.toString(), BOB.id) != StateStore.NO_TIME);
		int fetches = fetcher.requests.size();
		executor.advance(RoomReader.OTHER_INTERVAL);
		assertEquals(0, onlyLookup(BOB).edition);
		assertEquals(fetches, fetcher.requests.size());
	}

	@Test
	public void lookupFromALaterEditionWhichFindsNothingIsNotRecorded() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		found(BOB, 2);
		// Too old to be recorded: the store does not know Bob.
		fetched(BOB, edition(nowSeconds() - TimeUnit.DAYS.toSeconds(40), Presence.HERE, null,
			Collections.<Message>emptyList(), Collections.<String>emptyList()));
		assertNull(store.getKnownMember(ROOM.toString(), BOB.id));
		idle(RoomReader.LOOKUP_REFRESH + RoomReader.OTHER_INTERVAL + RoomReader.OTHER_JITTER);
		Lookup lookup = onlyLookup(BOB);
		assertEquals(3, lookup.edition);
		lookup.answered = true;
		lookup.callback.onNoneFound();
		executor.runReady();
		// Bob published in the room: a restart must not start from his edition 0.
		assertEquals(StateStore.NO_TIME, store.getNoEditionFoundTime(ROOM.toString(), BOB.id));
	}

	// Discovery ------------------------------------------------------------------------------

	@Test
	public void seenEntryActsOnceCaughtUpAndProbesTheNextEdition() {
		known(BOB, 2);
		known(CAROL, 0);
		alicePresent(ALICE, BOB, CAROL);
		notFound(BOB); // Next poll of Bob in 9 to 11 min.
		executor.advance(RoomReader.SEEN_MIN_GAP);
		fetched(ALICE, hereSeeing(BOB));
		assertTrue(fetcher.pending(BOB, ROOM).isEmpty()); // Alice may have later editions.
		notFound(ALICE);
		assertEquals(3, onlyFetch(BOB).edition);
		notFound(BOB);
		assertEquals(4, onlyFetch(BOB).edition); // Edition 3 may be lost.
		notFound(BOB);
		assertTrue(fetcher.pending(BOB, ROOM).isEmpty());
		// Seen again by Carol within 20 s: not requested again.
		fetched(CAROL, hereSeeing(BOB));
		notFound(CAROL);
		assertTrue(fetcher.pending(BOB, ROOM).isEmpty());
		aliceSees(BOB);
		assertEquals(3, onlyFetch(BOB).edition);
		notFound(BOB); // No probe within 10 min of the last one.
		assertTrue(fetcher.pending(BOB, ROOM).isEmpty());
		// Never present because of Seen alone.
		assertEquals(Arrays.asList("joined #hyphanet carol"), listener.take());
	}

	@Test
	public void seenEntriesAreCappedPerEditionAndPerRoom() {
		Member[] authors = new Member[5];
		Member[] seen = new Member[11];
		List<Member> all = new ArrayList<Member>();
		for(int i = 0; i < authors.length; i++) {
			authors[i] = new Member("a" + i, 200 + i);
			known(authors[i], 0);
			all.add(authors[i]);
		}
		for(int i = 0; i < seen.length; i++) {
			seen[i] = new Member("s" + i, 300 + i);
			known(seen[i], 0);
			all.add(seen[i]);
		}
		start(all.toArray(new Member[0]));
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		for(Member member : seen)
			notFound(member);
		executor.advance(RoomReader.SEEN_MIN_GAP);
		fetched(authors[0], hereSeeing(seen[0], seen[1], seen[2]));
		notFound(authors[0]);
		for(int i = 1; i < authors.length; i++) {
			fetched(authors[i], hereSeeing(seen[2 * i + 1], seen[2 * i + 2]));
			notFound(authors[i]);
		}
		int requested = 0;
		for(Member member : seen)
			requested += fetcher.pending(member, ROOM).size();
		assertEquals(RoomReader.MAX_SEEN_PER_ROOM_MINUTE, requested);
		assertTrue(fetcher.pending(seen[2], ROOM).isEmpty()); // The third of an edition.
	}

	@Test
	public void seenEntryOfAnUnknownIdentityAsksWoT() {
		alicePresent();
		aliceSees(CAROL, VIEW);
		assertEquals(Arrays.asList(CAROL.id + " for " + VIEW.id), directory.identityRequests);
		directory.identityReplies.get(0).complete(CAROL.identity(VIEW.id, 0));
		executor.runReady();
		assertEquals(0, onlyLookup(CAROL).edition);
		assertTrue(listener.take().isEmpty());
		found(CAROL, 0);
		fetched(CAROL, here());
		assertEquals(Arrays.asList("joined #hyphanet carol"), listener.take());
	}

	@Test
	public void seenEntryRejectedByWoTIsNotAskedAgainSoon() {
		alicePresent();
		aliceSees(CAROL);
		directory.identityReplies.get(0).complete(CAROL.identity(VIEW.id, -1));
		executor.runReady();
		assertTrue(lookups.requests.isEmpty());
		aliceSees(CAROL);
		assertEquals(1, directory.identityRequests.size());
		idle(RoomReader.SEEN_REJECTED_RETRY);
		aliceSees(CAROL);
		assertEquals(2, directory.identityRequests.size());
	}

	@Test
	public void ownIdentityInSeenIsNeverReadAfterASwitch() throws Exception {
		alicePresent();
		switchView();
		directory.lastMemberReply().complete(identities(VIEW2.id, ALICE, VIEW));
		executor.runReady();
		// Another node lists the previous identity of this node.
		aliceSees(VIEW);
		assertTrue(directory.identityRequests.isEmpty());
		assertEquals(Arrays.asList(ALICE.id), onEngine(() -> reader.presentMembers(ROOM)));
		idle(2 * RoomReader.OTHER_INTERVAL);
		assertTrue(fetcher.editions(VIEW).isEmpty());
		assertTrue(lookups.pending(VIEW, ROOM).isEmpty());
	}

	@Test
	public void seenEntriesAreIgnoredUntilWoTGivesTheOwnIdentities() {
		directory.ownFails = true;
		alicePresent();
		aliceSees(CAROL);
		assertTrue(directory.identityRequests.isEmpty());
	}

	@Test
	public void identityWhichWoTSaysIsOwnIsNeverAskedAgain() {
		alicePresent();
		aliceSees(CAROL);
		directory.identityReplies.get(0).complete(new Identity(CAROL.id, "carol",
			CAROL.requestURI, Arrays.asList(WoTClient.CONTEXT), true, VIEW.id, 100));
		executor.runReady();
		assertTrue(lookups.requests.isEmpty());
		idle(RoomReader.SEEN_REJECTED_RETRY);
		aliceSees(CAROL);
		assertEquals(1, directory.identityRequests.size());
	}

	@Test
	public void seenWhileWoTRepliesAcrossARoomLeftOrASwitch() throws IOException {
		alicePresent();
		aliceSees(CAROL);
		reader.roomLeft(ROOM);
		executor.runReady();
		directory.identityReplies.get(0).complete(CAROL.identity(VIEW.id, 0));
		executor.runReady();
		assertTrue(lookups.requests.isEmpty());
		reader.roomJoined(ROOM);
		executor.runReady();
		idle(RoomReader.FIRST_KNOWN_POLL_SPREAD, ALICE, 7);
		fetched(ALICE, hereSeeing(BOB));
		notFound(ALICE);
		assertEquals(2, directory.identityRequests.size());
		switchView();
		directory.identityReplies.get(1).complete(BOB.identity(VIEW.id, 0));
		executor.runReady();
		assertTrue(lookups.pending(BOB, ROOM).isEmpty());
	}

	@Test
	public void presentMembersAreTheLatestArrivalFirst() {
		Member[] members = new Member[9];
		for(int i = 0; i < members.length; i++) {
			members[i] = new Member("m" + i, 100 + i);
			known(members[i], 0);
		}
		start(members);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		for(Member member : members)
			fetched(member, here());
		List<String> expected = new ArrayList<String>();
		for(int i = 8; i >= 0; i--)
			expected.add(members[i].id);
		assertEquals(expected, onEngine(() -> reader.presentMembers(ROOM)));
		assertTrue(onEngine(() -> reader.presentMembers(OTHER_ROOM)).isEmpty());
	}

	// Messages and topic ---------------------------------------------------------------------

	@Test
	public void messagesAreShownOnceAndOrderedByTimeThenReception() throws Exception {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		long base = Edition.roundDownToMinute(nowSeconds());
		fetched(ALICE, here(message(1, base - 120, "a1")));
		fetched(BOB, here(message(0, base - 120, "b0")));
		fetched(ALICE, here(message(1, base - 120, "a1"), message(2, base - 180, "a2"),
			message(3, base - 120, "a3")));
		// A number which goes back is dropped.
		fetched(ALICE, here(message(2, base, "again")));
		assertEquals(Arrays.asList("message #hyphanet alice 1 a1", "joined #hyphanet bob",
			"message #hyphanet bob 0 b0", "message #hyphanet alice 2 a2",
			"message #hyphanet alice 3 a3"), listener.take());
		List<String> texts = new ArrayList<String>();
		for(IncomingMessage message : state(ROOM).getMessages())
			texts.add(message.getText());
		assertEquals(Arrays.asList("a2", "a1", "b0", "a3"), texts);
	}

	@Test
	public void ignoredMemberIsPresentButNeitherItsMessagesNorItsTopicAreShown()
			throws Exception {
		store.ignore(BOB.id);
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		long base = Edition.roundDownToMinute(nowSeconds());
		fetched(BOB, edition(base, Presence.HERE, new Topic("spam", base),
			Arrays.asList(message(0, base, "spam")), Collections.<String>emptyList()));
		assertEquals(Arrays.asList("joined #hyphanet bob"), listener.take());
		fetched(ALICE, edition(base, Presence.HERE, new Topic("chat", base - 60),
			Arrays.asList(message(0, base, "hello")), Collections.<String>emptyList()));
		assertEquals(Arrays.asList("topic #hyphanet alice chat",
			"message #hyphanet alice 0 hello"), listener.take());
		ReadRoomState state = state(ROOM);
		assertEquals(1, state.getMessages().size());
		assertEquals("chat", state.getTopic().getText());
		assertEquals(Arrays.asList(BOB.id, ALICE.id), state.getPresentMembers());
		store.unignore(BOB.id);
		reader.ignoreListChanged();
		executor.runReady();
		assertEquals(Arrays.asList("topic #hyphanet bob spam"), listener.take());
	}

	@Test
	public void topicIsTheLatestThenTheFirstReceivedLast() {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		long time = Edition.roundDownToMinute(nowSeconds()) - 300;
		fetched(ALICE, withTopic("a", time));
		fetched(BOB, withTopic("b", time));
		assertEquals(Arrays.asList("topic #hyphanet alice a", "joined #hyphanet bob",
			"topic #hyphanet bob b"), listener.take());
		fetched(ALICE, withTopic("a", time)); // Repeated: keeps its first reception.
		fetched(ALICE, withTopic("older", time - 60));
		assertTrue(listener.take().isEmpty());
		fetched(ALICE, withTopic("", time + 60)); // Cleared.
		assertEquals(Arrays.asList("topic #hyphanet alice "), listener.take());
	}

	/** An edition whose TopicTime is a day ahead, which is read as the time of reception. */
	private byte[] withFutureTopic(String text, long seconds) {
		return withTopic(text, ManualExecutor.START / 1000 + 24 * 3600 + seconds);
	}

	/** Its repetitions keep the moment it was first received: another member can replace it. */
	@Test
	public void topicFromTheFutureDoesNotComeBackWhenItIsRepeated() {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		fetched(ALICE, withFutureTopic("spam", 0));
		assertEquals(Arrays.asList("topic #hyphanet alice spam"), listener.take());
		executor.advance(2 * MINUTE);
		fetched(BOB, withTopic("chat", nowSeconds()));
		assertEquals(Arrays.asList("joined #hyphanet bob", "topic #hyphanet bob chat"),
			listener.take());
		executor.advance(2 * MINUTE);
		fetched(ALICE, withFutureTopic("spam", 0));
		// Nor if each edition sets a later one: it cannot be told apart from a repetition.
		executor.advance(2 * MINUTE);
		fetched(ALICE, withFutureTopic("spam", 120));
		assertTrue(listener.take().isEmpty());
		// A topic which she really sets counts, although its time is in the future too.
		fetched(ALICE, withFutureTopic("other", 180));
		assertEquals(Arrays.asList("topic #hyphanet alice other"), listener.take());
	}

	@Test
	public void topicFromTheFutureStaysOldOnceItsTimeIsReached() {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		fetched(ALICE, withTopic("spam", ManualExecutor.START / 1000 + 20 * 60));
		executor.advance(2 * MINUTE);
		fetched(BOB, withTopic("chat", nowSeconds()));
		listener.take();
		for(int i = 0; i < 6; i++) {
			executor.advance(4 * MINUTE);
			fetched(ALICE, withTopic("spam", ManualExecutor.START / 1000 + 20 * 60));
			assertEquals(Collections.emptyList(), listener.take());
		}
	}

	/** The first edition read of a member may repeat a topic set long ago: with a time in the
	 *  future, it gives way to the topics whose time is known, for example after a restart. */
	@Test
	public void topicFromTheFutureInTheFirstEditionReadGivesWayToTheOthers() {
		known(BOB, 2);
		known(ALICE, 4);
		start(ALICE, BOB);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		fetched(BOB, withTopic("chat", nowSeconds() - 3600));
		fetched(ALICE, withFutureTopic("spam", 0));
		assertEquals(Arrays.asList("joined #hyphanet bob", "topic #hyphanet bob chat",
			"joined #hyphanet alice"), listener.take());
		fetched(ALICE, withTopic("news", nowSeconds()));
		assertEquals(Arrays.asList("topic #hyphanet alice news"), listener.take());
	}

	/** The editions skipped are read newest first: their topics are older than the one known,
	 *  whatever their time of reception. */
	@Test
	public void futureTopicOfASkippedEditionDoesNotReplaceALaterOne() {
		alicePresent();
		fetched(ALICE, here(message(0, nowSeconds(), "zero")));
		idle(RoomReader.MEMBER_EXPIRY);
		found(ALICE, 9);
		fetched(ALICE, edition(nowSeconds(), Presence.HERE,
			new Topic("second", nowSeconds() + 7200), Arrays.asList(message(2, nowSeconds(), "two")),
			Collections.<String>emptyList()));
		listener.take();
		executor.advance(2 * MINUTE);
		assertEquals(8, onlyFetch(ALICE).edition);
		fetched(ALICE, edition(nowSeconds() - 180, Presence.HERE,
			new Topic("first", nowSeconds() + 7000), Collections.<Message>emptyList(),
			Collections.<String>emptyList()));
		assertEquals(Collections.emptyList(), listener.take());
	}

	/** The member leaves WoT's list and comes back: its topic is not a new one. */
	@Test
	public void futureTopicOfAMemberAcceptedAgainKeepsItsTime() {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		fetched(ALICE, withFutureTopic("spam", 0));
		executor.advance(2 * MINUTE);
		fetched(BOB, withTopic("chat", nowSeconds()));
		idle(RoomReader.MEMBER_LIST_REFRESH);
		directory.lastMemberReply().complete(identities(VIEW.id, BOB));
		executor.runReady();
		idle(RoomReader.MEMBER_LIST_REFRESH);
		directory.lastMemberReply().complete(identities(VIEW.id, ALICE, BOB));
		executor.runReady();
		listener.take();
		for(int i = 0; i < 3600 && fetcher.pending(ALICE, ROOM).isEmpty()
				&& lookups.pending(ALICE, ROOM).isEmpty(); i++)
			executor.advance(SECOND);
		fetched(ALICE, withFutureTopic("spam", 0));
		assertFalse(listener.take().contains("topic #hyphanet alice spam"));
	}

	@Test
	public void topicOfAMemberNoLongerAcceptedIsDropped() {
		alicePresent();
		fetched(ALICE, withTopic("t", nowSeconds()));
		listener.take();
		idle(RoomReader.MEMBER_LIST_REFRESH);
		directory.lastMemberReply().complete(Collections.<Identity>emptyList());
		executor.runReady();
		assertEquals(Arrays.asList("left #hyphanet alice NOT_ACCEPTED", "topic #hyphanet none"),
			listener.take());
	}

	@Test
	public void roomStateHoldsWhatWasRead() throws Exception {
		alicePresent();
		long base = Edition.roundDownToMinute(nowSeconds());
		fetched(ALICE, edition(base, Presence.HERE, new Topic("t", base),
			Arrays.asList(message(0, base, "hi")), Collections.<String>emptyList()));
		ReadRoomState state = state(ROOM);
		assertEquals(ROOM, state.getRoom());
		assertEquals(Arrays.asList(ALICE.id), state.getPresentMembers());
		assertEquals("hi", state.getMessages().get(0).getText());
		assertEquals(ALICE.id, state.getMessages().get(0).getAuthor());
		assertEquals("t", state.getTopic().getText());
		assertTrue(state.isActive());
		assertNull(state(OTHER_ROOM));
		idle(RoomReader.ACTIVE_ROOM_WINDOW);
		assertFalse(state(ROOM).isActive());
	}

	// Failures -------------------------------------------------------------------------------

	@Test
	public void invalidEditionIsDroppedAndTheNextOneRequested() {
		alicePresent();
		fetched(ALICE, "Version=1\nEnd\n".getBytes(StandardCharsets.UTF_8));
		assertTrue(listener.take().isEmpty());
		assertEquals(5, store.getKnownMember(ROOM.toString(), ALICE.id).getLastEdition());
		assertEquals(7, onlyFetch(ALICE).edition);
		// A fatal failure drops the edition too, but waits for the next poll.
		failed(ALICE, TransportFailure.Kind.FATAL);
		assertNextFetchWithin(ALICE, RoomReader.PRESENT_IDLE_MIN, RoomReader.PRESENT_IDLE_MAX);
		assertEquals(8, onlyFetch(ALICE).edition);
	}

	@Test
	public void collisionOfAFetchIsRetriedAsTransient() {
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		failed(ALICE, TransportFailure.Kind.COLLISION);
		assertNextFetchWithin(ALICE, 9 * MINUTE, 11 * MINUTE);
		assertEquals(5, onlyFetch(ALICE).edition);
	}

	@Test
	public void transientFailuresAreRetriedAndReportedWhenTheyLast() {
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		for(int i = 1; i < RoomReader.NETWORK_FAILURE_THRESHOLD; i++) {
			failed(ALICE, TransportFailure.Kind.TRANSIENT);
			assertNextFetchWithin(ALICE, 9 * MINUTE, 11 * MINUTE);
			assertEquals(5, onlyFetch(ALICE).edition);
		}
		assertTrue(listener.take().isEmpty());
		failed(ALICE, TransportFailure.Kind.TRANSIENT);
		assertEquals(Arrays.asList("problem NETWORK_UNREACHABLE"), listener.take());
		executor.advance(11 * MINUTE);
		notFound(ALICE);
		assertEquals(Arrays.asList("solved NETWORK_UNREACHABLE"), listener.take());
	}

	@Test
	public void busyWoTIsAProblemOnlyAfterSomeTries() {
		reader.start();
		executor.runReady();
		for(int i = 1; i <= RoomReader.WOT_GRACE_TRIES; i++) {
			assertEquals(i, directory.memberReplies.size());
			assertTrue(listener.take().isEmpty());
			directory.lastMemberReply().completeExceptionally(
				new WoTException(WoTException.Kind.BUSY, "busy"));
			executor.runReady();
			executor.advance(RoomReader.MEMBER_LIST_RETRY);
		}
		assertEquals(Arrays.asList("problem WOT_UNAVAILABLE"), listener.take());
		directory.lastMemberReply().complete(identities(VIEW.id, ALICE));
		executor.runReady();
		assertEquals(Arrays.asList("solved WOT_UNAVAILABLE"), listener.take());
		executor.advance(RoomReader.MEMBER_LIST_REFRESH);
		assertEquals(RoomReader.WOT_GRACE_TRIES + 2, directory.memberReplies.size());
	}

	@Test
	public void wotNotLoadedIsAProblemAtOnce() {
		reader.start();
		executor.runReady();
		directory.lastMemberReply().completeExceptionally(
			new WoTException(WoTException.Kind.NOT_LOADED, "not loaded"));
		executor.runReady();
		assertEquals(Arrays.asList("problem WOT_UNAVAILABLE"), listener.take());
	}

	@Test
	public void unknownViewIdentityIsItsOwnProblemWithASlowerRetry() {
		reader.start();
		executor.runReady();
		directory.lastMemberReply().completeExceptionally(
			new WoTException(WoTException.Kind.UNKNOWN_OWN_IDENTITY, "unknown"));
		executor.runReady();
		assertEquals(Arrays.asList("problem VIEW_IDENTITY_UNKNOWN"), listener.take());
		executor.advance(RoomReader.VIEW_UNKNOWN_RETRY - 1);
		assertEquals(1, directory.memberReplies.size());
		executor.advance(1);
		directory.lastMemberReply().complete(identities(VIEW.id, ALICE));
		executor.runReady();
		assertEquals(Arrays.asList("solved VIEW_IDENTITY_UNKNOWN"), listener.take());
	}

	@Test
	public void memberNoLongerAcceptedIsNoLongerRead() {
		alicePresent();
		idle(RoomReader.MEMBER_LIST_REFRESH);
		assertEquals(2, directory.memberReplies.size());
		executor.advance(10 * SECOND); // A poll of Alice may be pending.
		directory.lastMemberReply().complete(Collections.<Identity>emptyList());
		executor.runReady();
		assertEquals(Arrays.asList("left #hyphanet alice NOT_ACCEPTED"), listener.take());
		int requests = fetcher.requests.size();
		idle(2 * RoomReader.OTHER_INTERVAL);
		assertEquals(requests, fetcher.requests.size());
		assertTrue(lookups.requests.isEmpty());
	}

	@Test
	public void memberBrieflyOmittedFromTheListKeepsWhatWasRead() {
		alicePresent();
		fetched(ALICE, here(message(0, nowSeconds(), "hello")));
		listener.take();
		idle(RoomReader.MEMBER_LIST_REFRESH);
		directory.lastMemberReply().complete(Collections.<Identity>emptyList());
		executor.runReady();
		assertEquals(Arrays.asList("left #hyphanet alice NOT_ACCEPTED"), listener.take());
		idle(RoomReader.MEMBER_LIST_REFRESH);
		directory.lastMemberReply().complete(identities(VIEW.id, ALICE));
		executor.runReady();
		idle(RoomReader.KNOWN_INTERVAL, ALICE, 7);
		fetched(ALICE, here(message(0, nowSeconds(), "hello")));
		assertEquals(Arrays.asList("joined #hyphanet alice"), listener.take());
	}

	// Lifecycle ------------------------------------------------------------------------------

	@Test
	public void switchOfViewIdentityKeepsReadingTheMembersStillAccepted() throws IOException {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		Fetch pending = onlyFetch(ALICE);
		int fetches = fetcher.requests.size();
		switchView();
		assertEquals(Arrays.asList(VIEW.id, VIEW2.id), directory.memberViews);
		directory.lastMemberReply().complete(identities(VIEW2.id, ALICE, BOB));
		executor.runReady();
		// No burst at the switch, and nothing forgotten.
		assertFalse(pending.cancelled);
		assertEquals(fetches, fetcher.requests.size());
		assertTrue(listener.take().isEmpty());
		idle(RoomReader.MEMBER_LIST_REFRESH);
		directory.lastMemberReply().complete(identities(VIEW2.id, BOB));
		executor.runReady();
		assertEquals(Arrays.asList("left #hyphanet alice NOT_ACCEPTED"), listener.take());
	}

	@Test
	public void replyOfWoTForThePreviousViewIdentityIsDropped() throws IOException {
		reader.start();
		executor.runReady();
		switchView();
		directory.memberReplies.get(0).complete(identities(VIEW.id, ALICE));
		executor.runReady();
		executor.advance(RoomReader.OTHER_INTERVAL);
		assertTrue(lookups.requests.isEmpty());
		assertTrue(fetcher.requests.isEmpty());
	}

	@Test
	public void leavingAndJoiningRooms() throws Exception {
		alicePresent();
		Fetch pending = onlyFetch(ALICE);
		reader.roomLeft(ROOM);
		executor.runReady();
		assertTrue(pending.cancelled);
		assertNull(state(ROOM));
		reader.roomJoined(OTHER_ROOM);
		executor.runReady();
		executor.advance(RoomReader.OTHER_INTERVAL);
		assertEquals(1, lookups.requests.size());
		assertEquals(OTHER_ROOM.toString(), lookups.requests.get(0).room);
		assertNotNull(state(OTHER_ROOM));
		assertTrue(listener.take().isEmpty());
	}

	@Test
	public void terminateCancelsEveryRequestAndTimer() {
		alicePresent(ALICE, BOB);
		Fetch pending = onlyFetch(ALICE);
		reader.terminate();
		executor.runReady();
		assertTrue(pending.cancelled);
		assertEquals(0, executor.pendingCount());
		pending.callback.onFetched(pending.edition, here(message(0, nowSeconds(), "late")));
		executor.runReady();
		assertTrue(listener.take().isEmpty());
		reader.start();
		reader.roomJoined(OTHER_ROOM);
		executor.advance(DAY);
		assertEquals(1, directory.memberReplies.size());
	}

	@Test
	public void terminateAndLeavingARoomCancelALocalCheck() {
		alicePresent();
		notFound(ALICE);
		executor.advance(RoomReader.LOCAL_CHECK_MAX);
		Fetch check = fetcher.pendingLocal().get(0);
		reader.roomLeft(ROOM);
		executor.runReady();
		assertTrue(check.cancelled);
		check.callback.onNotFound(check.edition);
		executor.advance(RoomReader.PRESENT_IDLE_MAX);
		assertEquals(1, fetcher.local.size());
		reader.terminate();
		executor.runReady();
		assertEquals(0, executor.pendingCount());
	}

	@Test
	public void terminateFromTheListenerStopsTheRestOfTheJob() {
		listener.onJoined = reader::terminate;
		known(ALICE, 4);
		start(ALICE);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		fetched(ALICE, here(message(0, nowSeconds(), "after")));
		assertEquals(Arrays.asList("joined #hyphanet alice"), listener.take());
		assertTrue(fetcher.pending().isEmpty());
		assertEquals(0, executor.pendingCount());
	}

	@Test
	public void editionsAreRecordedFlushedOffTheEngineAndPruned() throws IOException {
		store.recordMemberEdition(ROOM.toString(), CAROL.id, 9,
			ManualExecutor.START - 31 * DAY);
		alicePresent();
		assertNull(store.getKnownMember(ROOM.toString(), CAROL.id));
		KnownMember alice = store.getKnownMember(ROOM.toString(), ALICE.id);
		assertEquals(5, alice.getLastEdition());
		executor.advance(StateStore.MEMBERS_FLUSH_INTERVAL);
		assertEquals(1, flushJobs.size());
		assertNull(new StateStore(directoryFile).getKnownMember(ROOM.toString(), ALICE.id));
		// A write which did not run yet is not queued twice.
		executor.advance(StateStore.MEMBERS_FLUSH_INTERVAL);
		assertEquals(1, flushJobs.size());
		flushJobs.get(0).run();
		assertEquals(alice, new StateStore(directoryFile).getKnownMember(ROOM.toString(),
			ALICE.id));
		executor.advance(StateStore.MEMBERS_FLUSH_INTERVAL);
		assertEquals(2, flushJobs.size());
	}
}
