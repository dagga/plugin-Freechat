/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.TextRules;

/** The fake which the tests of the interfaces rely on must keep the service's contract. */
public final class FakeChatServiceTest {

	private static final String OWN = "OWN1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String NEW = "NEW1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String BOB = "BOB1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String CAROL = "CAR1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final long T = 1767225600000L; // The fake's first time, a whole minute.
	private static final long MINUTE = 60000;
	private final RoomName lobby = RoomName.parse("lobby");
	private final RoomName other = RoomName.parse("other");
	private final FakeChatService service = new FakeChatService();
	private final List<String> events = new ArrayList<String>();
	private long lastSeq = 0;

	/** A listener which does nothing. */
	private static class Adapter implements ChatListener {
		@Override public void memberJoined(long s, RoomName room, ChatMember member) {
		}
		@Override public void memberLeft(long s, RoomName room, ChatMember m, Departure d) {
		}
		@Override public void memberRenamed(long s, ChatMember previous, ChatMember member) {
		}
		@Override public void messageAdded(long s, ChatMessage message) {
		}
		@Override public void messageUpdated(long s, ChatMessage message) {
		}
		@Override public void topicChanged(long s, RoomName room, ChatTopic topic) {
		}
		@Override public void roomJoined(long s, RoomName room) {
		}
		@Override public void roomLeft(long s, RoomName room) {
		}
		@Override public void ownPresenceChanged(long s, RoomName room,
				RoomView.OwnPresence p) {
		}
		@Override public void statusChanged(long s, ChatStatus status) {
		}
		@Override public void ignoreListChanged(long s, Set<ChatMember> ignored) {
		}
		@Override public void serviceStopping(long s) {
		}
	}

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
			assertEquals(s, status.getEventSeq());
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

	private static ChatException.Kind kind(Future<?> future) throws InterruptedException {
		try {
			future.get();
			fail("Did not fail");
			return null;
		} catch(ExecutionException e) {
			return ((ChatException) e.getCause()).getKind();
		}
	}

