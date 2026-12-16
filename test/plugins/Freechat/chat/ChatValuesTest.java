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
import java.util.List;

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

	@Test public void aStatusDescribesASwitch() {
		ChatMember bob = new ChatMember("BOB1" + ID.substring(4), "bob", "bob|BOB1");
		ChatStatus status = new ChatStatus(1, bob, null, alice, 5000,
			EnumSet.of(ChatStatus.Problem.WOT_UNAVAILABLE));
		assertTrue(status.isSwitching());
		assertEquals(alice, status.getPreviousIdentity());
		assertNull(status.getPublishingIdentity());
		assertFalse(new ChatStatus(1, bob, bob, null, -1,
			EnumSet.noneOf(ChatStatus.Problem.class)).isSwitching());
	}

	@Test(expected = IllegalArgumentException.class) public void nobodyPublishesDuringASwitch() {
		new ChatStatus(1, alice, alice, alice, 5000, EnumSet.noneOf(ChatStatus.Problem.class));
	}

	@Test public void aChatExceptionHasAKind() {
		ChatException e = new ChatException(ChatException.Kind.NOT_JOINED, "lobby");
		assertEquals(ChatException.Kind.NOT_JOINED, e.getKind());
	}
}
