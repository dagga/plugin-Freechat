/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.TextRules;

/**
 * A {@link ChatService} without an engine, for the tests of the user interfaces. It keeps the
 * rooms in memory and plays the other members and the network through the {@code simulate...}
 * methods; {@link #calls} records what the interface asked, getters included.
 *
 * It follows the service's contract on what happens, in which order, with which seqs, as the
 * engine does it:
 * <ul>
 * <li>a join gives WAITING until {@link #simulateOwnPresence};</li>
 * <li>a switch starts once anything was published (a message or a topic sent, or a PRESENT
 *     room): it fails the queued messages with IDENTITY_SWITCHED and puts every room in
 *     WAITING, and stays pending until {@link #simulateSwitchComplete()};</li>
 * <li>a part of a PRESENT room keeps its queued messages QUEUED, for the leaving edition, and
 *     gives ABSENT only at {@link #simulateOwnPresence} ABSENT; a part of a room which is not
 *     PRESENT fails them with ROOM_LEFT and gives ABSENT at once; a room joined again while it
 *     is being left gets ABSENT then WAITING once the leaving edition is out;</li>
 * <li>the topic shown is the latest one of a member who is not ignored nor left as no longer
 *     accepted; the messages received before an ignore are kept and shown again after an
 *     unignore;</li>
 * <li>received and published times are rounded down to the minute; CTCP is refused;</li>
 * <li>after {@link #simulateStop()}, every call fails with TERMINATED, the simulate methods
 *     throw IllegalStateException, and no event follows serviceStopping.</li>
 * </ul>
 *
 * Unlike the real service, it runs everything on the caller's thread and completes the futures
 * at once. The events are delivered one at a time, in seq order, to every listener, whatever the
 * thread: a call made by a listener, or from another thread during a delivery, queues its events,
 * which the delivering thread gives after the current one. Such a call returns a completed future
 * before its events are given: an interface tested with it must still work when the futures
 * complete later, on another thread.
 */
public class FakeChatService implements ChatService {

	/** The session of the fake's status and views. */
	public static final long SESSION = 42;

	/** How long a message may wait for its edition and keep its own time. */
	private static final long MAX_MESSAGE_DELAY = TimeUnit.MINUTES.toMillis(20);

	/** What the interface called, e.g. {@code join(lobby)}, in order. */
	public final List<String> calls = Collections.synchronizedList(new ArrayList<String>());

	private final List<Registration> listeners = new CopyOnWriteArrayList<Registration>();
	private final Map<String, Boolean> ownIdentities = new LinkedHashMap<String, Boolean>();
	private final Map<String, String> nicknames = new TreeMap<String, String>();
	private final DisplayNames displayNames = new DisplayNames();
	/** ID → the name to show last told to the listeners. */
	private final Map<String, String> names = new HashMap<String, String>();
	/** The rooms joined. */
	private final Map<RoomName, Room> rooms = new TreeMap<RoomName, Room>();
	/** The rooms being left: their leaving edition is not out yet. */
	private final Map<RoomName, Room> leaving = new TreeMap<RoomName, Room>();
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

	/** The events with their seq, not delivered yet; guarded by this. */
	private final Deque<Object[]> pending = new ArrayDeque<Object[]>();

	/** Held while events are delivered, so that one thread delivers at a time. */
	private final Object deliveryLock = new Object();
	/** Whether a thread delivers events; guarded by deliveryLock. */
	private boolean delivering = false;

	private static final class Room {
		RoomView.OwnPresence presence = RoomView.OwnPresence.WAITING;
		final List<String> present = new ArrayList<String>();
		final List<ChatMessage> messages = new ArrayList<ChatMessage>();
		/** Member ID → its latest topic, the latest set last. */
		final Map<String, ChatTopic> topics = new LinkedHashMap<String, ChatTopic>();
		/** The topic last told to the listeners. */
		ChatTopic shown;
	}

	private static final class Registration {
		final ChatListener listener;
		/** The seq of the last event before the listener was added. */
		final long after;

		Registration(ChatListener listener, long after) {
			this.listener = listener;
			this.after = after;
		}
	}