	/** An own identity which publishes, in the lobby, WAITING or PRESENT. */
	private void publishInLobby(boolean present) throws Exception {
		service.addOwnIdentity(OWN, "me", true);
		service.simulatePublishingIdentity(OWN);
		service.join(lobby).get();
		if(present)
			service.simulateOwnPresence(lobby, RoomView.OwnPresence.PRESENT);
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

	@Test public void aStatusIsASnapshotOfTheGlobalState() throws Exception {
		publishInLobby(false);
		service.addListener(recorder);
		service.join(other).get();
		service.ignore(BOB).get();
		ChatStatus status = service.getStatus().get();
		assertEquals(lastSeq, status.getEventSeq());
		assertEquals(Arrays.asList(lobby, other), status.getJoinedRooms());
		assertEquals("[?|BOB1]", status.getIgnored().toString());
		service.part(other).get();
		service.unignore(BOB).get();
		status = service.getStatus().get();
		assertEquals(lastSeq, status.getEventSeq());
		assertEquals(Arrays.asList(lobby), status.getJoinedRooms());
		assertTrue(status.getIgnored().isEmpty());
	}

	@Test public void refusesCTCPAndSplitsEmptyLinesRight() throws Exception {
		publishInLobby(false);
		try {
			service.sendMessage(lobby, "\u0001PING 1\u0001", false).get();
			fail();
		} catch(ExecutionException e) {
			assertTrue(e.getCause() instanceof IllegalArgumentException);
		}
		assertEquals(0, service.sendMessage(lobby, "", false).get().size());
		assertEquals(1, service.sendMessage(lobby, "", true).get().size());
	}

	@Test public void splitsALongLine() throws Exception {
		publishInLobby(false);
		service.addListener(recorder);
		StringBuilder line = new StringBuilder();
		for(int i = 0; i < 1000; i++)
			line.append((char) ('a' + i % 26));
		List<ChatMessage> sent = service.sendMessage(lobby, line.toString(), false).get();
		assertEquals(3, sent.size());
		StringBuilder joined = new StringBuilder();
		for(ChatMessage message : sent) {
			assertTrue(TextRules.utf8Length(message.getText()) <= TextRules.MAX_MESSAGE_BYTES);
			assertEquals(ChatMessage.State.QUEUED, message.getState());
			joined.append(message.getText());
		}
		assertEquals(line.toString(), joined.toString());
		assertEquals(sent.get(0).getID() + 1, sent.get(1).getID());
		assertEquals(sent.get(1).getID() + 1, sent.get(2).getID());
		assertEquals(3, events.size());
	}

	@Test public void switchesThenCancels() throws Exception {
		service.addOwnIdentity(NEW, "new", true);
		publishInLobby(true);
		service.sendMessage(lobby, "queued", false).get();
		service.addListener(recorder);
		ChatStatus status = service.setActiveIdentity(NEW).get();
		assertTrue(status.isSwitching());
		assertEquals(lastSeq, status.getEventSeq());
		assertEquals(ChatException.Kind.SWITCH_PENDING,
			kind(service.sendMessage(lobby, "x", false)));
		service.setActiveIdentity(OWN).get(); // Cancels.
		service.setActiveIdentity(NEW).get();
		service.simulateSwitchComplete();
		assertEquals("[updated queued FAILED IDENTITY_SWITCHED, presence WAITING, "
			+ "status new|NEW1/null from me|OWN1, status me|OWN1/me|OWN1, "
			+ "status new|NEW1/null from me|OWN1, status new|NEW1/new|NEW1]",
			events.toString());
		assertEquals(RoomView.OwnPresence.WAITING,
			service.getRoomView(lobby).get().getOwnPresence());
	}

	@Test public void aSwitchIsPendingOnceAnInsertStarted() throws Exception {
		service.addOwnIdentity(NEW, "new", true);
		service.addOwnIdentity(OWN, "me", true);
		service.setActiveIdentity(OWN).get();
		service.join(lobby).get();
		assertFalse(service.setActiveIdentity(NEW).get().isSwitching()); // Nothing published.
		service.simulateOwnPresence(lobby, RoomView.OwnPresence.PRESENT);
		assertTrue(service.setActiveIdentity(OWN).get().isSwitching());

		FakeChatService topic = new FakeChatService();
		topic.addOwnIdentity(NEW, "new", true);
		topic.addOwnIdentity(OWN, "me", true);
		topic.setActiveIdentity(OWN).get();
		topic.join(lobby).get();
		topic.setTopic(lobby, "Welcome").get();
		assertTrue(topic.setActiveIdentity(NEW).get().isSwitching());
	}

	@Test public void partsAPresentRoomWithItsLeavingEdition() throws Exception {
		publishInLobby(true);
		service.setTime(T + 30500);
		ChatMessage bye = service.sendMessage(lobby, "bye", false).get().get(0);
		assertEquals(T + 30500, bye.getTime());
		service.addListener(recorder);
		service.part(lobby).get();
		assertEquals(ChatException.Kind.NOT_JOINED,
			kind(service.sendMessage(lobby, "late", false)));
		service.setTime(T + 2 * MINUTE);
		ChatMessage published = service.simulateMessageState(bye, ChatMessage.State.PUBLISHED,
			null);
		assertEquals(T, published.getTime());
		service.simulateOwnPresence(lobby, RoomView.OwnPresence.ABSENT);
		assertEquals("[roomLeft lobby, updated bye PUBLISHED, presence ABSENT]",
			events.toString());
		assertTrue(service.getStatus().get().getJoinedRooms().isEmpty());
	}

	@Test public void partsAWaitingRoomAtOnce() throws Exception {
		publishInLobby(false);
		service.sendMessage(lobby, "lost", false).get();
		service.addListener(recorder);
		service.part(lobby).get();
		assertEquals("[roomLeft lobby, updated lost FAILED ROOM_LEFT, presence ABSENT]",
			events.toString());
	}

	@Test public void joinsAgainWhileTheLeavingEditionIsInserted() throws Exception {
		publishInLobby(true);
		service.addListener(recorder);
		service.part(lobby).get();
		service.join(lobby).get();
		assertEquals(RoomView.OwnPresence.PRESENT,
			service.getRoomView(lobby).get().getOwnPresence());
		assertEquals(ChatException.Kind.NOT_JOINED,
			kind(service.sendMessage(lobby, "early", false)));
		service.simulateOwnPresence(lobby, RoomView.OwnPresence.ABSENT);
		service.sendMessage(lobby, "hi", false).get();
		assertEquals("[roomLeft lobby, roomJoined lobby, presence ABSENT, presence WAITING, "
			+ "added hi QUEUED]", events.toString());
	}

	@Test public void roundsTimesDownToTheMinute() throws Exception {
		publishInLobby(true);
		ChatMessage late = service.sendMessage(lobby, "late", false).get().get(0);
		// Waited more than 20 min: the time of its edition.
		service.setTime(T + 21 * MINUTE + 30000);
		assertEquals(T + 21 * MINUTE,
			service.simulateMessageState(late, ChatMessage.State.PUBLISHED, null).getTime());
		service.setTime(T + 22 * MINUTE + 59999);
		assertEquals(T + 22 * MINUTE,
			service.simulateMessage(lobby, BOB, "hello", false).getTime());
	}

	@Test public void failsEverythingOnceStopped() throws Exception {
		publishInLobby(false);
		service.addListener(recorder);
		service.simulateStop();
		ChatException.Kind terminated = ChatException.Kind.TERMINATED;
		assertEquals(terminated, kind(service.getStatus()));
		assertEquals(terminated, kind(service.getOwnIdentities()));
		assertEquals(terminated, kind(service.addFreechatContext(OWN)));
		assertEquals(terminated, kind(service.setActiveIdentity(OWN)));
		assertEquals(terminated, kind(service.join(other)));
		assertEquals(terminated, kind(service.part(lobby)));
		assertEquals(terminated, kind(service.sendMessage(lobby, "x", false)));
		assertEquals(terminated, kind(service.setTopic(lobby, "x")));
		assertEquals(terminated, kind(service.getRoomView(lobby)));
		assertEquals(terminated, kind(service.ignore(BOB)));
		assertEquals(terminated, kind(service.unignore(BOB)));
		assertEquals(terminated, kind(service.getMember(BOB)));
		try {
			service.simulateMessage(lobby, BOB, "x", false);
			fail();
		} catch(IllegalStateException expected) {
		}
		try {
			service.simulateStop();
			fail();
		} catch(IllegalStateException expected) {
		}
		assertEquals("[stopping]", events.toString());
	}

	@Test public void deliversInOrderWhenAListenerCallsTheService() throws Exception {
		publishInLobby(false);
		service.part(lobby).get();
		final List<Long> seqs = new ArrayList<Long>();
		service.addListener(new Adapter() {
			@Override public void roomJoined(long s, RoomName room) {
				if(room.equals(lobby))
					service.join(other);
			}
		});
		service.addListener(new Adapter() {
			@Override public void roomJoined(long s, RoomName room) {
				seqs.add(s);
			}
			@Override public void ownPresenceChanged(long s, RoomName room,
					RoomView.OwnPresence p) {
				seqs.add(s);
			}
		});
		long first = service.getStatus().get().getEventSeq() + 1;
		service.join(lobby).get();
		assertEquals(Arrays.asList(first, first + 1, first + 2, first + 3), seqs);
	}

	@Test public void deliversOneEventAtATimeFromManyThreads() throws Exception {
		publishInLobby(false);
		final AtomicBoolean inside = new AtomicBoolean();
		final AtomicBoolean overlapped = new AtomicBoolean();
		final List<Long> seqs = Collections.synchronizedList(new ArrayList<Long>());
		service.addListener(new Adapter() {
			@Override public void messageAdded(long s, ChatMessage message) {
				if(!inside.compareAndSet(false, true))
					overlapped.set(true);
				seqs.add(s);
				Thread.yield();
				inside.set(false);
			}
		});
		List<Thread> threads = new ArrayList<Thread>();
		for(int t = 0; t < 4; t++) {
			Thread thread = new Thread() {
				@Override public void run() {
					for(int i = 0; i < 200; i++)
						service.simulateMessage(lobby, BOB, "m" + i, false);
				}
			};
			threads.add(thread);
			thread.start();
		}
		for(Thread thread : threads)
			thread.join(10000);
		assertFalse(overlapped.get());
		assertEquals(800, seqs.size());
		for(int i = 1; i < seqs.size(); i++)
			assertTrue(seqs.toString(), seqs.get(i) > seqs.get(i - 1));
	}

	@Test public void showsTheLatestTopicOfAMemberNotIgnored() throws Exception {
		publishInLobby(true);
		service.simulateMemberJoined(lobby, CAROL, "carol");
		service.addListener(recorder);
		service.simulateTopic(lobby, BOB, "one");
		service.setTime(T + MINUTE);
		service.simulateTopic(lobby, CAROL, "two");
		service.ignore(CAROL).get();
		service.setTime(T + 2 * MINUTE);
		service.simulateTopic(lobby, CAROL, "three"); // Ignored: not shown.
		assertEquals("one", service.getRoomView(lobby).get().getTopic().getText());
		service.unignore(CAROL).get();
		service.simulateMemberLeft(lobby, CAROL, ChatListener.Departure.NOT_ACCEPTED);
		assertEquals("[topic one, topic two, ignored [carol|CAR1], topic one, ignored [], "
			+ "topic three, left carol|CAR1 NOT_ACCEPTED, topic one]", events.toString());
	}

	@Test public void showsTheMessagesKeptAgainOnceUnignored() throws Exception {
		publishInLobby(true);
		service.simulateMessage(lobby, BOB, "before", false);
		service.ignore(BOB).get();
		service.simulateMessage(lobby, BOB, "during", false); // Dropped.
		assertTrue(service.getRoomView(lobby).get().getMessages().isEmpty());
		service.unignore(BOB).get();
		List<ChatMessage> messages = service.getRoomView(lobby).get().getMessages();
		assertEquals(1, messages.size());
		assertEquals("before", messages.get(0).getText());
	}

	@Test public void keepsTheLastMessagesInAView() throws Exception {
		publishInLobby(true);
		for(int i = 0; i < RoomView.MAX_MESSAGES + 50; i++)
			service.simulateMessage(lobby, BOB, "m" + i, false);
		List<ChatMessage> messages = service.getRoomView(lobby).get().getMessages();
		assertEquals(RoomView.MAX_MESSAGES, messages.size());
		assertEquals("m50", messages.get(0).getText());
		assertEquals("m" + (RoomView.MAX_MESSAGES + 49),
			messages.get(messages.size() - 1).getText());
	}

	@Test public void aMemberJoinsOnce() throws Exception {
		publishInLobby(true);
		service.addListener(recorder);
		service.simulateMemberJoined(lobby, BOB, null);
		service.simulateMemberJoined(lobby, BOB, null);
		service.simulateMemberJoined(lobby, BOB, "bob");
		assertEquals("[joined ?|BOB1, renamed ?|BOB1 bob|BOB1]", events.toString());
		assertEquals(1, service.getRoomView(lobby).get().getMembers().size());
	}

	@Test public void recordsTheGetters() throws Exception {
		publishInLobby(false);
		service.calls.clear();
		service.getStatus().get();
		service.getOwnIdentities().get();
		service.getRoomView(lobby).get();
		service.getMember(BOB).get();
		assertEquals("[getStatus(), getOwnIdentities(), getRoomView(lobby), getMember(" + BOB
			+ ")]", service.calls.toString());
	}
}
