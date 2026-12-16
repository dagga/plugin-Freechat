/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.Collections;
import java.util.List;

import plugins.Freechat.protocol.RoomName;

/**
 * What a user interface shows of a joined room when it opens it: an immutable snapshot. The
 * events which the {@link ChatListener} gets afterwards apply to it in order: an interface which
 * takes the snapshot, then applies the events with a message ID above {@link #getLastMessageID()},
 * misses nothing and shows nothing twice.
 */
public final class RoomView {

	/** Whether the user's own identity is present in the room, as other members see it. */
	public enum OwnPresence {
		/** Not present: no identity active, or the room is being left. */
		ABSENT,
		/** Joined, but the identity may not publish yet: start-up delay, or identity switch. */
		WAITING,
		/** Present: its editions are being published. */
		PRESENT
	}

	private final RoomName room;
	private final OwnPresence ownPresence;
	private final List<ChatMember> members;
	private final List<ChatMessage> messages;
	private final ChatTopic topic;
	private final long lastMessageID;

	/**
	 * @param members The members present, the user's own identity not included, latest arrival
	 *     first.
	 * @param messages The last messages, in the order to show them, the user's own included.
	 * @param topic Null if no member set one.
	 * @param lastMessageID The highest message ID which the service had given when it took the
	 *     snapshot, or -1.
	 */
	public RoomView(RoomName room, OwnPresence ownPresence, List<ChatMember> members,
			List<ChatMessage> messages, ChatTopic topic, long lastMessageID) {
		if(room == null || ownPresence == null || members == null || messages == null)
			throw new NullPointerException();
		this.room = room;
		this.ownPresence = ownPresence;
		this.members = Collections.unmodifiableList(members);
		this.messages = Collections.unmodifiableList(messages);
		this.topic = topic;
		this.lastMessageID = lastMessageID;
	}

	public RoomName getRoom() {
		return room;
	}

	public OwnPresence getOwnPresence() {
		return ownPresence;
	}

	/** @return The members present, without the user's own identity, latest arrival first. */
	public List<ChatMember> getMembers() {
		return members;
	}

	/** @return The last messages, in display order. */
	public List<ChatMessage> getMessages() {
		return messages;
	}

	/** @return The topic, or null if no member set one. */
	public ChatTopic getTopic() {
		return topic;
	}

	/** @return The highest message ID given when the snapshot was taken, or -1. */
	public long getLastMessageID() {
		return lastMessageID;
	}
}
