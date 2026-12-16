/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import plugins.Freechat.engine.Publisher;
import plugins.Freechat.store.StateStore;

/** The choice of the identity in use, at startup and by the user, and the switch. */
public final class ChatEngineIdentityTest extends ChatEngineTestBase {

	@Test public void theFirstChoicePublishesAtOnce() {
		engine.start();
		settle();
		ChatStatus none = get(engine.getStatus());
		assertNull(none.getViewIdentity());
		assertEquals(ChatException.Kind.NO_ACTIVE_IDENTITY,
			failure(engine.sendMessage(ROOM, "hello", false)));

		ChatStatus status = get(engine.setActiveIdentity(ALICE.id));
		assertEquals("view alice, publishing alice, previous -, problems []", describe(status));
		assertEquals(none.getSession(), status.getSession());
		assertEquals(Arrays.asList("status view alice, publishing alice, previous -, "
			+ "problems []"), recorder.take());
		assertEquals(ALICE.id, store.getViewIdentity());

		// The reader reads with the new view; the publisher publishes at once in a room.
		assertEquals(ALICE.id, directory.memberViews.get(directory.memberViews.size() - 1));
		get(engine.join(ROOM));
		answerCounterCheck(ALICE);
		assertEquals(0, onlyInsert().edition);
		assertEquals(Arrays.asList("roomJoined hyphanet", "presence hyphanet WAITING"),
			recorder.take());
		succeed(onlyInsert());
		assertEquals(Arrays.asList("presence hyphanet PRESENT"), recorder.take());
	}

	@Test public void theChoiceNeedsAnOwnIdentityWithTheContext() {
		directory.own.add(DAVE.own(false));
		engine.start();
		settle();
		assertEquals(ChatException.Kind.UNKNOWN_IDENTITY,
			failure(engine.setActiveIdentity(CAROL.id)));
		assertEquals(ChatException.Kind.NO_FREECHAT_CONTEXT,
			failure(engine.setActiveIdentity(DAVE.id)));
		assertTrue(directory.contextsAdded.isEmpty());

		List<ChatOwnIdentity> own = get(engine.getOwnIdentities());
		assertEquals(3, own.size());
		assertEquals("dave", own.get(2).getMember().getNickname());
		assertFalse(own.get(2).hasFreechatContext());

		get(engine.addFreechatContext(DAVE.id));
		assertEquals(Arrays.asList(DAVE.id), directory.contextsAdded);
		assertEquals("dave", name(get(engine.setActiveIdentity(DAVE.id)).getViewIdentity()));
	}

	@Test public void aSwitchWaitsForThePreviousIdentityToExpire() {
		startWithAlice();
		joinPresent(ALICE);
		long lastInsert = executor.currentTimeMillis();
		recorder.take();

		ChatStatus status = get(engine.setActiveIdentity(BOB.id));
		assertEquals("view bob, publishing -, previous alice, problems []", describe(status));
		assertEquals(lastInsert + StateStore.MEMBER_EXPIRY, status.getSwitchTime());
		assertEquals(Arrays.asList("presence hyphanet WAITING",
			"status view bob, publishing -, previous alice, problems []"), recorder.take());
		assertEquals(ChatException.Kind.SWITCH_PENDING,
			failure(engine.sendMessage(ROOM, "hello", false)));
		assertEquals(ChatException.Kind.SWITCH_PENDING, failure(engine.setTopic(ROOM, "t")));
		// The reader reads with the target at once.
		assertEquals(BOB.id, directory.memberViews.get(directory.memberViews.size() - 1));

		// The switch completes without an event of the publisher: the engine watches it.
		advance(StateStore.MEMBER_EXPIRY - SECOND);
		assertEquals(Arrays.asList(), recorder.take());
		advance(Publisher.SWITCH_CHECK_INTERVAL + SECOND);
		assertEquals(Arrays.asList(
			"status view bob, publishing bob, previous -, problems []"), recorder.take());
		answerCounterCheck(BOB);
		succeed(onlyInsert());
		assertEquals(BOB.insertURI, transport.inserts.get(1).uri);
		assertEquals(Arrays.asList("presence hyphanet PRESENT"), recorder.take());
	}

