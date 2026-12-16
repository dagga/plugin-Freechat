/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import plugins.Freechat.protocol.RoomName;

/**
 * What a user interface shows of a joined room when it opens it: an immutable snapshot, taken at
 * event {@link #getEventSeq()}. An interface which buffers the events from
 * {@link ChatService#addListener}, takes the snapshot, then applies the events whose seq is above
 * the snapshot's, misses nothing and applies nothing twice.
 */
public final class RoomView {

	/** Whether the user's own identity is present in the room, as other members see it. */
	public enum OwnPresence {
		/** Not present: no identity may publish, or the leaving edition was published. */
		ABSENT,
		/**
		 * Joined, but not published yet: the delay after the node started, an identity switch, or
		 * the first insert still running.
		 */
		WAITING,
		/** Present: its editions are being published, including while the room is being left. */
		PRESENT
	}

	/** About how many messages a view holds at most: older ones are not kept, nor paged. */
	public static final int MAX_MESSAGES = 200;

	private final long session;
	private final long eventSeq;
	private final RoomName room;
	private final OwnPresence ownPresence;
	private final List<ChatMember> members;
	private final List<ChatMessage> messages;
	private final ChatTopic topic;

	/**
	 * @param session The {@link ChatStatus#getSession()} of the service which took it.
	 * @param eventSeq The seq of the last event given before the snapshot was taken, or 0.
	 * @param members The members present, the user's own identities not included, latest
	 *     arrival first. Copied.
	 * @param messages The last messages, the user's own included, in
	 *     {@link ChatMessage#DISPLAY_ORDER}. Copied.
	 * @param topic Null if no member which is shown set one.
	 */
	public RoomView(long session, long eventSeq, RoomName room, OwnPresence ownPresence,
			List<ChatMember> members, List<ChatMessage> messages, ChatTopic topic) {
		if(room == null || ownPresence == null)
			throw new NullPointerException();
		this.session = session;
		this.eventSeq = eventSeq;
		this.room = room;
		this.ownPresence = ownPresence;
		this.members = copy(members);
		this.messages = copy(messages);
		this.topic = topic;
	}

	static <T> List<T> copy(List<T> list) {
		List<T> copy = new ArrayList<T>(list);
		if(copy.contains(null))
			throw new NullPointerException("Null element");
		return Collections.unmodifiableList(copy);
	}

	public long getSession() {
		return session;
	}

	/** @return The seq of the last event before the snapshot: apply only events above it. */
	public long getEventSeq() {
		return eventSeq;
	}

	public RoomName getRoom() {
		return room;
	}

	public OwnPresence getOwnPresence() {
		return ownPresence;
	}

	/** @return The members present, without the user's own identities, latest arrival first. */
	public List<ChatMember> getMembers() {
		return members;
	}

	/** @return The last messages, at most about {@link #MAX_MESSAGES}, in display order. */
	public List<ChatMessage> getMessages() {
		return messages;
	}

	/** @return The topic, or null if no member which is shown set one. */
	public ChatTopic getTopic() {
		return topic;
	}
}
