/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.junit.Test;

import plugins.Freechat.chat.EngineFakes.Insert;
import plugins.Freechat.engine.Publisher;
import plugins.Freechat.protocol.Topic;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.WoTException;

/** What happens in a room: members, messages, topic, ignore list, views and names. */
public final class ChatEngineRoomTest extends ChatEngineTestBase {

	static final EngineFakes.Member EVE = new EngineFakes.Member("eve", 5);
	static final EngineFakes.Member FRANK = new EngineFakes.Member("frank", 6);

	/** ALICE in the room, present, CAROL and DAVE accepted members. */
	private void startInRoom() {
		startWithAlice();
		acceptMembers(ALICE.id, CAROL, DAVE);
		joinPresent(ALICE);
		recorder.take();
	}

	@Test public void sendsAndPublishesMessages() {
		startInRoom();
		List<ChatMessage> sent = get(engine.sendMessage(ROOM, "hello", false));
		assertEquals(1, sent.size());
		ChatMessage queued = sent.get(0);
		assertEquals(ChatMessage.State.QUEUED, queued.getState());
		assertEquals("alice", queued.getAuthor().getNickname());
		assertEquals(Arrays.asList("added hyphanet alice hello QUEUED"), recorder.take());

		advance(Publisher.MIN_INSERT_DELAY);
		Insert insert = onlyInsert();
		assertEquals("hello", insert.decode().getMessages().get(0).getText());
		succeed(insert);
		assertEquals(Arrays.asList("updated hello PUBLISHED"), recorder.take());
		RoomView view = get(engine.getRoomView(ROOM));
		ChatMessage published = view.getMessages().get(0);
		assertEquals(queued.getID(), published.getID());
		assertEquals(executor.currentTimeMillis() / MINUTE * MINUTE, published.getTime());
	}

	@Test public void splitsLongTextsAndRefusesCtcp() {
		startInRoom();
		StringBuilder text = new StringBuilder();
		for(int i = 0; i < 500; i++)
			text.append('x');
		assertEquals(2, get(engine.sendMessage(ROOM, text.toString(), false)).size());
		assertEquals(Collections.emptyList(), get(engine.sendMessage(ROOM, "\u0007", false)));
		List<ChatMessage> action = get(engine.sendMessage(ROOM, "", true));
		assertEquals(1, action.size());
		assertTrue(action.get(0).isAction());
		CompletableFuture<List<ChatMessage>> ctcp =
			engine.sendMessage(ROOM, "\u0001VERSION\u0001", false);
		try {
			ctcp.join();
			throw new AssertionError("CTCP was sent");
		} catch(CompletionException e) {
			assertTrue(e.getCause() instanceof IllegalArgumentException);
		}
		assertEquals(ChatException.Kind.NOT_JOINED,
			failure(engine.sendMessage(plugins.Freechat.protocol.RoomName.parse("other"),
				"hello", false)));
	}

	@Test public void receivesMembersAndMessages() {
		startInRoom();
		receive(CAROL, here(null, message(7, "hi all")));
		assertEquals(Arrays.asList("joined hyphanet carol",
			"added hyphanet carol hi all RECEIVED"), recorder.take());

		// The Seen entries of the user's editions list the members present, never its own
		// identities.
		get(engine.sendMessage(ROOM, "hi carol", false));
		advance(Publisher.MAX_INSERT_DELAY);
		assertEquals(Arrays.asList(CAROL.id), onlyInsert().decode().getSeen());
		succeed(onlyInsert());
		recorder.take();

		receive(CAROL, leaving());
		assertEquals(Arrays.asList("left hyphanet carol LEFT"), recorder.take());
	}

	@Test public void partingTellsRoomLeftFirstThenTheOutcomes() {
		startInRoom();
		get(engine.sendMessage(ROOM, "bye", false));
		recorder.take();
		get(engine.part(ROOM));
		assertEquals(Arrays.asList("roomLeft hyphanet"), recorder.take());
		assertEquals(Collections.emptyList(), get(engine.getStatus()).getJoinedRooms());
		assertEquals(ChatException.Kind.NOT_JOINED, failure(engine.getRoomView(ROOM)));
		// The leaving edition holds the queued message.
		Insert insert = onlyInsert();
		assertEquals("bye", insert.decode().getMessages().get(0).getText());
		succeed(insert);
		assertEquals(Arrays.asList("updated bye PUBLISHED", "presence hyphanet ABSENT"),
			recorder.take());
	}

