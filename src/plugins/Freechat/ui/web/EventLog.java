/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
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
 * It is a {@link ChatListener}, called on the service's event thread: each event only adds a
 * notice under the lock, and returns. The pages read the notices from fred's threads.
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

	/** The clock of the node, in ms since 1970: replaced by the tests. */
	interface Clock {
		long now();
	}

	private final Clock clock;
	private final Map<RoomName, Deque<Notice>> rooms = new HashMap<RoomName, Deque<Notice>>();
	private final Deque<Notice> statusWindow = new ArrayDeque<Notice>();
	private long lastSeq = 0;
	/** The time of the latest topic shown per room, to tell an earlier topic shown again. */
	private final Map<RoomName, Long> topicTimes = new HashMap<RoomName, Long>();
	/**
	 * The seq of the last ignoreListChanged, or of the topicChanged which followed it without
	 * another event between: the topics which an ignore brings back.
	 */
	private long ignoreSeq = -1;

	EventLog(Clock clock) {
		this.clock = clock;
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
		lastSeq = Math.max(lastSeq, seq);
		add(room, new Notice(seq, false, clock.now(), type, member, departure, presence, text));
	}

	private synchronized void seen(long seq) {
		lastSeq = Math.max(lastSeq, seq);
	}

	@Override public synchronized void memberJoined(long seq, RoomName room, ChatMember member) {
		add(seq, room, Notice.Type.JOINED, member, null, null, null);
	}

	@Override public synchronized void memberLeft(long seq, RoomName room, ChatMember member,
			Departure departure) {
		add(seq, room, Notice.Type.LEFT, member, departure, null, null);
	}

	@Override public void memberRenamed(long seq, ChatMember previous, ChatMember member) {
		seen(seq);
	}

	@Override public void messageAdded(long seq, ChatMessage message) {
		seen(seq);
	}

	@Override public void messageUpdated(long seq, ChatMessage message) {
		seen(seq);
	}

	/**
	 * A topic set by a member says so. A topic shown again, because the user ignored or
	 * unignored a member, or one is no longer accepted, only says what the topic is now: its
	 * member did not change it now. It is told by an event which follows ignoreListChanged, or
	 * by a topic older than the one shown.
	 */
	@Override public synchronized void topicChanged(long seq, RoomName room, ChatTopic topic) {
		boolean afterIgnore = ignoreSeq >= 0 && seq == ignoreSeq + 1;
		if(afterIgnore)
			ignoreSeq = seq;
		Long shown = topicTimes.get(room);
		if(topic == null) {
			topicTimes.remove(room);
			add(seq, room, Notice.Type.TOPIC_NOW, null, null, null, null);
			return;
		}
		topicTimes.put(room, topic.getTime());
		boolean older = shown != null && topic.getTime() < shown;
		add(seq, room, afterIgnore || older ? Notice.Type.TOPIC_NOW : Notice.Type.TOPIC,
			topic.getSetBy(), null, null, topic.getText());
	}

	/** A room joined again starts with an empty log, as its messages do. */
	@Override public synchronized void roomJoined(long seq, RoomName room) {
		seen(seq);
		rooms.put(room, new ArrayDeque<Notice>());
		topicTimes.remove(room);
	}

	@Override public synchronized void roomLeft(long seq, RoomName room) {
		seen(seq);
		rooms.remove(room);
		topicTimes.remove(room);
	}

	@Override public synchronized void ownPresenceChanged(long seq, RoomName room,
			RoomView.OwnPresence presence) {
		// After the room was left, only the presence ABSENT may come: there is no log to show it.
		if(rooms.containsKey(room) || presence != RoomView.OwnPresence.ABSENT)
			add(seq, room, Notice.Type.PRESENCE, null, null, presence, null);
		else
			seen(seq);
	}

	@Override public void statusChanged(long seq, ChatStatus status) {
		seen(seq);
	}

	@Override public synchronized void ignoreListChanged(long seq, Set<ChatMember> ignored) {
		seen(seq);
		ignoreSeq = seq;
	}

	@Override public void serviceStopping(long seq) {
		seen(seq);
	}
}
