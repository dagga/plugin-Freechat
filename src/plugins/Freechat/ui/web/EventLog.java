/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.ChatTopic;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

/**
 * The lines of the logs of the rooms which are not messages, as an IRC client shows them: the
 * members who joined and left, the topic changes, the user's own presence, and the answers to
 * the commands the user typed. The service keeps the messages, not these: the web interface
 * keeps them in memory, from the time it starts, at most {@link #MAX_NOTICES} per room.
 *
 * It also keeps, per room, the last {@link #MAX_ENTRIES} events which change its log, with their
 * seqs, for the live updates of the room page: {@link #getUpdates(RoomName, long, long)}, and
 * the renames of members, which change the names shown in every room.
 *
 * It is a {@link ChatListener}, called on the service's event thread: each event only adds to
 * the lists under the lock, and returns. The pages read them from fred's threads.
 *
 * Notices which are not about a room, such as the answer to a join on the room list, go to the
 * status window, {@code null}, like the first window of an IRC client.
 */
final class EventLog implements ChatListener {

	/** The most notices kept per room. */
	static final int MAX_NOTICES = 200;
	/**
	 * How long the status window shows a notice, in ms: it answers a form, and an old answer
	 * would be taken for the answer of a new one.
	 */
	static final long STATUS_NOTICE_MILLIS = 60 * 60 * 1000;

	/** The most entries kept per room for the live updates. */
	static final int MAX_ENTRIES = 300;

	/**
	 * An event which changes the log of a room: a message added or updated, or a notice; or a
	 * member renamed, whose name changes wherever it is shown.
	 */
	static final class Entry {
		final long seq;
		/** The message added or updated, or null. */
		final ChatMessage message;
		/** Whether the message was updated, rather than added. */
		final boolean update;
		/** The notice, or null. */
		final Notice notice;
		/** The member renamed, with its new name, or null. */
		final ChatMember renamed;

		Entry(long seq, ChatMessage message, boolean update, Notice notice) {
			this(seq, message, update, notice, null);
		}

		Entry(long seq, ChatMessage message, boolean update, Notice notice, ChatMember renamed) {
			this.seq = seq;
			this.message = message;
			this.update = update;
			this.notice = notice;
			this.renamed = renamed;
		}
	}

	/** What the room page must change since a seq: see {@link EventLog#getUpdates}. */
	static final class Updates {
		/** Whether the page must reload: what happened cannot be applied to it. */
		final boolean reload;
		/** The seq up to which the page is up to date, once it applied the entries. */
		final long seq;
		/** The entries after the seq asked, oldest first. */
		final List<Entry> entries;

		Updates(boolean reload, long seq, List<Entry> entries) {
			this.reload = reload;
			this.seq = seq;
			this.entries = entries;
		}
	}

	/**
	 * How much earlier than the join a topic must have been set to be told as an earlier one, in
	 * ms: its time is rounded to the minute, by the clock of another node.
	 */
	static final long TOPIC_AGE_MILLIS = 5 * 60 * 1000;

	/** The clock of the node, in ms since 1970: replaced by the tests. */
	interface Clock {
		long now();
	}

	private final Clock clock;
	private final Map<RoomName, Deque<Notice>> rooms = new HashMap<RoomName, Deque<Notice>>();
	private final Deque<Notice> statusWindow = new ArrayDeque<Notice>();
	private long lastSeq = 0;
	private final Map<RoomName, Deque<Entry>> entries = new HashMap<RoomName, Deque<Entry>>();
	/** The renames, for every room, at most {@link #MAX_ENTRIES}. */
	private final Deque<Entry> renames = new ArrayDeque<Entry>();
	/** The highest seq of a rename dropped. */
	private long renameResetSeq = 0;
	/**
	 * The rooms left, and not joined again: a message updated after the part, such as one which
	 * failed with ROOM_LEFT, has no page to go to.
	 */
	private final Set<RoomName> left = new HashSet<RoomName>();
	/** Per room, the highest seq of an entry dropped, or of the last join or part. */
	private final Map<RoomName, Long> resetSeqs = new HashMap<RoomName, Long>();
	/** The seq before the first event heard, or -1 before it: earlier events were missed. */
	private long startSeq = -1;
	/**
	 * The seq of the last event after which every page must reload: the ignore list, the status,
	 * which the box at the top of the page shows, or the joined rooms, which it lists.
	 */
	private long reloadSeq = 0;
	/** The latest topic shown per room, to tell an earlier topic shown again. */
	private final Map<RoomName, ChatTopic> topics = new HashMap<RoomName, ChatTopic>();
	/** When this log started, in ms since 1970. */
	private final long startTime;
	/** When each room was joined, in ms since 1970, if it was after {@link #startTime}. */
	private final Map<RoomName, Long> joinTimes = new HashMap<RoomName, Long>();
	/**
	 * The seq of the last ignoreListChanged, or of the topicChanged which followed it without
	 * another event between: the topics which an ignore brings back.
	 */
	private long ignoreSeq = -1;