	@Test public void aRoomJoinedAgainWhileItIsLeftIsANewMembership() {
		startInRoom();
		get(engine.sendMessage(ROOM, "bye", false));
		recorder.take();
		get(engine.part(ROOM));
		Insert leaving = onlyInsert();
		get(engine.join(ROOM));
		assertEquals(Arrays.asList("roomLeft hyphanet", "roomJoined hyphanet"),
			recorder.take());
		assertEquals(Arrays.asList(ROOM), get(engine.getStatus()).getJoinedRooms());
		// Nothing is sent until the leaving edition is out.
		assertEquals(ChatException.Kind.NOT_JOINED,
			failure(engine.sendMessage(ROOM, "again", false)));
		assertEquals(ChatException.Kind.NOT_JOINED, failure(engine.setTopic(ROOM, "t")));
		assertTrue(get(engine.getRoomView(ROOM)).getMessages().isEmpty());

		succeed(leaving);
		assertEquals(Arrays.asList("updated bye PUBLISHED", "presence hyphanet ABSENT",
			"presence hyphanet WAITING"), recorder.take());
		get(engine.sendMessage(ROOM, "again", false));
	}

	/** As an IRC client's /cycle then NAMES: the calls are queued before the first runs. */
	@Test public void aViewRightAfterARejoinIsOfTheNewMembership() {
		startInRoom();
		receive(CAROL, here(null, message(7, "hi all")));
		assertEquals(1, get(engine.getRoomView(ROOM)).getMembers().size());
		recorder.take();
		engine.part(ROOM);
		engine.join(ROOM);
		// An edition of the previous membership, which the reader handles before it leaves.
		transport.pendingFetches(CAROL.requestURI).get(0).fetched(here(null,
			message(8, "too late")));
		RoomView view = get(engine.getRoomView(ROOM));
		assertEquals(Collections.emptyList(), view.getMembers());
		assertEquals(Collections.emptyList(), view.getMessages());
		assertEquals(Arrays.asList("roomLeft hyphanet", "roomJoined hyphanet"),
			recorder.take());
		// Once the reader joined again, it reads the room anew: the message of the previous
		// membership is not given again.
		receive(CAROL, here(null, message(9, "welcome back")));
		assertEquals(Arrays.asList("joined hyphanet carol",
			"added hyphanet carol welcome back RECEIVED"), recorder.take());
		assertEquals(Arrays.asList("carol: welcome back RECEIVED"),
			texts(get(engine.getRoomView(ROOM))));
	}

	@Test public void partingDuringTheStartupDelayFailsTheQueuedMessages() {
		random.fraction = 1; // The longest delay at startup.
		engine.start();
		settle();
		random.fraction = 0;
		get(engine.setActiveIdentity(ALICE.id));
		get(engine.join(ROOM));
		get(engine.sendMessage(ROOM, "early", false));
		recorder.take();
		get(engine.part(ROOM));
		assertEquals(Arrays.asList("roomLeft hyphanet", "updated early FAILED ROOM_LEFT",
			"presence hyphanet ABSENT"), recorder.take());
		assertTrue(transport.runningInserts().isEmpty());
	}

	@Test public void aFatalInsertFailsItsMessages() {
		startInRoom();
		get(engine.sendMessage(ROOM, "refused", false));
		advance(Publisher.MAX_INSERT_DELAY);
		onlyInsert().fail(TransportFailure.Kind.FATAL);
		settle();
		assertEquals(Arrays.asList("added hyphanet alice refused QUEUED",
			"updated refused FAILED INSERT_FAILED"), recorder.take());
		assertEquals(ChatMessage.State.FAILED,
			get(engine.getRoomView(ROOM)).getMessages().get(0).getState());
	}

	@Test public void theViewMergesOwnAndReceivedMessagesAtTheLastSeq() {
		startInRoom();
		receive(CAROL, here(null, message(1, "first")));
		get(engine.sendMessage(ROOM, "second", false));
		receive(CAROL, here(new Topic("news", nowSeconds() / 60 * 60),
			message(2, "third")));
		RoomView view = get(engine.getRoomView(ROOM));
		assertEquals(Arrays.asList("carol: first RECEIVED", "alice: second QUEUED",
			"carol: third RECEIVED"), texts(view));
		assertEquals(recorder.lastSeq, view.getEventSeq());
		assertEquals(get(engine.getStatus()).getSession(), view.getSession());
		assertEquals(RoomView.OwnPresence.PRESENT, view.getOwnPresence());
		assertEquals(1, view.getMembers().size());
		assertEquals("carol", view.getMembers().get(0).getNickname());
		assertEquals("news", view.getTopic().getText());
		List<Long> ids = new ArrayList<Long>();
		for(ChatMessage message : view.getMessages())
			ids.add(message.getID());
		assertTrue(ids.toString(), ids.get(0) < ids.get(1) && ids.get(1) < ids.get(2));

		// Events after the snapshot have higher seqs.
		recorder.take();
		receive(CAROL, here(null, message(3, "fourth")));
		assertTrue(recorder.lastSeq > view.getEventSeq());
		assertEquals(4, get(engine.getRoomView(ROOM)).getMessages().size());
	}

