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
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import plugins.Freechat.protocol.RoomName;

public final class ChatValuesTest {

	private static final String ID = "LXR1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private final RoomName lobby = RoomName.parse("lobby");
	private final ChatMember alice = new ChatMember(ID, "alice", "alice|LXR1");

	@Test public void membersAreEqualByID() {
		ChatMember renamed = new ChatMember(ID, "alicia", "alicia|LXR1");
		assertEquals(alice, renamed);
		assertEquals(alice.hashCode(), renamed.hashCode());
	}

	@Test(expected = IllegalArgumentException.class) public void refusesAShortID() {
		new ChatMember("abc", "alice", "alice|abc");
	}

	@Test public void aMessageKeepsItsIDWhenItsStateChanges() {
		ChatMessage queued = new ChatMessage(7, lobby, alice, 1000, "hi", false,
			ChatMessage.State.QUEUED, null);
		assertTrue(queued.isOwn());
		ChatMessage failed = queued.withState(2000, ChatMessage.State.FAILED,
			ChatMessage.Failure.INSERT_FAILED);
		assertEquals(7, failed.getID());
		assertEquals(2000, failed.getTime());
		assertEquals(ChatMessage.Failure.INSERT_FAILED, failed.getFailure());
		assertFalse(new ChatMessage(8, lobby, alice, 1, "", true, ChatMessage.State.RECEIVED,
			null).isOwn());
	}

	@Test(expected = IllegalArgumentException.class) public void aFailureNeedsAFailedState() {
		new ChatMessage(1, lobby, alice, 1, "x", false, ChatMessage.State.PUBLISHED,
			ChatMessage.Failure.ROOM_LEFT);
	}

	@Test public void messagesAreShownByTimeThenID() {
		ChatMessage late = new ChatMessage(1, lobby, alice, 2000, "b", false,
			ChatMessage.State.RECEIVED, null);
		ChatMessage early = new ChatMessage(2, lobby, alice, 1000, "a", false,
			ChatMessage.State.RECEIVED, null);
		ChatMessage sameTime = new ChatMessage(0, lobby, alice, 2000, "c", false,
			ChatMessage.State.RECEIVED, null);
		List<ChatMessage> list = new ArrayList<ChatMessage>(Arrays.asList(late, early, sameTime));
		Collections.sort(list, ChatMessage.DISPLAY_ORDER);
		assertEquals(Arrays.asList(early, sameTime, late), list);
	}

	@Test public void aRoomViewCopiesItsLists() {
		List<ChatMember> members = new ArrayList<ChatMember>(Arrays.asList(alice));
		RoomView view = new RoomView(1, 5, lobby, RoomView.OwnPresence.PRESENT, members,
			Collections.<ChatMessage>emptyList(), null);
		members.clear();
		assertEquals(1, view.getMembers().size());
		assertNull(view.getTopic());
		assertEquals(5, view.getEventSeq());
		try {
			view.getMembers().clear();
			throw new AssertionError("Modifiable");
		} catch(UnsupportedOperationException expected) {
		}
	}

	@Test(expected = NullPointerException.class) public void aRoomViewRefusesNullElements() {
		new RoomView(1, 0, lobby, RoomView.OwnPresence.PRESENT,
			Arrays.asList((ChatMember) null), Collections.<ChatMessage>emptyList(), null);
	}

	private static final Set<ChatStatus.Problem> NO_PROBLEM =
		EnumSet.noneOf(ChatStatus.Problem.class);
	private static final List<RoomName> NO_ROOM = Collections.<RoomName>emptyList();
	private static final Set<ChatMember> NOBODY = Collections.<ChatMember>emptySet();
	private final ChatMember bob = new ChatMember("BOB1" + ID.substring(4), "bob", "bob|BOB1");

	@Test public void aStatusDescribesASwitch() {
		ChatStatus status = new ChatStatus(1, 9, bob, null, alice, 5000,
			EnumSet.of(ChatStatus.Problem.WOT_UNAVAILABLE), NO_ROOM, NOBODY);
		assertTrue(status.isSwitching());
		assertEquals(alice, status.getPreviousIdentity());
		assertNull(status.getPublishingIdentity());
		assertEquals(9, status.getEventSeq());
		assertFalse(new ChatStatus(1, 0, bob, bob, null, -1, NO_PROBLEM, NO_ROOM, NOBODY)
			.isSwitching());
		assertFalse(new ChatStatus(1, 0, null, null, null, -1, NO_PROBLEM, NO_ROOM, NOBODY)
			.isSwitching());
	}

	@Test public void aStatusHoldsTheRoomsSortedAndTheIgnoredMembers() {
		List<RoomName> rooms = new ArrayList<RoomName>(Arrays.asList(RoomName.parse("zoo"),
			lobby));
		Set<ChatMember> ignored = new HashSet<ChatMember>(Arrays.asList(bob));
		ChatStatus status = new ChatStatus(1, 3, alice, alice, null, -1, NO_PROBLEM, rooms,
			ignored);
		rooms.clear();
		ignored.clear();
		assertEquals(Arrays.asList(lobby, RoomName.parse("zoo")), status.getJoinedRooms());
		assertEquals(Collections.singleton(bob), status.getIgnored());
		try {
			status.getJoinedRooms().clear();
			throw new AssertionError("Modifiable");
		} catch(UnsupportedOperationException expected) {
		}
	}

	@Test(expected = IllegalArgumentException.class) public void nobodyPublishesDuringASwitch() {
		new ChatStatus(1, 0, alice, alice, alice, 5000, NO_PROBLEM, NO_ROOM, NOBODY);
	}

	@Test(expected = IllegalArgumentException.class) public void aSwitchHasAViewIdentity() {
		new ChatStatus(1, 0, null, null, alice, 5000, NO_PROBLEM, NO_ROOM, NOBODY);
	}

	@Test(expected = IllegalArgumentException.class)
	public void outsideASwitchTheViewIdentityPublishes() {
		new ChatStatus(1, 0, alice, bob, null, -1, NO_PROBLEM, NO_ROOM, NOBODY);
	}

	@Test(expected = IllegalArgumentException.class)
	public void outsideASwitchAnIdentityIsViewedIfItPublishes() {
		new ChatStatus(1, 0, null, bob, null, -1, NO_PROBLEM, NO_ROOM, NOBODY);
	}

	@Test public void aChatExceptionHasAKind() {
		ChatException e = new ChatException(ChatException.Kind.NOT_JOINED, "lobby");
		assertEquals(ChatException.Kind.NOT_JOINED, e.getKind());
	}
}