	/** An event to give to the listeners once the fake's lock is released. */
	private interface Event {
		void give(ChatListener listener, long seq);
	}

	// Setting up

	/** Adds an own identity the user may choose. */
	public ChatMember addOwnIdentity(String id, String nickname, boolean hasFreechatContext) {
		ChatMember member;
		synchronized(this) {
			ownIdentities.put(id, hasFreechatContext);
			rename(id, nickname);
			member = member(id);
		}
		flush();
		return member;
	}

	/**
	 * Makes an identity the one which publishes, without a switch, as if chosen and used
	 * earlier: a later choice of another identity starts a switch.
	 */
	public synchronized void simulatePublishingIdentity(String id) {
		checkRunning();
		if(!ownIdentities.containsKey(id))
			throw new IllegalArgumentException("Not an own identity: " + id);
		view = publishing = id;
		previous = null;
		hasPublished = true;
	}

	/** Moves the fake clock, which gives the time of new messages. */
	public synchronized void setTime(long millis) {
		now = millis;
	}

	// The interface's calls

	@Override public synchronized CompletableFuture<ChatStatus> getStatus() {
		calls.add("getStatus()");
		if(stopped)
			return terminated();
		return CompletableFuture.completedFuture(status(seq));
	}

	@Override public synchronized CompletableFuture<List<ChatOwnIdentity>> getOwnIdentities() {
		calls.add("getOwnIdentities()");
		if(stopped)
			return terminated();
		List<ChatOwnIdentity> list = new ArrayList<ChatOwnIdentity>();
		for(Map.Entry<String, Boolean> entry : ownIdentities.entrySet())
			list.add(new ChatOwnIdentity(member(entry.getKey()), entry.getValue()));
		return CompletableFuture.completedFuture(list);
	}