	@Test public void theTopicIsTheLatestOfTheUserAndTheOthers() {
		startInRoom();
		receive(CAROL, here(new Topic("theirs", nowSeconds() / 60 * 60)));
		assertEquals("topic hyphanet theirs by carol", recorder.take().get(1));
		advance(MINUTE);
		get(engine.setTopic(ROOM, "mine\u0007"));
		assertEquals(Arrays.asList("topic hyphanet mine by alice"), recorder.take());
		assertEquals("mine", get(engine.getRoomView(ROOM)).getTopic().getText());
		advance(Publisher.MAX_INSERT_DELAY);
		assertEquals("mine", onlyInsert().decode().getTopic().getText());
	}

	/** The first edition read of a member repeats a topic with a time in the future: nobody knows
	 *  when it was set, so it does not replace the user's. */
	@Test public void aTopicFromTheFutureDoesNotReplaceTheOneOfTheUser() {
		startInRoom();
		get(engine.setTopic(ROOM, "mine"));
		recorder.take();
		advance(2 * MINUTE);
		receive(CAROL, here(new Topic("theirs", nowSeconds() + 24 * 3600)));
		assertEquals("mine", get(engine.getRoomView(ROOM)).getTopic().getText());
	}

	@Test public void ignoringHidesTheMessagesAndTheTopicUntilUnignored() {
		startInRoom();
		receive(CAROL, here(new Topic("theirs", nowSeconds() / 60 * 60),
			message(1, "noise")));
		recorder.take();
		long noise = get(engine.getRoomView(ROOM)).getMessages().get(0).getID();
		get(engine.ignore(CAROL.id));
		assertEquals(Arrays.asList("ignored [carol]", "topic hyphanet none"), recorder.take());
		Set<ChatMember> ignored = get(engine.getStatus()).getIgnored();
		assertEquals("carol", ignored.iterator().next().getNickname());
		assertTrue(store.isIgnored(CAROL.id));
		RoomView view = get(engine.getRoomView(ROOM));
		assertEquals(Collections.emptyList(), view.getMessages());
		assertNull(view.getTopic());
		// Still present: the ignore list is local.
		assertEquals(1, view.getMembers().size());

		receive(CAROL, here(null, message(2, "more noise")));
		assertEquals(Collections.emptyList(), recorder.take());

		get(engine.unignore(CAROL.id));
		assertEquals(Arrays.asList("ignored []", "topic hyphanet theirs by carol"),
			recorder.take());
		// The message from before the ignore shows again, with its ID; the one received
		// meanwhile was dropped.
		RoomView again = get(engine.getRoomView(ROOM));
		assertEquals(Arrays.asList("carol: noise RECEIVED"), texts(again));
		assertEquals(noise, again.getMessages().get(0).getID());
	}

	@Test public void getMemberOfAQueuedMemberCompletesWhenAListGivesItsNickname() {
		startWithAlice();
		CompletableFuture<ChatMember> eve = engine.getMember(EVE.id);
		CompletableFuture<ChatMember> frank = engine.getMember(FRANK.id);
		CompletableFuture<ChatMember> carol = engine.getMember(CAROL.id);
		settle();
		// Two requests at most: CAROL waits in the queue.
		assertEquals(Arrays.asList(EVE.id, FRANK.id), directory.identityRequests);
		assertFalse(carol.isDone());
		acceptMembers(ALICE.id, CAROL);
		assertEquals("carol", get(carol).getNickname());
		directory.identityReplies.get(0).complete(EVE.identity(ALICE.id));
		directory.identityReplies.get(1).complete(FRANK.identity(ALICE.id));
		settle();
		assertEquals("eve", get(eve).getNickname());
		assertEquals("frank", get(frank).getNickname());
		assertEquals(Arrays.asList(EVE.id, FRANK.id), directory.identityRequests);
	}

	@Test public void aNicknameShownIsAskedAgainOnceOld() {
		startWithAlice();
		// An ignored member is shown in every status.
		get(engine.ignore(EVE.id));
		assertEquals(Arrays.asList(EVE.id), directory.identityRequests);
		directory.identityReplies.get(0).complete(EVE.identity(ALICE.id));
		settle();
		recorder.take();
		get(engine.getStatus());
		assertEquals(1, Collections.frequency(directory.identityRequests, EVE.id));

		advance(Nicknames.REFRESH);
		assertEquals("eve", name(get(engine.getStatus()).getIgnored().iterator().next()));
		assertEquals(2, Collections.frequency(directory.identityRequests, EVE.id));
		directory.identityReplies.get(directory.identityRequests.lastIndexOf(EVE.id))
			.complete(EVE.identity(ALICE.id, "eve2"));
		settle();
		assertEquals(Arrays.asList("renamed eve eve2"), recorder.take());
	}

