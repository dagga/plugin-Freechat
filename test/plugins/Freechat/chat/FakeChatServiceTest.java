/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;

import org.junit.Test;

import plugins.Freechat.protocol.RoomName;

/** The fake which the tests of the interfaces rely on must keep the service's contract. */
public final class FakeChatServiceTest {

	private static final String OWN = "OWN1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String NEW = "NEW1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String BOB = "BOB1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private final RoomName lobby = RoomName.parse("lobby");
	private final FakeChatService service = new FakeChatService();
	private final List<String> events = new ArrayList<String>();
	private long lastSeq = 0;

	private final ChatListener recorder = new ChatListener() {
		private void add(long seq, String event) {
			if(lastSeq != 0) // Added after earlier events: any first seq.
				assertEquals(lastSeq + 1, seq);
			lastSeq = seq;
			events.add(event);
		}
		@Override public void memberJoined(long s, RoomName room, ChatMember member) {
			add(s, "joined " + member);
		}
		@Override public void memberLeft(long s, RoomName room, ChatMember m, Departure d) {
			add(s, "left " + m + " " + d);
		}
		@Override public void memberRenamed(long s, ChatMember previous, ChatMember member) {
			add(s, "renamed " + previous + " " + member);
		}
		@Override public void messageAdded(long s, ChatMessage message) {
			add(s, "added " + message.getText() + " " + message.getState());
		}
		@Override public void messageUpdated(long s, ChatMessage message) {
			add(s, "updated " + message.getText() + " " + message.getState()
				+ (message.getFailure() != null ? " " + message.getFailure() : ""));
		}
		@Override public void topicChanged(long s, RoomName room, ChatTopic topic) {
			add(s, "topic " + (topic != null ? topic.getText() : null));
		}
		@Override public void roomJoined(long s, RoomName room) {
			add(s, "roomJoined " + room);
		}
		@Override public void roomLeft(long s, RoomName room) {
			add(s, "roomLeft " + room);
		}
		@Override public void ownPresenceChanged(long s, RoomName room,
				RoomView.OwnPresence p) {
			add(s, "presence " + p);
		}
		@Override public void statusChanged(long s, ChatStatus status) {
			add(s, "status " + status.getViewIdentity() + "/" + status.getPublishingIdentity()
				+ (status.isSwitching() ? " from " + status.getPreviousIdentity() : ""));
		}
		@Override public void ignoreListChanged(long s, Set<ChatMember> ignored) {
			add(s, "ignored " + ignored);
		}
		@Override public void serviceStopping(long s) {
			add(s, "stopping");
		}
	};

	private static ChatException.Kind kind(java.util.concurrent.Future<?> future)
			throws InterruptedException {
		try {
			future.get();
			fail("Did not fail");
			return null;
		} catch(ExecutionException e) {
			return ((ChatException) e.getCause()).getKind();
		}
	}

	@Test public void playsARoom() throws Exception {
		service.addOwnIdentity(OWN, "me", false);
		service.addListener(recorder);
		assertEquals(ChatException.Kind.NO_FREECHAT_CONTEXT,
			kind(service.setActiveIdentity(OWN)));
		service.addFreechatContext(OWN).get();
		service.setActiveIdentity(OWN).get();
		service.join(lobby).get();
		service.simulateOwnPresence(lobby, RoomView.OwnPresence.PRESENT);
		service.simulateMemberJoined(lobby, BOB, null);
		service.simulateRename(BOB, "bob");
		service.simulateMessage(lobby, BOB, "hello", false);
		List<ChatMessage> sent = service.sendMessage(lobby, "hi bob", false).get();
		service.simulateMessageState(sent.get(0), ChatMessage.State.PUBLISHED, null);
		service.simulateTopic(lobby, BOB, "Welcome");
		RoomView before = service.getRoomView(lobby).get();
		service.ignore(BOB).get();

		RoomView view = service.getRoomView(lobby).get();
		assertEquals(before.getEventSeq() + 2, view.getEventSeq()); // ignored, topic null
		assertEquals(1, view.getMembers().size());
		assertEquals(1, view.getMessages().size()); // bob's "hello" is hidden once ignored
		assertEquals(ChatMessage.State.PUBLISHED, view.getMessages().get(0).getState());
		assertEquals(null, view.getTopic());
		assertEquals("[status me|OWN1/me|OWN1, roomJoined lobby, presence WAITING, "
			+ "presence PRESENT, joined ?|BOB1, renamed ?|BOB1 bob|BOB1, added hello RECEIVED, "
			+ "added hi bob QUEUED, updated hi bob PUBLISHED, topic Welcome, "
			+ "ignored [bob|BOB1], topic null]", events.toString());
	}

	@Test public void refusesCTCPAndSplitsEmptyLinesRight() throws Exception {
		service.addOwnIdentity(OWN, "me", true);
		service.simulatePublishingIdentity(OWN);
		service.join(lobby).get();
		try {
			service.sendMessage(lobby, "\u0001PING 1\u0001", false).get();
			fail();
		} catch(ExecutionException e) {
			assertTrue(e.getCause() instanceof IllegalArgumentException);
		}
		assertEquals(0, service.sendMessage(lobby, "", false).get().size());
		assertEquals(1, service.sendMessage(lobby, "", true).get().size());
	}

	@Test public void switchesThenCancelsAndFailsQueuedMessagesAtPart() throws Exception {
		service.addOwnIdentity(OWN, "me", true);
		service.addOwnIdentity(NEW, "new", true);
		service.simulatePublishingIdentity(OWN);
		service.join(lobby).get();
		service.sendMessage(lobby, "queued", false).get();
		service.addListener(recorder);
		service.setActiveIdentity(NEW).get();
		assertEquals(ChatException.Kind.SWITCH_PENDING,
			kind(service.sendMessage(lobby, "x", false)));
		service.setActiveIdentity(OWN).get(); // Cancels.
		service.setActiveIdentity(NEW).get();
		service.simulateSwitchComplete();
		service.part(lobby).get();
		service.simulateStop();
		assertEquals("[status new|NEW1/null from me|OWN1, status me|OWN1/me|OWN1, "
			+ "status new|NEW1/null from me|OWN1, status new|NEW1/new|NEW1, roomLeft lobby, "
			+ "updated queued FAILED ROOM_LEFT, presence ABSENT, stopping]", events.toString());
	}
}