	@Test public void aSwitchFailsTheQueuedMessagesThenWaitsThenTellsTheStatus() {
		startWithAlice();
		joinPresent(ALICE);
		get(engine.sendMessage(ROOM, "queued", false));
		recorder.take();

		ChatStatus status = get(engine.setActiveIdentity(BOB.id));
		assertEquals(Arrays.asList("updated queued FAILED IDENTITY_SWITCHED",
			"presence hyphanet WAITING",
			"status view bob, publishing -, previous alice, problems []"), recorder.take());
		// The reply is the status of the event, which a snapshot taken later repeats.
		assertEquals(recorder.lastSeq, status.getEventSeq());
		ChatStatus snapshot = get(engine.getStatus());
		assertEquals(status, snapshot);
		assertEquals(Arrays.asList(ROOM), snapshot.getJoinedRooms());
		assertTrue(snapshot.getIgnored().isEmpty());
	}

	@Test public void choosingThePreviousIdentityCancelsTheSwitch() {
		startWithAlice();
		joinPresent(ALICE);
		get(engine.setActiveIdentity(BOB.id));
		// Choosing the view identity again changes nothing.
		ChatStatus again = get(engine.setActiveIdentity(BOB.id));
		assertEquals("view bob, publishing -, previous alice, problems []", describe(again));
		recorder.take();

		ChatStatus status = get(engine.setActiveIdentity(ALICE.id));
		assertEquals("view alice, publishing alice, previous -, problems []",
			describe(status));
		assertEquals(-1, status.getSwitchTime());
		assertEquals(Arrays.asList(
			"status view alice, publishing alice, previous -, problems []"), recorder.take());
		get(engine.sendMessage(ROOM, "back", false));
	}

	@Test public void theIdentityOfTheStoreStartsOnceWoTGivesItsKeys() throws Exception {
		store.switchIdentity(ALICE.id, random);
		store.joinRoom(ROOM.toString());
		directory.ownFails = true;
		engine.start();
		settle();
		assertEquals(Arrays.asList(ROOM), get(engine.getStatus()).getJoinedRooms());
		assertEquals(RoomView.OwnPresence.WAITING, get(engine.getRoomView(ROOM))
			.getOwnPresence());
		assertEquals(ChatException.Kind.NOT_READY, failure(engine.part(ROOM)));
		assertEquals(ChatException.Kind.NOT_READY,
			failure(engine.sendMessage(ROOM, "hello", false)));
		// WoT is often not loaded when the node starts: a problem after some tries only.
		advance(ChatEngine.VIEW_RETRY);
		assertEquals(Arrays.asList(), recorder.take());
		advance(ChatEngine.VIEW_RETRY);
		assertEquals(Arrays.asList(
			"status view ?, publishing ?, previous -, problems [WOT_UNAVAILABLE]"),
			recorder.take());

		directory.ownFails = false;
		advance(ChatEngine.VIEW_RETRY);
		assertEquals(Arrays.asList("renamed ? alice", "presence hyphanet WAITING",
			"status view alice, publishing alice, previous -, problems []"), recorder.take());
		answerCounterCheck(ALICE);
		assertEquals(ALICE.insertURI, onlyInsert().uri);
	}

	@Test public void aViewIdentityUnknownToWoTIsAProblemUntilAnotherIsChosen()
			throws Exception {
		store.switchIdentity(CAROL.id, random);
		engine.start();
		settle();
		assertEquals(Arrays.asList(
			"status view ?, publishing ?, previous -, problems [IDENTITY_UNKNOWN]"),
			recorder.take());
		ChatStatus status = get(engine.setActiveIdentity(ALICE.id));
		assertEquals("view alice, publishing alice, previous -, problems []", describe(status));
		get(engine.join(ROOM));
		answerCounterCheck(ALICE);
		assertEquals(ALICE.insertURI, onlyInsert().uri);
	}
}