	@Test public void membersAreRenamedWhenWoTTellsTheirNicknames() {
		startWithAlice();
		// WoT has not fetched DAVE yet: its nickname is unknown.
		directory.lastMemberReply().complete(Arrays.asList(CAROL.identity(ALICE.id),
			DAVE.identity(ALICE.id, null)));
		settle();
		joinPresent(ALICE);
		recorder.take();
		receive(DAVE, here(null));
		assertEquals(Arrays.asList("joined hyphanet ?"), recorder.take());
		// Asked alone, once.
		assertEquals(Arrays.asList(DAVE.id), directory.identityRequests);
		directory.identityReplies.get(0).complete(DAVE.identity(ALICE.id, "dave"));
		settle();
		assertEquals(Arrays.asList("renamed ? dave"), recorder.take());
		assertEquals("dave", get(engine.getMember(DAVE.id)).getNickname());

		// A later list with another nickname renames too.
		advance(plugins.Freechat.engine.RoomReader.MEMBER_LIST_REFRESH);
		directory.lastMemberReply().complete(Arrays.asList(CAROL.identity(ALICE.id),
			DAVE.identity(ALICE.id, "david")));
		settle();
		assertTrue(recorder.take().contains("renamed dave david"));
	}

	@Test public void twoMembersWithTheSameNicknameGetDistinctNames() {
		startWithAlice();
		directory.lastMemberReply().complete(Arrays.asList(CAROL.identity(ALICE.id, "same"),
			DAVE.identity(ALICE.id, "same")));
		settle();
		ChatMember carol = get(engine.getMember(CAROL.id));
		ChatMember dave = get(engine.getMember(DAVE.id));
		assertTrue(carol.getDisplayName().startsWith("same|"));
		assertTrue(!carol.getDisplayName().equals(dave.getDisplayName()));
	}

	@Test public void readerProblemsAreInTheStatus() {
		startWithAlice();
		directory.lastMemberReply().completeExceptionally(
			new WoTException(WoTException.Kind.UNKNOWN_OWN_IDENTITY, "deleted"));
		settle();
		assertEquals(Arrays.asList(
			"status view alice, publishing alice, previous -, problems [IDENTITY_UNKNOWN]"),
			recorder.take());
		advance(plugins.Freechat.engine.RoomReader.VIEW_UNKNOWN_RETRY);
		directory.lastMemberReply().complete(new ArrayList<Identity>());
		settle();
		assertEquals(Arrays.asList(
			"status view alice, publishing alice, previous -, problems []"), recorder.take());
	}

	@Test public void aListenerWhichThrowsIsLoggedAndTheOthersGoOn() {
		ChatListener thrower = new Recorder() {
			@Override public void roomJoined(long seq, plugins.Freechat.protocol.RoomName r) {
				super.roomJoined(seq, r);
				throw new RuntimeException("Test: a listener which throws");
			}

			@Override public void ownPresenceChanged(long seq,
					plugins.Freechat.protocol.RoomName r, RoomView.OwnPresence presence) {
				super.ownPresenceChanged(seq, r, presence);
				throw new AssertionError("Test: a listener which fails with an Error");
			}
		};
		engine.addListener(thrower);
		engine.removeListener(recorder);
		engine.addListener(recorder);
		startWithAlice();
		get(engine.join(ROOM));
		assertEquals(Arrays.asList("roomJoined hyphanet", "presence hyphanet WAITING"),
			recorder.take());
	}

	@Test public void callsFromAListenerAreQueued() {
		final List<CompletableFuture<RoomView>> views =
			new ArrayList<CompletableFuture<RoomView>>();
		engine.addListener(new Recorder() {
			@Override public void roomJoined(long seq, plugins.Freechat.protocol.RoomName r) {
				super.roomJoined(seq, r);
				views.add(engine.getRoomView(r));
				assertTrue(!views.get(0).isDone());
			}
		});
		startWithAlice();
		get(engine.join(ROOM));
		RoomView view = get(views.get(0));
		assertTrue(view.getEventSeq() >= 2);
	}

	@Test public void ownMessagesKeepTheirIDsInTheView() {
		startInRoom();
		List<ChatMessage> sent = get(engine.sendMessage(ROOM, "one", false));
		RoomView view = get(engine.getRoomView(ROOM));
		assertEquals(sent.get(0).getID(), view.getMessages().get(0).getID());
	}
}
