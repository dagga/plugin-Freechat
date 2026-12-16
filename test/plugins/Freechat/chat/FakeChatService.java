/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.TextRules;

/**
 * A {@link ChatService} without an engine, for the tests of the user interfaces. It keeps the
 * rooms in memory, completes every future at once on the caller's thread, and calls the
 * listeners on the caller's thread too. The test plays the other members and the network with
 * the {@code simulate...} methods, and reads what the interface asked in {@link #calls}.
 *
 * Unlike the real service, nothing here waits: an interface which works with it must still not
 * rely on the futures being complete when they are returned.
 */
public class FakeChatService implements ChatService {

	/** What the interface called, e.g. {@code join(lobby)}, in order. */
	public final List<String> calls = Collections.synchronizedList(new ArrayList<String>());

	private final List<ChatListener> listeners = new CopyOnWriteArrayList<ChatListener>();
	private final Map<String, ChatMember> ownIdentities = new LinkedHashMap<String, ChatMember>();
	private final Map<String, ChatMember> members = new TreeMap<String, ChatMember>();
	private final Map<RoomName, Room> rooms = new TreeMap<RoomName, Room>();
	private final Set<String> ignored = new TreeSet<String>();
	private final List<ChatStatus.Problem> problems = new ArrayList<ChatStatus.Problem>();
	private ChatMember active;
	private long now = 1767225600000L; // 2026-01-01 00:00 UTC
	private long nextID = 0;

	private static final class Room {
		RoomView.OwnPresence presence = RoomView.OwnPresence.PRESENT;
		final List<ChatMember> present = new ArrayList<ChatMember>();
		final List<ChatMessage> messages = new ArrayList<ChatMessage>();
		ChatTopic topic;
	}

	/** Adds an own identity the user may choose. */
	public synchronized ChatMember addOwnIdentity(String id, String nickname) {
		ChatMember member = new ChatMember(id, nickname);
		ownIdentities.put(id, member);
		members.put(id, member);
		return member;
	}

	/** Makes an identity active without a switch, as if the user chose it earlier. */
	public synchronized void simulateActiveIdentity(String id) {
		active = ownIdentities.get(id);
		if(active == null)
			throw new IllegalArgumentException("Not an own identity: " + id);
	}

	/** Moves the fake clock, which gives the time of new messages. */
	public synchronized void setTime(long millis) {
		now = millis;
	}

	// The interface's calls

	@Override public synchronized CompletableFuture<ChatStatus> getStatus() {
		return CompletableFuture.completedFuture(status());
	}

	@Override public synchronized CompletableFuture<List<ChatMember>> getOwnIdentities() {
		calls.add("getOwnIdentities()");
		return CompletableFuture.completedFuture(
			(List<ChatMember>) new ArrayList<ChatMember>(ownIdentities.values()));
	}

	@Override public CompletableFuture<ChatStatus> setActiveIdentity(String identityID) {
		ChatStatus status;
		synchronized(this) {
			calls.add("setActiveIdentity(" + identityID + ")");
			ChatMember member = ownIdentities.get(identityID);
			if(member == null)
				return failed(new ChatException(ChatException.Kind.UNKNOWN_IDENTITY, identityID));
			active = member;
			status = status();
		}
		for(ChatListener listener : listeners)
			listener.statusChanged(status);
		return CompletableFuture.completedFuture(status);
	}

	@Override public synchronized CompletableFuture<List<RoomName>> getJoinedRooms() {
		return CompletableFuture.completedFuture(
			(List<RoomName>) new ArrayList<RoomName>(rooms.keySet()));
	}

