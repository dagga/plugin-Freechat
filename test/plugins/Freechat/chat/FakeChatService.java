/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.TextRules;

/**
 * A {@link ChatService} without an engine, for the tests of the user interfaces. It keeps the
 * rooms in memory and plays the other members and the network through the {@code simulate...}
 * methods; {@link #calls} records what the interface asked.
 *
 * It follows the service's contract on what happens, in which order, with which seqs: a join
 * gives WAITING until {@link #simulateOwnPresence}, a switch stays pending until
 * {@link #simulateSwitchComplete()}, a part fails the queued messages with ROOM_LEFT after
 * roomLeft, CTCP is refused. Unlike the real service, it runs everything at once on the
 * caller's thread, futures and listeners included: an interface tested with it must still work
 * when they complete later, on another thread.
 */
public class FakeChatService implements ChatService {

	/** The session of the fake's status and views. */
	public static final long SESSION = 42;

	/** What the interface called, e.g. {@code join(lobby)}, in order. */
	public final List<String> calls = Collections.synchronizedList(new ArrayList<String>());

	private final List<ChatListener> listeners = new CopyOnWriteArrayList<ChatListener>();
	private final Map<String, Boolean> ownIdentities = new LinkedHashMap<String, Boolean>();
	private final Map<String, String> nicknames = new TreeMap<String, String>();
	private final DisplayNames displayNames = new DisplayNames();
	private final Map<RoomName, Room> rooms = new TreeMap<RoomName, Room>();
	private final Set<String> ignored = new LinkedHashSet<String>();
	private final Set<ChatStatus.Problem> problems = EnumSet.noneOf(ChatStatus.Problem.class);
	private String view;
	private String publishing;
	private String previous;
	private boolean hasPublished = false;
	private long now = 1767225600000L; // 2026-01-01 00:00 UTC
	private long nextID = 0;
	private long seq = 0;
	private boolean stopped = false;

	private static final class Room {
		RoomView.OwnPresence presence = RoomView.OwnPresence.WAITING;
		final List<String> present = new ArrayList<String>();
		final List<ChatMessage> messages = new ArrayList<ChatMessage>();
		ChatTopic topic;
	}

	/** An event to give to the listeners once the fake's lock is released. */
	private interface Event {
		void give(ChatListener listener, long seq);
	}

	private final List<Object[]> pending = new ArrayList<Object[]>();

	// Setting up

	/** Adds an own identity the user may choose. */
	public synchronized ChatMember addOwnIdentity(String id, String nickname,
			boolean hasFreechatContext) {
		ownIdentities.put(id, hasFreechatContext);
		nicknames.put(id, nickname);
		displayNames.put(id, nickname);
		return member(id);
	}

	/** Makes an identity the one which publishes, without a switch, as if chosen earlier. */
	public synchronized void simulatePublishingIdentity(String id) {
		if(!ownIdentities.containsKey(id))
			throw new IllegalArgumentException("Not an own identity: " + id);
		view = publishing = id;
		hasPublished = true;
	}

	/** Moves the fake clock, which gives the time of new messages. */
	public synchronized void setTime(long millis) {
		now = millis;
	}

	// The interface's calls

	@Override public synchronized CompletableFuture<ChatStatus> getStatus() {
		return CompletableFuture.completedFuture(status());
	}

	@Override public synchronized CompletableFuture<List<ChatOwnIdentity>> getOwnIdentities() {
		calls.add("getOwnIdentities()");
		List<ChatOwnIdentity> list = new ArrayList<ChatOwnIdentity>();
		for(Map.Entry<String, Boolean> entry : ownIdentities.entrySet())
			list.add(new ChatOwnIdentity(member(entry.getKey()), entry.getValue()));
		return CompletableFuture.completedFuture(list);
	}