	@Override public synchronized CompletableFuture<Void> addFreechatContext(String id) {
		calls.add("addFreechatContext(" + id + ")");
		if(stopped)
			return terminated();
		if(!ownIdentities.containsKey(id))
			return failed(new ChatException(ChatException.Kind.UNKNOWN_IDENTITY, id));
		ownIdentities.put(id, true);
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<ChatStatus> setActiveIdentity(String id) {
		final ChatStatus status;
		synchronized(this) {
			calls.add("setActiveIdentity(" + id + ")");
			if(stopped)
				return terminated();
			Boolean context = ownIdentities.get(id);
			if(context == null)
				return failed(new ChatException(ChatException.Kind.UNKNOWN_IDENTITY, id));
			if(!context)
				return failed(new ChatException(ChatException.Kind.NO_FREECHAT_CONTEXT, id));
			if(id.equals(view))
				return CompletableFuture.completedFuture(status(seq));
			if(previous != null && id.equals(previous)) {
				publishing = previous; // Cancels the switch.
				previous = null;
			} else if(!hasPublished) {
				publishing = id;
			} else if(previous == null) {
				previous = publishing;
				publishing = null;
				stopPublishing();
			}
			view = id;
			status = queueStatus();
		}
		flush();
		return CompletableFuture.completedFuture(status);
	}

	@Override public CompletableFuture<Void> join(final RoomName room) {
		synchronized(this) {
			calls.add("join(" + room + ")");
			if(stopped)
				return terminated();
			if(rooms.containsKey(room))
				return CompletableFuture.completedFuture(null);
			Room state = new Room();
			Room left = leaving.get(room);
			if(left != null)
				state.presence = left.presence; // The leaving edition is not out yet.
			rooms.put(room, state);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.roomJoined(s, room);
				}
			});
			if(left == null)
				queuePresence(room, RoomView.OwnPresence.WAITING);
		}
		flush();
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<Void> part(final RoomName room) {
		synchronized(this) {
			calls.add("part(" + room + ")");
			if(stopped)
				return terminated();
			Room state = rooms.remove(room);
			if(state == null)
				return CompletableFuture.completedFuture(null);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.roomLeft(s, room);
				}
			});
			if(leaving.containsKey(room)) {
				// Joined again, then left, while the leaving edition is not out: it still goes.
			} else if(state.presence == RoomView.OwnPresence.PRESENT) {
				leaving.put(room, state); // The queued messages go with the leaving edition.
			} else {
				failQueued(state, ChatMessage.Failure.ROOM_LEFT);
				queuePresence(room, RoomView.OwnPresence.ABSENT);
			}
		}
		flush();
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<List<ChatMessage>> sendMessage(RoomName room, String text,
			boolean action) {
		List<ChatMessage> sent = new ArrayList<ChatMessage>();
		synchronized(this) {
			calls.add("sendMessage(" + room + ", " + text + ", " + action + ")");
			if(stopped)
				return terminated();
			if(text.indexOf('\u0001') >= 0)
				return failed(new IllegalArgumentException("CTCP in the text"));
			Room state = sendableRoom(room);
			if(state == null)
				return failed(refusal(room));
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
			if(!texts.isEmpty())
				hasPublished = true;
		}
		flush();
		return CompletableFuture.completedFuture(sent);
	}

	@Override public CompletableFuture<Void> setTopic(final RoomName room, String text) {
		synchronized(this) {
			calls.add("setTopic(" + room + ", " + text + ")");
			if(stopped)
				return terminated();
			Room state = sendableRoom(room);
			if(state == null)
				return failed(refusal(room));
			String cut = TextRules.truncate(TextRules.sanitize(text), TextRules.MAX_TOPIC_BYTES);
			setLatestTopic(state, new ChatTopic(room, cut, member(publishing), now));
			updateTopic(room, state);
			hasPublished = true;
		}
		flush();
		return CompletableFuture.completedFuture(null);
	}

	@Override public synchronized CompletableFuture<RoomView> getRoomView(RoomName room) {
		calls.add("getRoomView(" + room + ")");
		if(stopped)
			return terminated();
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
		if(shown.size() > RoomView.MAX_MESSAGES)
			shown = shown.subList(shown.size() - RoomView.MAX_MESSAGES, shown.size());
		ChatTopic topic = state.shown;
		if(topic != null)
			topic = new ChatTopic(room, topic.getText(), member(topic.getSetBy().getID()),
				topic.getTime());
		return CompletableFuture.completedFuture(new RoomView(SESSION, seq, room,
			state.presence, present, shown, topic));
	}

	@Override public CompletableFuture<Void> ignore(String id) {
		return changeIgnored("ignore", id, true);
	}

	@Override public CompletableFuture<Void> unignore(String id) {
		return changeIgnored("unignore", id, false);
	}

	private CompletableFuture<Void> changeIgnored(String call, String id, boolean ignore) {
		synchronized(this) {
			calls.add(call + "(" + id + ")");
			if(stopped)
				return terminated();
			if(!(ignore ? ignored.add(id) : ignored.remove(id)))
				return CompletableFuture.completedFuture(null);
			knowMember(id);
			final Set<ChatMember> now = ignoredMembers();
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.ignoreListChanged(s, now);
				}
			});
			for(Map.Entry<RoomName, Room> room : rooms.entrySet())
				updateTopic(room.getKey(), room.getValue());
		}
		flush();
		return CompletableFuture.completedFuture(null);
	}

	@Override public CompletableFuture<ChatMember> getMember(String id) {
		ChatMember member;
		synchronized(this) {
			calls.add("getMember(" + id + ")");
			if(stopped)
				return terminated();
			knowMember(id);
			member = member(id);
		}
		flush(); // A member new to the service may lengthen the names of others.
		return CompletableFuture.completedFuture(member);
	}

	@Override public synchronized void addListener(ChatListener listener) {
		listeners.add(new Registration(listener, seq));
	}

	@Override public synchronized void removeListener(ChatListener listener) {
		for(Registration registration : listeners)
			if(registration.listener == listener)
				listeners.remove(registration);
	}

	// The other members, the network and the engine, played by the test

	/**
	 * A member becomes present in a joined room, its nickname null if not known yet. Nothing
	 * happens if it is present already, but a rename.
	 */
	public ChatMember simulateMemberJoined(final RoomName room, String id, String nickname) {
		final ChatMember member;
		synchronized(this) {
			checkRunning();
			Room state = joined(room);
			if(nickname != null || !nicknames.containsKey(id))
				rename(id, nickname);
			member = member(id);
			if(!state.present.contains(id)) {
				state.present.add(0, id);
				queue(new Event() {
					@Override public void give(ChatListener l, long s) {
						l.memberJoined(s, room, member);
					}
				});
			}
		}
		flush();
		return member;
	}

	/**
	 * A present member leaves a joined room; nothing happens if it is not present. One which is
	 * no longer accepted loses its topic in the room.
	 */
	public void simulateMemberLeft(final RoomName room, String id,
			final ChatListener.Departure departure) {
		synchronized(this) {
			checkRunning();
			Room state = joined(room);
			if(!state.present.remove(id))
				return;
			final ChatMember member = member(id);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.memberLeft(s, room, member, departure);
				}
			});
			if(departure == ChatListener.Departure.NOT_ACCEPTED) {
				state.topics.remove(id);
				updateTopic(room, state);
			}
		}
		flush();
	}

	/**
	 * A message of a member is read from the network, at the fake time rounded down to the
	 * minute; it is dropped, and nothing happens, if the member is ignored.
	 */
	public ChatMessage simulateMessage(RoomName room, String id, String text, boolean action) {
		final ChatMessage message;
		synchronized(this) {
			checkRunning();
			Room state = joined(room);
			knowMember(id);
			message = new ChatMessage(nextID++, room, member(id), minute(now), text, action,
				ChatMessage.State.RECEIVED, null);
			if(ignored.contains(id))
				return message;
			state.messages.add(message);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.messageAdded(s, message);
				}
			});
		}
		flush();
		return message;
	}

	/**
	 * One of the user's messages changes state, e.g. is published, also in a room being left or
	 * left. A PUBLISHED message gets its time rounded down to the minute, or the fake time
	 * rounded down if it waited more than 20 min.
	 */
	public ChatMessage simulateMessageState(ChatMessage message, ChatMessage.State state,
			ChatMessage.Failure failure) {
		final ChatMessage updated;
		synchronized(this) {
			checkRunning();
			long time = message.getTime();
			if(state == ChatMessage.State.PUBLISHED)
				time = minute(now - time > MAX_MESSAGE_DELAY ? now : time);
			updated = message.withState(time, state, failure);
			replace(rooms.get(message.getRoom()), updated);
			replace(leaving.get(message.getRoom()), updated);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.messageUpdated(s, updated);
				}
			});
		}
		flush();
		return updated;
	}

	/**
	 * A member sets the topic of a joined room, at the fake time rounded down to the minute. It
	 * is shown, and the listeners hear of it, unless the member is ignored.
	 */
	public void simulateTopic(final RoomName room, String id, String text) {
		synchronized(this) {
			checkRunning();
			Room state = joined(room);
			knowMember(id);
			setLatestTopic(state, new ChatTopic(room, text, member(id), minute(now)));
			updateTopic(room, state);
		}
		flush();
	}

	/** The nickname of a member becomes known or changes, which may rename others too. */
	public void simulateRename(String id, String nickname) {
		synchronized(this) {
			checkRunning();
			rename(id, nickname);
		}
		flush();
	}

	/**
	 * The user's presence in a room changes, e.g. PRESENT once the first edition is out; nothing
	 * happens if it does not change, as in the engine. ABSENT for a room being left means that
	 * the leaving edition is out: if the room was joined again meanwhile, WAITING follows.
	 */
	public void simulateOwnPresence(RoomName room, RoomView.OwnPresence presence) {
		synchronized(this) {
			checkRunning();
			Room left = leaving.get(room);
			Room joined = rooms.get(room);
			if(left != null && presence == RoomView.OwnPresence.ABSENT) {
				leaving.remove(room);
				queuePresence(room, presence);
				if(joined != null) {
					joined.presence = RoomView.OwnPresence.WAITING;
					queuePresence(room, joined.presence);
				}
			} else {
				Room state = joined != null ? joined : left;
				if(state == null)
					throw new IllegalStateException("Not joined: " + room);
				if(state.presence != presence) {
					state.presence = presence;
					queuePresence(room, presence);
				}
			}
			if(presence == RoomView.OwnPresence.PRESENT)
				hasPublished = true;
		}
		flush();
	}

	/** The pending switch completes: the view identity publishes. */
	public void simulateSwitchComplete() {
		synchronized(this) {
			checkRunning();
			if(previous == null)
				throw new IllegalStateException("No switch");
			previous = null;
			publishing = view;
			queueStatus();
		}
		flush();
	}

	/** A problem starts or ends. */
	public void simulateProblem(ChatStatus.Problem problem, boolean present) {
		synchronized(this) {
			checkRunning();
			if(present ? !problems.add(problem) : !problems.remove(problem))
				return;
			queueStatus();
		}
		flush();
	}

	/** The plugin stops: serviceStopping, then every call fails with TERMINATED. */
	public void simulateStop() {
		synchronized(this) {
			checkRunning();
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.serviceStopping(s);
				}
			});
			stopped = true;
		}
		flush();
	}

	/** @return Whether {@link #simulateStop()} was called. */
	public synchronized boolean isStopped() {
		return stopped;
	}

	// Inside

	private void checkRunning() {
		if(stopped)
			throw new IllegalStateException("Stopped");
	}

	private Room joined(RoomName room) {
		Room state = rooms.get(room);
		if(state == null)
			throw new IllegalStateException("Not joined: " + room);
		return state;
	}

	/** @return The room if a message or topic may be sent in it now, or null. */
	private Room sendableRoom(RoomName room) {
		if(view == null || publishing == null || leaving.containsKey(room))
			return null;
		return rooms.get(room);
	}

	private ChatException refusal(RoomName room) {
		if(view == null)
			return new ChatException(ChatException.Kind.NO_ACTIVE_IDENTITY, "none");
		if(publishing == null)
			return new ChatException(ChatException.Kind.SWITCH_PENDING, "switch");
		return new ChatException(ChatException.Kind.NOT_JOINED, room.toString());
	}

	/** The previous identity stops publishing at once, at the start of a switch. */
	private void stopPublishing() {
		for(Map.Entry<RoomName, Room> room : leaving.entrySet()) {
			failQueued(room.getValue(), ChatMessage.Failure.IDENTITY_SWITCHED);
			if(!rooms.containsKey(room.getKey()))
				queuePresence(room.getKey(), RoomView.OwnPresence.ABSENT);
		}
		leaving.clear();
		for(Map.Entry<RoomName, Room> room : rooms.entrySet()) {
			failQueued(room.getValue(), ChatMessage.Failure.IDENTITY_SWITCHED);
			if(room.getValue().presence != RoomView.OwnPresence.WAITING) {
				room.getValue().presence = RoomView.OwnPresence.WAITING;
				queuePresence(room.getKey(), RoomView.OwnPresence.WAITING);
			}
		}
	}

	private void failQueued(Room room, ChatMessage.Failure failure) {
		for(int i = 0; i < room.messages.size(); i++) {
			ChatMessage message = room.messages.get(i);
			if(message.getState() != ChatMessage.State.QUEUED)
				continue;
			final ChatMessage failed = message.withState(message.getTime(),
				ChatMessage.State.FAILED, failure);
			room.messages.set(i, failed);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.messageUpdated(s, failed);
				}
			});
		}
	}

	private static void replace(Room room, ChatMessage message) {
		if(room == null)
			return;
		for(int i = 0; i < room.messages.size(); i++)
			if(room.messages.get(i).getID() == message.getID())
				room.messages.set(i, message);
	}

	private static void setLatestTopic(Room room, ChatTopic topic) {
		String id = topic.getSetBy().getID();
		room.topics.remove(id);
		room.topics.put(id, topic);
	}

	/** Chooses the topic to show again, and queues a topicChanged if it changed. */
	private void updateTopic(final RoomName room, Room state) {
		ChatTopic best = null;
		for(ChatTopic topic : state.topics.values())
			if(!ignored.contains(topic.getSetBy().getID())
					&& (best == null || topic.getTime() >= best.getTime()))
				best = topic;
		if(best == state.shown)
			return;
		state.shown = best;
		queueTopic(room, best);
	}

	private void queueTopic(final RoomName room, ChatTopic topic) {
		final ChatTopic shown = topic == null ? null : new ChatTopic(room, topic.getText(),
			member(topic.getSetBy().getID()), topic.getTime());
		queue(new Event() {
			@Override public void give(ChatListener l, long s) {
				l.topicChanged(s, room, shown);
			}
		});
	}

	private void queuePresence(final RoomName room, final RoomView.OwnPresence presence) {
		queue(new Event() {
			@Override public void give(ChatListener l, long s) {
				l.ownPresenceChanged(s, room, presence);
			}
		});
	}

	/** Queues a statusChanged, whose status is complete at its seq. */
	private ChatStatus queueStatus() {
		final ChatStatus status = status(seq + 1);
		queue(new Event() {
			@Override public void give(ChatListener l, long s) {
				l.statusChanged(s, status);
			}
		});
		return status;
	}

	private void knowMember(String id) {
		if(!nicknames.containsKey(id))
			rename(id, null);
	}

	/** Sets a nickname and queues a memberRenamed for each name which changed. */
	private void rename(String id, String nickname) {
		String oldNickname = nicknames.put(id, nickname);
		for(Map.Entry<String, String> changed : displayNames.put(id, nickname).entrySet()) {
			String other = changed.getKey();
			String oldName = names.put(other, changed.getValue());
			if(oldName == null)
				continue; // New: no rename.
			final ChatMember previousMember = new ChatMember(other,
				other.equals(id) ? oldNickname : nicknames.get(other), oldName);
			final ChatMember renamed = member(other);
			queue(new Event() {
				@Override public void give(ChatListener l, long s) {
					l.memberRenamed(s, previousMember, renamed);
				}
			});
			// As in the engine, the topic which the member set is told again, with its new name.
			for(Map.Entry<RoomName, Room> room : rooms.entrySet()) {
				if(room.getValue().shown != null
						&& room.getValue().shown.getSetBy().getID().equals(other))
					queueTopic(room.getKey(), room.getValue().shown);
			}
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

	private ChatStatus status(long eventSeq) {
		return new ChatStatus(SESSION, eventSeq, view == null ? null : member(view),
			publishing == null ? null : member(publishing),
			previous == null ? null : member(previous), previous == null ? -1 : now + 25 * 60000,
			problems, new ArrayList<RoomName>(rooms.keySet()), ignoredMembers());
	}

	private static long minute(long millis) {
		return millis - Math.floorMod(millis, 60000L);
	}

	/** Gives the event a seq now, under the lock, so that seqs follow the state's changes. */
	private void queue(Event event) {
		pending.add(new Object[] { event, ++seq });
	}

	/**
	 * Gives the queued events to the listeners, outside the fake's lock, one at a time and in
	 * seq order. A call made during a delivery, by a listener or another thread, only queues:
	 * the thread which delivers gives every event until none is left.
	 */
	private void flush() {
		synchronized(deliveryLock) {
			if(delivering)
				return; // A listener called the fake: the loop below gives its events.
			delivering = true;
			try {
				while(true) {
					Object[] event;
					synchronized(this) {
						event = pending.poll();
					}
					if(event == null)
						return;
					long eventSeq = (Long) event[1];
					for(Registration registration : listeners)
						if(eventSeq > registration.after)
							((Event) event[0]).give(registration.listener, eventSeq);
				}
			} finally {
				delivering = false;
			}
		}
	}

	private <T> CompletableFuture<T> terminated() {
		return failed(new ChatException(ChatException.Kind.TERMINATED, "stopped"));
	}

	private static <T> CompletableFuture<T> failed(Throwable t) {
		CompletableFuture<T> future = new CompletableFuture<T>();
		future.completeExceptionally(t);
		return future;
	}
}