	EventLog(Clock clock) {
		this.clock = clock;
		this.startTime = clock.now();
	}

	/** @return The notices of a room, or of the status window for null, oldest first. */
	synchronized List<Notice> getNotices(RoomName room) {
		if(room == null) {
			long oldest = clock.now() - STATUS_NOTICE_MILLIS;
			while(!statusWindow.isEmpty() && statusWindow.peekFirst().getTime() < oldest)
				statusWindow.removeFirst();
		}
		Deque<Notice> notices = room != null ? rooms.get(room) : statusWindow;
		return notices != null ? new ArrayList<Notice>(notices) : new ArrayList<Notice>();
	}

	/**
	 * @param after The seq of the events which the page shows: that of its view, or of its last
	 *     update.
	 * @param serviceSeq The seq of the last event of the service, from a status taken now: if
	 *     this log heard no event yet, but the service had some after the page's seq, they
	 *     happened before this log listened.
	 * @return What changed in the log of the room after that seq, oldest first, the renames
	 *     included, or that the page must reload: events were dropped or missed, the room was
	 *     left or joined again, or an event changes what the whole page shows, such as the
	 *     ignore list.
	 */
	synchronized Updates getUpdates(RoomName room, long after, long serviceSeq) {
		Long reset = resetSeqs.get(room);
		boolean missed = startSeq >= 0 ? after < startSeq : serviceSeq > after;
		if(missed || reloadSeq > after || (reset != null && reset > after)
				|| renameResetSeq > after)
			return new Updates(true, lastSeq, new ArrayList<Entry>());
		List<Entry> result = new ArrayList<Entry>();
		Deque<Entry> list = entries.get(room);
		if(list != null) {
			for(Entry entry : list) {
				if(entry.seq > after)
					result.add(entry);
			}
		}
		for(Entry entry : renames) {
			if(entry.seq > after)
				result.add(entry);
		}
		Collections.sort(result, new Comparator<Entry>() {
			@Override public int compare(Entry a, Entry b) {
				return Long.compare(a.seq, b.seq);
			}
		});
		return new Updates(false, Math.max(after, lastSeq), result);
	}

	private void addEntry(RoomName room, Entry entry) {
		if(left.contains(room))
			return;
		Deque<Entry> list = entries.get(room);
		if(list == null)
			entries.put(room, list = new ArrayDeque<Entry>());
		list.addLast(entry);
		while(list.size() > MAX_ENTRIES)
			reset(room, list.removeFirst().seq);
	}

	private void reset(RoomName room, long seq) {
		Long previous = resetSeqs.get(room);
		resetSeqs.put(room, previous != null ? Math.max(previous, seq) : seq);
	}

	/** Shows information for the user in a room, or in the status window for null. */
	synchronized void addInfo(RoomName room, String text) {
		addLocal(room, Notice.Type.INFO, text);
	}

	/** Shows an error for the user in a room, or in the status window for null. */
	synchronized void addError(RoomName room, String text) {
		addLocal(room, Notice.Type.ERROR, text);
	}

	private void addLocal(RoomName room, Notice.Type type, String text) {
		add(room, new Notice(lastSeq, true, clock.now(), type, null, null, null, text));
	}

	private void add(RoomName room, Notice notice) {
		Deque<Notice> notices = statusWindow;
		if(room != null) {
			notices = rooms.get(room);
			if(notices == null)
				rooms.put(room, notices = new ArrayDeque<Notice>());
		}
		notices.addLast(notice);
		while(notices.size() > MAX_NOTICES)
			notices.removeFirst();
	}

	private void add(long seq, RoomName room, Notice.Type type, ChatMember member,
			Departure departure, RoomView.OwnPresence presence, String text) {
		seen(seq);
		Notice notice = new Notice(seq, false, clock.now(), type, member, departure, presence,
			text);
		add(room, notice);
		addEntry(room, new Entry(seq, null, false, notice));
	}

	private synchronized void seen(long seq) {
		if(startSeq < 0)
			startSeq = seq - 1;
		lastSeq = Math.max(lastSeq, seq);
	}