	@Override public synchronized CompletableFuture<Void> addFreechatContext(String id) {
		calls.add("addFreechatContext(" + id + ")");
		if(!ownIdentities.containsKey(id))
			return failed(new ChatException(ChatException.Kind.UNKNOWN_IDENTITY, id));
		ownIdentities.put(id, true);
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<ChatStatus> setActiveIdentity(String id) {
		final ChatStatus status;
		synchronized(this) {
			calls.add("setActiveIdentity(" + id + ")");
			Boolean context = ownIdentities.get(id);
			if(context == null)
				return failed(new ChatException(ChatException.Kind.UNKNOWN_IDENTITY, id));
			if(!context)
				return failed(new ChatException(ChatException.Kind.NO_FREECHAT_CONTEXT, id));
			if(id.equals(view))
				return CompletableFuture.completedFuture(status());
			if(previous != null && id.equals(previous)) {
				publishing = previous; // Cancels the switch.
				previous = null;
			} else if(!hasPublished) {
				publishing = id;
			} else {
				if(previous == null)
					previous = publishing;
				publishing = null;
			}
			view = id;
			status = status();
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.statusChanged(s, status);
				}
			});
		}
		flush();
		return CompletableFuture.completedFuture(status);
	}

	@Override public synchronized CompletableFuture<List<RoomName>> getJoinedRooms() {
		return CompletableFuture.completedFuture(
			(List<RoomName>) new ArrayList<RoomName>(rooms.keySet()));
	}

	@Override public CompletableFuture<Void> join(final RoomName room) {
		synchronized(this) {
			calls.add("join(" + room + ")");
			if(rooms.containsKey(room))
				return CompletableFuture.completedFuture(null);
			rooms.put(room, new Room());
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.roomJoined(s, room);
				}
			});
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.ownPresenceChanged(s, room, RoomView.OwnPresence.WAITING);
				}
			});
		}
		flush();
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<Void> part(final RoomName room) {
		synchronized(this) {
			calls.add("part(" + room + ")");
			Room state = rooms.remove(room);
			if(state == null)
				return CompletableFuture.completedFuture(null);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.roomLeft(s, room);
				}
			});
			for(ChatMessage message : state.messages)
				if(message.getState() == ChatMessage.State.QUEUED) {
					final ChatMessage failed = message.withState(message.getTime(),
						ChatMessage.State.FAILED, ChatMessage.Failure.ROOM_LEFT);
					queue(new Event() {
						@Override public void give(ChatListener l, long s) {
							l.messageUpdated(s, failed);
						}
					});
				}
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.ownPresenceChanged(s, room, RoomView.OwnPresence.ABSENT);
				}
			});
		}
		flush();
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<List<ChatMessage>> sendMessage(RoomName room, String text,
			boolean action) {
		List<ChatMessage> sent = new ArrayList<ChatMessage>();
		synchronized(this) {
			calls.add("sendMessage(" + room + ", " + text + ", " + action + ")");
			if(text.indexOf('\u0001') >= 0)
				return failed(new IllegalArgumentException("CTCP in the text"));
			if(view == null)
				return failed(new ChatException(ChatException.Kind.NO_ACTIVE_IDENTITY, "none"));
			if(publishing == null)
				return failed(new ChatException(ChatException.Kind.SWITCH_PENDING, "switch"));
			Room state = rooms.get(room);
			if(state == null)
				return failed(new ChatException(ChatException.Kind.NOT_JOINED, room.toString()));
			List<String> texts = TextRules.split(TextRules.sanitize(text),
				TextRules.MAX_MESSAGE_BYTES);
			if(texts.isEmpty() && action)
				texts = Collections.singletonList("");
			for(String part : texts) {
				final ChatMessage message = new ChatMessage(nextID++, room, member(publishing),
					now, part, action, ChatMessage.State.QUEUED, null);
				state.messages.add(message);
				sent.add(message);
				queue(new Event() {
					@Override public void give(ChatListener l, long s) {
						l.messageAdded(s, message);
					}
				});
			}
			hasPublished = true;
		}
		flush();
		return CompletableFuture.completedFuture(sent);
	}

	@Override public CompletableFuture<Void> setTopic(final RoomName room, String text) {
		synchronized(this) {
			calls.add("setTopic(" + room + ", " + text + ")");
			if(view == null)
				return failed(new ChatException(ChatException.Kind.NO_ACTIVE_IDENTITY, "none"));
			if(publishing == null)
				return failed(new ChatException(ChatException.Kind.SWITCH_PENDING, "switch"));
			Room state = rooms.get(room);
			if(state == null)
				return failed(new ChatException(ChatException.Kind.NOT_JOINED, room.toString()));
			List<String> cut = TextRules.split(TextRules.sanitize(text),
				TextRules.MAX_TOPIC_BYTES);
			final ChatTopic topic = new ChatTopic(room, cut.isEmpty() ? "" : cut.get(0),
				member(publishing), now);
			state.topic = topic;
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.topicChanged(s, room, topic);
				}
			});
		}
		flush();
		return CompletableFuture.completedFuture(null);
	}

	@Override public synchronized CompletableFuture<RoomView> getRoomView(RoomName room) {
		Room state = rooms.get(room);
		if(state == null)
			return failed(new ChatException(ChatException.Kind.NOT_JOINED, room.toString()));
		List<ChatMember> present = new ArrayList<ChatMember>();
		for(String id : state.present)
			present.add(member(id));
		List<ChatMessage> shown = new ArrayList<ChatMessage>();
		for(ChatMessage message : state.messages)
			if(!ignored.contains(message.getAuthor().getID()))
				shown.add(message.withAuthor(member(message.getAuthor().getID())));
		Collections.sort(shown, ChatMessage.DISPLAY_ORDER);
		ChatTopic topic = state.topic;
		if(topic != null && ignored.contains(topic.getSetBy().getID()))
			topic = null;
		return CompletableFuture.completedFuture(new RoomView(SESSION, seq, room,
			state.presence, present, shown, topic));
	}

	@Override public synchronized CompletableFuture<Set<ChatMember>> getIgnored() {
		return CompletableFuture.completedFuture(ignoredMembers());
	}

	@Override public CompletableFuture<Void> ignore(String id) {
		changeIgnored("ignore", id, true);
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<Void> unignore(String id) {
		changeIgnored("unignore", id, false);
		return CompletableFuture.completedFuture(null);
	}

	private void changeIgnored(String call, String id, boolean ignore) {
		synchronized(this) {
			calls.add(call + "(" + id + ")");
			if(!(ignore ? ignored.add(id) : ignored.remove(id)))
				return;
			knowMember(id);
			final Set<ChatMember> now = ignoredMembers();
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.ignoreListChanged(s, now);
				}
			});
			for(final Map.Entry<RoomName, Room> room : rooms.entrySet()) {
				ChatTopic topic = room.getValue().topic;
				if(topic != null && topic.getSetBy().getID().equals(id)) {
					final ChatTopic shown = ignore ? null : topic;
					queue(new Event() {
						@Override public void give(ChatListener l, long s) {
							l.topicChanged(s, room.getKey(), shown);
						}
					});
				}
			}
		}
		flush();
	}

	@Override public synchronized CompletableFuture<ChatMember> getMember(String id) {
		knowMember(id);
		return CompletableFuture.completedFuture(member(id));
	}

	@Override public void addListener(ChatListener listener) {
		listeners.add(listener);
	}

	@Override public void removeListener(ChatListener listener) {
		listeners.remove(listener);
	}

	// The other members, the network and the engine, played by the test

	/** A member becomes present in a joined room, its nickname null if not known yet. */
	public ChatMember simulateMemberJoined(final RoomName room, String id, String nickname) {
		final ChatMember member;
		synchronized(this) {
			if(nickname != null || !nicknames.containsKey(id))
				rename(id, nickname);
			rooms.get(room).present.add(0, id);
			member = member(id);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.memberJoined(s, room, member);
				}
			});
		}
		flush();
		return member;
	}

	/** A present member leaves a joined room. */
	public void simulateMemberLeft(final RoomName room, String id,
			final ChatListener.Departure departure) {
		synchronized(this) {
			rooms.get(room).present.remove(id);
			final ChatMember member = member(id);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.memberLeft(s, room, member, departure);
				}
			});
		}
		flush();
	}

	/** A message of a member is read from the network; nothing happens if it is ignored. */
	public ChatMessage simulateMessage(RoomName room, String id, String text, boolean action) {
		final ChatMessage message;
		synchronized(this) {
			knowMember(id);
			message = new ChatMessage(nextID++, room, member(id), now, text, action,
				ChatMessage.State.RECEIVED, null);
			if(ignored.contains(id))
				return message;
			rooms.get(room).messages.add(message);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.messageAdded(s, message);
				}
			});
		}
		flush();
		return message;
	}

	/** One of the user's messages changes state, e.g. is published. */
	public ChatMessage simulateMessageState(ChatMessage message, ChatMessage.State state,
			ChatMessage.Failure failure) {
		final ChatMessage updated = message.withState(message.getTime(), state, failure);
		synchronized(this) {
			Room room = rooms.get(message.getRoom());
			if(room != null)
				for(int i = 0; i < room.messages.size(); i++)
					if(room.messages.get(i).getID() == message.getID())
						room.messages.set(i, updated);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.messageUpdated(s, updated);
				}
			});
		}
		flush();
		return updated;
	}

	/** A member sets the topic; the listeners do not hear of it if the member is ignored. */
	public void simulateTopic(final RoomName room, String id, String text) {
		synchronized(this) {
			knowMember(id);
			final ChatTopic topic = new ChatTopic(room, text, member(id), now);
			rooms.get(room).topic = topic;
			if(ignored.contains(id))
				return;
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.topicChanged(s, room, topic);
				}
			});
		}
		flush();
	}

	/** The nickname of a member becomes known or changes, which may rename others too. */
	public void simulateRename(String id, String nickname) {
		synchronized(this) {
			rename(id, nickname);
		}
		flush();
	}

	/** The user's presence in a room changes, e.g. PRESENT once the first edition is out. */
	public void simulateOwnPresence(final RoomName room, final RoomView.OwnPresence presence) {
		synchronized(this) {
			rooms.get(room).presence = presence;
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.ownPresenceChanged(s, room, presence);
				}
			});
		}
		flush();
	}

	/** The pending switch completes: the view identity publishes. */
	public void simulateSwitchComplete() {
		synchronized(this) {
			if(previous == null)
				throw new IllegalStateException("No switch");
			previous = null;
			publishing = view;
			final ChatStatus status = status();
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.statusChanged(s, status);
				}
			});
		}
		flush();
	}

	/** A problem starts or ends. */
	public void simulateProblem(ChatStatus.Problem problem, boolean present) {
		synchronized(this) {
			if(present ? !problems.add(problem) : !problems.remove(problem))
				return;
			final ChatStatus status = status();
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.statusChanged(s, status);
				}
			});
		}
		flush();
	}

	/** The plugin stops: serviceStopping, then every call fails with TERMINATED. */
	public void simulateStop() {
		synchronized(this) {
			stopped = true;
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.serviceStopping(s);
				}
			});
		}
		flush();
	}

	/** @return Whether {@link #simulateStop()} was called. */
	public synchronized boolean isStopped() {
		return stopped;
	}

	// Inside

	private void knowMember(String id) {
		if(!nicknames.containsKey(id))
			rename(id, null);
	}

	/** Sets a nickname and queues a memberRenamed for each name which changed. */
	private void rename(String id, String nickname) {
		boolean known = nicknames.containsKey(id);
		final Map<String, ChatMember> before = new TreeMap<String, ChatMember>();
		for(String other : nicknames.keySet())
			before.put(other, member(other));
		nicknames.put(id, nickname);
		for(String changed : displayNames.put(id, nickname).keySet()) {
			if(changed.equals(id) && !known)
				continue; // New: no rename.
			final ChatMember previousMember = before.get(changed);
			final ChatMember renamed = member(changed);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.memberRenamed(s, previousMember, renamed);
				}
			});
		}
	}

	private ChatMember member(String id) {
		return new ChatMember(id, nicknames.get(id), displayNames.get(id));
	}

	private Set<ChatMember> ignoredMembers() {
		Set<ChatMember> set = new LinkedHashSet<ChatMember>();
		for(String id : ignored)
			set.add(member(id));
		return Collections.unmodifiableSet(set);
	}

	private ChatStatus status() {
		return new ChatStatus(SESSION, view == null ? null : member(view),
			publishing == null ? null : member(publishing),
			previous == null ? null : member(previous), previous == null ? -1 : now + 25 * 60000,
			problems);
	}

	/** Gives the event a seq now, under the lock, so that seqs follow the state's changes. */
	private void queue(Event event) {
		pending.add(new Object[] { event, ++seq });
	}

	/** Gives the queued events to the listeners, outside the lock, in order. */
	private void flush() {
		List<Object[]> events;
		synchronized(this) {
			events = new ArrayList<Object[]>(pending);
			pending.clear();
		}
		for(Object[] event : events)
			for(ChatListener listener : listeners)
				((Event) event[0]).give(listener, (Long) event[1]);
	}

	private static <T> CompletableFuture<T> failed(Throwable t) {
		CompletableFuture<T> future = new CompletableFuture<T>();
		future.completeExceptionally(t);
		return future;
	}
}
