/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;

import org.junit.Test;

import plugins.Freechat.protocol.RoomName;

/** The fake which the tests of the interfaces rely on must keep the service's contract. */
public final class FakeChatServiceTest {

	private static final String OWN = "OWN1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String BOB = "BOB1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private final RoomName lobby = RoomName.parse("lobby");
	private final FakeChatService service = new FakeChatService();
	private final List<String> events = new ArrayList<String>();

	private final ChatListener recorder = new ChatListener() {
		@Override public void memberJoined(RoomName room, ChatMember member) {
			events.add("joined " + member);
		}
		@Override public void memberLeft(RoomName room, ChatMember member, Departure d) {
			events.add("left " + member + " " + d);
		}
		@Override public void memberRenamed(ChatMember previous, ChatMember member) {
			events.add("renamed " + previous + " " + member);
		}
		@Override public void messageAdded(ChatMessage message) {
			events.add("added " + message.getText() + " " + message.getState());
		}
		@Override public void messageUpdated(ChatMessage message) {
			events.add("updated " + message.getText() + " " + message.getState());
		}
		@Override public void topicChanged(RoomName room, ChatTopic topic) {
			events.add("topic " + topic.getText());
		}
		@Override public void roomJoined(RoomName room) {
			events.add("roomJoined " + room);
		}
		@Override public void roomLeft(RoomName room) {
			events.add("roomLeft " + room);
		}
		@Override public void ownPresenceChanged(RoomName room, RoomView.OwnPresence p) {
			events.add("presence " + p);
		}
		@Override public void statusChanged(ChatStatus status) {
			events.add("status " + status.getActiveIdentity());
		}
	};

	@Test public void playsARoom() throws Exception {
		service.addOwnIdentity(OWN, "me");
		service.addListener(recorder);
		try {
			service.join(lobby).get();
		} catch(ExecutionException e) {
			assertEquals(ChatException.Kind.NO_ACTIVE_IDENTITY,
				((ChatException) e.getCause()).getKind());
		}
		service.setActiveIdentity(OWN).get();
		service.join(lobby).get();
		service.simulateMemberJoined(lobby, BOB, "bob");
		service.simulateMessage(lobby, BOB, "hello", false);
		List<ChatMessage> sent = service.sendMessage(lobby, "hi bob", false).get();
		service.simulateMessageState(sent.get(0), ChatMessage.State.PUBLISHED, null);
		service.simulateTopic(lobby, BOB, "Welcome");
		service.ignore(BOB).get();
		service.simulateMessage(lobby, BOB, "ignored", false);

		RoomView view = service.getRoomView(lobby).get();
		assertEquals(1, view.getMembers().size());
		assertEquals(1, view.getMessages().size()); // bob's "hello" is hidden once ignored
		assertEquals(ChatMessage.State.PUBLISHED, view.getMessages().get(0).getState());
		assertEquals("Welcome", view.getTopic().getText());
		assertEquals("[status me|OWN1, roomJoined lobby, presence PRESENT, joined bob|BOB1, "
			+ "added hello RECEIVED, added hi bob QUEUED, updated hi bob PUBLISHED, "
			+ "topic Welcome]", events.toString());
		assertTrue(service.calls.contains("ignore(" + BOB + ")"));
	}
}
