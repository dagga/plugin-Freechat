/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import plugins.Freechat.protocol.RoomName;

/**
 * What happens in the joined rooms, for the user interfaces, which can push it: the web page and
 * the IRC server.
 *
 * Every method is called on the thread of the room engine, one event at a time, in the order of
 * the events. A listener must return quickly and must not wait for a future of the
 * {@link ChatService}, which would wait for the engine itself: it copies the event to its own
 * queue or thread. What it throws is logged and ignored.
 */
public interface ChatListener {

	/** Why a member left a room. */
	enum Departure {
		/** The member left the room. */
		LEFT,
		/** Nothing was read from the member for 25 min. */
		TIMED_OUT,
		/** The member is no longer accepted by the active identity's Web of Trust. */
		NOT_ACCEPTED
	}

	/** A member became present in a room. */
	void memberJoined(RoomName room, ChatMember member);

	/** A member is no longer present in a room. */
	void memberLeft(RoomName room, ChatMember member, Departure departure);

	/**
	 * The nickname of a member became known or changed. Interfaces which show members by
	 * {@link ChatMember#getDisplayName()} rename it, for example an IRC NICK.
	 */
	void memberRenamed(ChatMember previous, ChatMember member);

	/** A new message: received, or written by the user. Ignored members' messages never come. */
	void messageAdded(ChatMessage message);

	/** The state of one of the user's messages changed: same ID, new state. */
	void messageUpdated(ChatMessage message);

	/** The topic of a room changed. Null if it is no longer known, after an identity switch. */
	void topicChanged(RoomName room, ChatTopic topic);

	/** The user joined a room, from any interface. */
	void roomJoined(RoomName room);

	/** The user left a room, from any interface. */
	void roomLeft(RoomName room);

	/** Whether the user's own identity is present in a room changed. */
	void ownPresenceChanged(RoomName room, RoomView.OwnPresence presence);

	/** The active identity, a pending switch or the problems changed. */
	void statusChanged(ChatStatus status);
}
