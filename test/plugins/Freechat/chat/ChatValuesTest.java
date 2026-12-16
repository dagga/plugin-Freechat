/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import plugins.Freechat.protocol.RoomName;

public final class ChatValuesTest {

	private static final String ID = "LXR1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private final RoomName lobby = RoomName.parse("lobby");

	@Test public void showsMembersInTheSpiritOfIRC() {
		assertEquals("alice|LXR1", new ChatMember(ID, "alice").getDisplayName());
		assertEquals("?|LXR1", new ChatMember(ID, null).getDisplayName());
		assertEquals("LXR1", new ChatMember(ID, "alice").getShortID());
	}

	@Test(expected = IllegalArgumentException.class) public void refusesAShortID() {
		new ChatMember("abc", "alice");
	}

	@Test public void aMessageKeepsItsIDWhenItsStateChanges() {
		ChatMessage queued = new ChatMessage(7, lobby, new ChatMember(ID, "alice"), 1000, "hi",
			false, ChatMessage.State.QUEUED, null);
		assertTrue(queued.isOwn());
		ChatMessage failed = queued.withState(2000, ChatMessage.State.FAILED, "Insert failed");
		assertEquals(7, failed.getID());
		assertEquals(2000, failed.getTime());
		assertEquals("Insert failed", failed.getFailure());
		assertEquals("hi", failed.getText());
		assertFalse(new ChatMessage(8, lobby, new ChatMember(ID, null), 1, "x", true,
			ChatMessage.State.RECEIVED, null).isOwn());
	}

	@Test(expected = UnsupportedOperationException.class) public void aRoomViewIsImmutable() {
		RoomView view = new RoomView(lobby, RoomView.OwnPresence.PRESENT,
			Arrays.asList(new ChatMember(ID, "alice")), Collections.<ChatMessage>emptyList(),
			null, -1);
		assertNull(view.getTopic());
		view.getMembers().clear();
	}

	@Test public void aChatExceptionHasAKind() {
		ChatException e = new ChatException(ChatException.Kind.NOT_JOINED, "lobby");
		assertEquals(ChatException.Kind.NOT_JOINED, e.getKind());
	}
}
