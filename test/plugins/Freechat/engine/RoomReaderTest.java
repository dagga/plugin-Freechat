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
import plugins.Freechat.wot.WoTException;

public final class RoomReaderTest {

	private static final RoomName ROOM = RoomName.parse("hyphanet");
	private static final RoomName OTHER_ROOM = RoomName.parse("freechat-dev");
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
	private RoomReader reader;

	@Before
	public void setUp() throws IOException {
		directoryFile = new File(folder.getRoot(), "freechat");
		executor = new ManualExecutor();
		fetcher = new Fetcher();
		lookups = new Lookups();
		directory = new Directory();
		store = new StateStore(directoryFile);
		store.switchIdentity(VIEW.id, new Random(1));
		store.joinRoom(ROOM.toString());
		listener = new Listener(VIEW, ALICE, BOB, CAROL, VIEW2);
		reader = new RoomReader(executor, fetcher, lookups, directory, store, new Random(42),
			listener);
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

	private void known(Member member, long lastEdition) {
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

	/** Lets time pass, answering every fetch with "not found". */
	private void idle(long millis) {
		long end = executor.currentTimeMillis() + millis;
		while(true) {
			for(Fetch fetch : fetcher.pending()) {
				fetch.answered = true;
				fetch.callback.onNotFound(fetch.edition);
			}
			executor.runReady();
			if(!fetcher.pending().isEmpty())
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

	/** Checks that the next fetch of a member comes between min and max from now. */
	private void assertNextFetchWithin(Member member, long min, long max) {
		executor.advance(min - 1);
		assertTrue("Fetched too soon", fetcher.pending(member, ROOM).isEmpty());
		executor.advance(max - min + 1);
		onlyFetch(member);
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

	private <T> T onEngine(final java.util.concurrent.Callable<T> call) {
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
	public void firstRequestOfAnOtherMemberIsALookupThenFetches() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		assertTrue(fetcher.requests.isEmpty());
		Lookup lookup = onlyLookup(BOB);
		assertEquals(0, lookup.edition);
		assertEquals(RoomReader.LOOKUP_TIMEOUT, lookup.timeout);
		lookup.answered = true;
		lookup.callback.onFound(7);
		executor.runReady();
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
		executor.advance(54 * MINUTE - 1);
		assertTrue(lookups.pending(BOB, ROOM).isEmpty());
		executor.advance(12 * MINUTE + 1);
		assertEquals(0, onlyLookup(BOB).edition);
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
	public void absentMemberIsLookedUpAgainAfterADayAndSkipsALostEdition() {
		known(ALICE, 4);
		start(ALICE);
		idle(RoomReader.LOOKUP_REFRESH + RoomReader.KNOWN_INTERVAL + RoomReader.KNOWN_JITTER);
		Lookup lookup = onlyLookup(ALICE);
		assertEquals(5, lookup.edition);
		lookup.answered = true;
		lookup.callback.onFound(8);
		executor.runReady();
		// Edition 5 is tried first: the editions skipped are read if they exist.
		assertEquals(5, onlyFetch(ALICE).edition);
		notFound(ALICE);
		assertEquals(8, onlyFetch(ALICE).edition);
		fetched(ALICE, here());
		assertEquals(9, onlyFetch(ALICE).edition);
	}

	// Presence -------------------------------------------------------------------------------

	@Test
	public void presenceExpiresAfter25MinutesWithoutEdition() {
		alicePresent();
		idle(RoomReader.MEMBER_EXPIRY - 1);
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
		assertTrue(directory.identityRequests.isEmpty()); // Seen of an old edition ignored.
		KnownMember known = store.getKnownMember(ROOM.toString(), ALICE.id);
		assertEquals(5, known.getLastEdition());
		assertEquals(Edition.roundDownToMinute(old) * 1000, known.getLastReceivedTime());
		assertEquals(6, onlyFetch(ALICE).edition);
		// Message 3 counts as shown: a later edition repeating it does not show it.
		fetched(ALICE, here(message(3, old, "old"), message(4, nowSeconds(), "new")));
		assertEquals(Arrays.asList("joined #hyphanet alice", "message #hyphanet alice 4 new"),
			listener.take());
	}

	@Test
	public void editionOlderThan30DaysIsNotRecorded() {
		start(BOB);
		executor.advance(RoomReader.OTHER_INTERVAL);
		Lookup lookup = onlyLookup(BOB);
		lookup.answered = true;
		lookup.callback.onFound(2);
		executor.runReady();
		fetched(BOB, edition(nowSeconds() - TimeUnit.DAYS.toSeconds(40), Presence.LEAVING, null,
			Collections.<Message>emptyList(), Collections.<String>emptyList()));
		assertNull(store.getKnownMember(ROOM.toString(), BOB.id));
		assertEquals(3, onlyFetch(BOB).edition);
		notFound(BOB);
		assertNextFetchWithin(BOB, 54 * MINUTE, 66 * MINUTE); // Not known: hourly.
	}

	// Discovery ------------------------------------------------------------------------------

	@Test
	public void seenEntryRequestsAFollowedMemberAtOnceButDoesNotMakeItPresent() {
		known(BOB, 2);
		alicePresent(ALICE, BOB);
		notFound(BOB); // Next poll of Bob in 9 to 11 min.
		executor.advance(RoomReader.SEEN_MIN_GAP);
		fetched(ALICE, hereSeeing(BOB));
		assertEquals(3, onlyFetch(BOB).edition);
		notFound(BOB);
		// Seen again at once: not requested again within 20 s.
		fetched(ALICE, hereSeeing(BOB));
		assertTrue(fetcher.pending(BOB, ROOM).isEmpty());
		executor.advance(RoomReader.SEEN_MIN_GAP);
		fetched(ALICE, hereSeeing(BOB));
		assertEquals(3, onlyFetch(BOB).edition);
		assertTrue(listener.take().isEmpty());
		fetched(BOB, here());
		assertEquals(Arrays.asList("joined #hyphanet bob"), listener.take());
	}

	@Test
	public void seenEntryOfAnUnknownIdentityAsksWoT() {
		alicePresent();
		fetched(ALICE, hereSeeing(CAROL, VIEW));
		assertEquals(Arrays.asList(CAROL.id + " for " + VIEW.id), directory.identityRequests);
		directory.identityReplies.get(0).complete(CAROL.identity(VIEW.id, 0));
		executor.runReady();
		assertEquals(0, onlyLookup(CAROL).edition);
		assertTrue(listener.take().isEmpty());
		// Carol is now read like the members of WoT's list, Seen or not.
		Lookup lookup = onlyLookup(CAROL);
		lookup.answered = true;
		lookup.callback.onFound(0);
		executor.runReady();
		fetched(CAROL, here());
		assertEquals(Arrays.asList("joined #hyphanet carol"), listener.take());
	}

	@Test
	public void seenEntryRejectedByWoTIsNotAskedAgainSoon() {
		alicePresent();
		fetched(ALICE, hereSeeing(CAROL));
		directory.identityReplies.get(0).complete(CAROL.identity(VIEW.id, -1));
		executor.runReady();
		assertTrue(lookups.requests.isEmpty());
		fetched(ALICE, hereSeeing(CAROL));
		assertEquals(1, directory.identityRequests.size());
		idle(RoomReader.SEEN_REJECTED_RETRY);
		executor.advance(RoomReader.KNOWN_INTERVAL + RoomReader.KNOWN_JITTER);
		fetched(ALICE, hereSeeing(CAROL));
		assertEquals(2, directory.identityRequests.size());
	}

	@Test
	public void recentArrivalsAreTheLatestEightFirst() {
		Member[] members = new Member[9];
		for(int i = 0; i < members.length; i++) {
			members[i] = new Member("m" + i, 100 + i);
			known(members[i], 0);
		}
		start(members);
		executor.advance(RoomReader.FIRST_KNOWN_POLL_SPREAD);
		for(Member member : members)
			fetched(member, here());
		List<String> arrivals = onEngine(() -> reader.recentArrivals(ROOM));
		List<String> expected = new ArrayList<String>();
		for(int i = 8; i >= 1; i--)
			expected.add(members[i].id);
		assertEquals(expected, arrivals);
		assertEquals(9, onEngine(() -> reader.presentMembers(ROOM)).size());
		assertTrue(onEngine(() -> reader.recentArrivals(OTHER_ROOM)).isEmpty());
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
	public void wotFailureIsReportedAndRetried() {
		reader.start();
		executor.runReady();
		directory.lastMemberReply().completeExceptionally(
			new WoTException(WoTException.Kind.BUSY, "busy"));
		executor.runReady();
		assertEquals(Arrays.asList("problem WOT_UNAVAILABLE"), listener.take());
		executor.advance(RoomReader.MEMBER_LIST_RETRY);
		assertEquals(2, directory.memberReplies.size());
		directory.lastMemberReply().complete(identities(VIEW.id, ALICE));
		executor.runReady();
		assertEquals(Arrays.asList("solved WOT_UNAVAILABLE"), listener.take());
		executor.advance(RoomReader.MEMBER_LIST_REFRESH);
		assertEquals(3, directory.memberReplies.size());
	}

	@Test
	public void memberNoLongerAcceptedIsNoLongerRead() {
		alicePresent();
		idle(RoomReader.MEMBER_LIST_REFRESH);
		assertEquals(2, directory.memberReplies.size());
		executor.advance(10 * 1000); // A poll of Alice may be pending.
		directory.lastMemberReply().complete(Collections.<Identity>emptyList());
		executor.runReady();
		assertEquals(Arrays.asList("left #hyphanet alice NOT_ACCEPTED"), listener.take());
		int requests = fetcher.requests.size();
		idle(2 * RoomReader.OTHER_INTERVAL);
		assertEquals(requests, fetcher.requests.size());
		assertTrue(lookups.requests.isEmpty());
	}

	// Lifecycle ------------------------------------------------------------------------------

	@Test
	public void switchOfViewIdentityRestartsReading() throws IOException {
		alicePresent();
		Fetch pending = onlyFetch(ALICE);
		int fetches = fetcher.requests.size();
		store.switchIdentity(VIEW2.id, new Random(1));
		reader.viewIdentityChanged();
		executor.runReady();
		assertTrue(pending.cancelled);
		assertEquals(Arrays.asList("left #hyphanet alice NOT_ACCEPTED"), listener.take());
		assertEquals(Arrays.asList(VIEW.id, VIEW2.id), directory.memberViews);
		directory.lastMemberReply().complete(identities(VIEW2.id, BOB));
		executor.runReady();
		idle(RoomReader.OTHER_INTERVAL);
		onlyLookup(BOB);
		assertEquals(fetches, fetcher.requests.size());
	}

	@Test
	public void replyOfWoTForThePreviousViewIdentityIsDropped() throws IOException {
		reader.start();
		executor.runReady();
		store.switchIdentity(VIEW2.id, new Random(1));
		reader.viewIdentityChanged();
		executor.runReady();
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
	public void editionsAreRecordedFlushedAndPruned() throws IOException {
		store.recordMemberEdition(ROOM.toString(), CAROL.id, 9,
			ManualExecutor.START - 31 * DAY);
		alicePresent();
		assertNull(store.getKnownMember(ROOM.toString(), CAROL.id));
		KnownMember alice = store.getKnownMember(ROOM.toString(), ALICE.id);
		assertEquals(5, alice.getLastEdition());
		executor.advance(StateStore.MEMBERS_FLUSH_INTERVAL);
		assertEquals(alice, new StateStore(directoryFile).getKnownMember(ROOM.toString(),
			ALICE.id));
	}
}