	@Override public synchronized void memberJoined(long seq, RoomName room, ChatMember member) {
		add(seq, room, Notice.Type.JOINED, member, null, null, null);
	}

	@Override public synchronized void memberLeft(long seq, RoomName room, ChatMember member,
			Departure departure) {
		add(seq, room, Notice.Type.LEFT, member, departure, null, null);
	}

	/** The notices kept name the member as it is named now, as the messages do. */
	@Override public synchronized void memberRenamed(long seq, ChatMember previous,
			ChatMember member) {
		seen(seq);
		renames.addLast(new Entry(seq, null, false, null, member));
		while(renames.size() > MAX_ENTRIES)
			renameResetSeq = renames.removeFirst().seq;
		for(Map.Entry<RoomName, Deque<Notice>> room : rooms.entrySet()) {
			Deque<Notice> notices = new ArrayDeque<Notice>();
			for(Notice notice : room.getValue())
				notices.addLast(member.equals(notice.getMember()) ? notice.withMember(member)
					: notice);
			room.setValue(notices);
		}
	}

	@Override public synchronized void messageAdded(long seq, ChatMessage message) {
		seen(seq);
		addEntry(message.getRoom(), new Entry(seq, message, false, null));
	}

	@Override public synchronized void messageUpdated(long seq, ChatMessage message) {
		seen(seq);
		addEntry(message.getRoom(), new Entry(seq, message, true, null));
	}

	/**
	 * A topic set by a member says so. A topic shown again, because the user ignored or
	 * unignored a member, or one is no longer accepted, only says what the topic is now: its
	 * member did not change it now. It is told by an event which follows ignoreListChanged, or
	 * by a topic older than the one shown. The same goes for a topic set before the user joined
	 * the room. The service also tells the topic shown again when its member is renamed: there
	 * is nothing to say then.
	 */
	@Override public synchronized void topicChanged(long seq, RoomName room, ChatTopic topic) {
		boolean afterIgnore = ignoreSeq >= 0 && seq == ignoreSeq + 1;
		if(afterIgnore)
			ignoreSeq = seq;
		ChatTopic shown = topics.get(room);
		if(topic == null) {
			topics.remove(room);
			add(seq, room, Notice.Type.TOPIC_NOW, null, null, null, null);
			return;
		}
		topics.put(room, topic);
		if(topic.equals(shown)) {
			seen(seq);
			return;
		}
		Long joined = joinTimes.get(room);
		boolean older = shown != null && topic.getTime() < shown.getTime()
			|| topic.getTime() < (joined != null ? joined : startTime) - TOPIC_AGE_MILLIS;
		add(seq, room, afterIgnore || older ? Notice.Type.TOPIC_NOW : Notice.Type.TOPIC,
			topic.getSetBy(), null, null, topic.getText());
	}

	/** A room joined again starts with an empty log, as its messages do. */
	@Override public synchronized void roomJoined(long seq, RoomName room) {
		seen(seq);
		rooms.put(room, new ArrayDeque<Notice>());
		entries.remove(room);
		left.remove(room);
		reset(room, seq);
		reloadSeq = seq; // Every page lists the joined rooms.
		topics.remove(room);
		joinTimes.put(room, clock.now());
	}

	@Override public synchronized void roomLeft(long seq, RoomName room) {
		seen(seq);
		rooms.remove(room);
		entries.remove(room);
		left.add(room);
		reset(room, seq);
		reloadSeq = seq;
		topics.remove(room);
		joinTimes.remove(room);
	}

	@Override public synchronized void ownPresenceChanged(long seq, RoomName room,
			RoomView.OwnPresence presence) {
		// After the room was left, only the presence ABSENT may come: there is no log to show it.
		if(rooms.containsKey(room) || presence != RoomView.OwnPresence.ABSENT)
			add(seq, room, Notice.Type.PRESENCE, null, null, presence, null);
		else
			seen(seq);
	}

	/** The box at the top of the page shows the status: the page reloads. */
	@Override public synchronized void statusChanged(long seq, ChatStatus status) {
		seen(seq);
		reloadSeq = seq;
	}

	/** The messages of the ignored members must be hidden, those of others shown again. */
	@Override public synchronized void ignoreListChanged(long seq, Set<ChatMember> ignored) {
		seen(seq);
		reloadSeq = seq;
		ignoreSeq = seq;
	}

	@Override public synchronized void serviceStopping(long seq) {
		seen(seq);
		reloadSeq = seq;
	}
}