	@Override public CompletableFuture<Void> join(RoomName room) {
		synchronized(this) {
			calls.add("join(" + room + ")");
			if(active == null)
				return failed(new ChatException(ChatException.Kind.NO_ACTIVE_IDENTITY, "none"));
			if(rooms.containsKey(room))
				return CompletableFuture.completedFuture(null);
			rooms.put(room, new Room());
		}
		for(ChatListener listener : listeners) {
			listener.roomJoined(room);
			listener.ownPresenceChanged(room, RoomView.OwnPresence.PRESENT);
		}
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<Void> part(RoomName room) {
		synchronized(this) {
			calls.add("part(" + room + ")");
			if(rooms.remove(room) == null)
				return CompletableFuture.completedFuture(null);
		}
		for(ChatListener listener : listeners) {
			listener.ownPresenceChanged(room, RoomView.OwnPresence.ABSENT);
			listener.roomLeft(room);
		}
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<List<ChatMessage>> sendMessage(RoomName room, String text,
			boolean action) {
		List<ChatMessage> sent = new ArrayList<ChatMessage>();
		synchronized(this) {
			calls.add("sendMessage(" + room + ", " + text + ", " + action + ")");
			Room state = rooms.get(room);
			if(active == null)
				return failed(new ChatException(ChatException.Kind.NO_ACTIVE_IDENTITY, "none"));
			if(state == null)
				return failed(new ChatException(ChatException.Kind.NOT_JOINED, room.toString()));
			for(String part : TextRules.toMessageTexts(text)) {
				ChatMessage message = new ChatMessage(nextID++, room, active, now, part, action,
					ChatMessage.State.QUEUED, null);
				state.messages.add(message);
				sent.add(message);
			}
		}
		for(ChatMessage message : sent)
			for(ChatListener listener : listeners)
				listener.messageAdded(message);
		return CompletableFuture.completedFuture(sent);
	}

	@Override public CompletableFuture<Void> setTopic(RoomName room, String text) {
		ChatTopic topic;
		synchronized(this) {
			calls.add("setTopic(" + room + ", " + text + ")");
			Room state = rooms.get(room);
			if(state == null)
				return failed(new ChatException(ChatException.Kind.NOT_JOINED, room.toString()));
			if(!TextRules.isValid(text, TextRules.MAX_TOPIC_BYTES))
				return failed(new IllegalArgumentException("Invalid topic"));
			topic = new ChatTopic(room, text, active, now);
			state.topic = topic;
		}
		for(ChatListener listener : listeners)
			listener.topicChanged(room, topic);
		return CompletableFuture.completedFuture(null);
	}

	@Override public synchronized CompletableFuture<RoomView> getRoomView(RoomName room) {
		Room state = rooms.get(room);
		if(state == null)
			return failed(new ChatException(ChatException.Kind.NOT_JOINED, room.toString()));
		List<ChatMessage> shown = new ArrayList<ChatMessage>();
		for(ChatMessage message : state.messages)
			if(!ignored.contains(message.getAuthor().getID()))
				shown.add(message);
		return CompletableFuture.completedFuture(new RoomView(room, state.presence,
			new ArrayList<ChatMember>(state.present), shown, state.topic, nextID - 1));
	}

	@Override public synchronized CompletableFuture<Set<String>> getIgnored() {
		return CompletableFuture.completedFuture((Set<String>) new TreeSet<String>(ignored));
	}

	@Override public synchronized CompletableFuture<Void> ignore(String identityID) {
		calls.add("ignore(" + identityID + ")");
		ignored.add(identityID);
		return CompletableFuture.completedFuture(null);
	}

	@Override public synchronized CompletableFuture<Void> unignore(String identityID) {
		calls.add("unignore(" + identityID + ")");
		ignored.remove(identityID);
		return CompletableFuture.completedFuture(null);
	}

	@Override public synchronized CompletableFuture<ChatMember> getMember(String identityID) {
		ChatMember member = members.get(identityID);
		return CompletableFuture.completedFuture(
			member != null ? member : new ChatMember(identityID, null));
	}

	@Override public void addListener(ChatListener listener) {
		listeners.add(listener);
	}

	@Override public void removeListener(ChatListener listener) {
		listeners.remove(listener);
	}

	// The other members and the network, played by the test

	/** A member becomes present in a joined room. */
	public ChatMember simulateMemberJoined(RoomName room, String id, String nickname) {
		ChatMember member = new ChatMember(id, nickname);
		synchronized(this) {
			members.put(id, member);
			rooms.get(room).present.add(0, member);
		}
		for(ChatListener listener : listeners)
			listener.memberJoined(room, member);
		return member;
	}

	/** A present member leaves a joined room. */
	public void simulateMemberLeft(RoomName room, String id, ChatListener.Departure departure) {
		ChatMember member;
		synchronized(this) {
			member = members.get(id);
			rooms.get(room).present.remove(member);
		}
		for(ChatListener listener : listeners)
			listener.memberLeft(room, member, departure);
	}

	/** A message of a member is read from the network. */
	public ChatMessage simulateMessage(RoomName room, String id, String text, boolean action) {
		ChatMessage message;
		synchronized(this) {
			ChatMember author = members.get(id);
			if(author == null)
				author = new ChatMember(id, null);
			message = new ChatMessage(nextID++, room, author, now, text, action,
				ChatMessage.State.RECEIVED, null);
			if(ignored.contains(id))
				return message;
			rooms.get(room).messages.add(message);
		}
		for(ChatListener listener : listeners)
			listener.messageAdded(message);
		return message;
	}

	/** One of the user's messages changes state, e.g. is published. */
	public ChatMessage simulateMessageState(ChatMessage message, ChatMessage.State state,
			String failure) {
		ChatMessage updated = message.withState(message.getTime(), state, failure);
		synchronized(this) {
			List<ChatMessage> list = rooms.get(message.getRoom()).messages;
			list.set(list.indexOf(message), updated);
		}
		for(ChatListener listener : listeners)
			listener.messageUpdated(updated);
		return updated;
	}

	/** A member sets the topic. */
	public void simulateTopic(RoomName room, String id, String text) {
		ChatTopic topic;
		synchronized(this) {
			topic = new ChatTopic(room, text, members.get(id), now);
			rooms.get(room).topic = topic;
		}
		for(ChatListener listener : listeners)
			listener.topicChanged(room, topic);
	}

	/** The nickname of a member becomes known or changes. */
	public void simulateRename(String id, String nickname) {
		ChatMember previous;
		ChatMember renamed = new ChatMember(id, nickname);
		synchronized(this) {
			previous = members.put(id, renamed);
			for(Room room : rooms.values()) {
				int index = room.present.indexOf(previous);
				if(index >= 0)
					room.present.set(index, renamed);
			}
		}
		for(ChatListener listener : listeners)
			listener.memberRenamed(previous, renamed);
	}

	/** The user's presence in a room changes, e.g. WAITING during a switch. */
	public void simulateOwnPresence(RoomName room, RoomView.OwnPresence presence) {
		synchronized(this) {
			rooms.get(room).presence = presence;
		}
		for(ChatListener listener : listeners)
			listener.ownPresenceChanged(room, presence);
	}

	/** A problem starts or ends. */
	public void simulateProblem(ChatStatus.Problem problem, boolean present) {
		ChatStatus status;
		synchronized(this) {
			problems.remove(problem);
			if(present)
				problems.add(problem);
			status = status();
		}
		for(ChatListener listener : listeners)
			listener.statusChanged(status);
	}

	private ChatStatus status() {
		return new ChatStatus(active, null, -1, new ArrayList<ChatStatus.Problem>(problems));
	}

	private static <T> CompletableFuture<T> failed(Throwable t) {
		CompletableFuture<T> future = new CompletableFuture<T>();
		future.completeExceptionally(t);
		return future;
	}
}
