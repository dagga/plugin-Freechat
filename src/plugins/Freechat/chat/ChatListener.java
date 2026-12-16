/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.Set;

import plugins.Freechat.protocol.RoomName;

/**
 * What happens, for the user interfaces, which can push it: the web pages and the IRC server.
 *
 * <b>Order.</b> Every event has a seq, growing by one from 1 in the order of the events, for all
 * rooms together. A {@link RoomView} or a {@link ChatStatus} taken when the last event had seq N
 * reflects every event up to N and none after: an interface applies to it the events above N.
 * For a room, roomJoined comes before any other event of it. After roomLeft, the room may still
 * get messageUpdated (the outcome of the user's last messages, e.g. FAILED with ROOM_LEFT, or
 * PUBLISHED with the leaving edition) and ownPresenceChanged to ABSENT, nothing else.
 *
 * <b>Threads.</b> Every method is called on the service's event thread, one event at a time,
 * never on the engine's thread. A listener returns quickly. It may call the service, whose
 * calls are queued and never run within the event, but must not wait for a future of the service
 * there: the future completes on the same thread. What it throws is logged and ignored.
 */
public interface ChatListener {

	/** Why a member left a room. */
	enum Departure {
		/** The member left the room. */
		LEFT,
		/** Nothing was read from the member for 25 min: for this room only. */
		TIMED_OUT,
		/** The member is no longer accepted by the view identity's Web of Trust. */
		NOT_ACCEPTED
	}

	/**
	 * A member became present in a room. Its nickname may still be unknown, null: a
	 * memberRenamed follows once the Web of Trust tells it.
	 */
	void memberJoined(long seq, RoomName room, ChatMember member);

	/** A member is no longer present in a room. */
	void memberLeft(long seq, RoomName room, ChatMember member, Departure departure);

	/**
	 * The name to show of a member changed: its nickname became known or changed, or another
	 * member with a similar name made the service lengthen its ID part. For all rooms, like IRC's
	 * NICK. Members of the user's own identities may be renamed too.
	 */
	void memberRenamed(long seq, ChatMember previous, ChatMember member);

	/** A new message, received or written by the user. Ignored members' messages never come. */
	void messageAdded(long seq, ChatMessage message);

	/** The state of one of the user's messages changed: same ID, new state. */
	void messageUpdated(long seq, ChatMessage message);

	/**
	 * The topic of a room changed. Null if no topic is shown any more: its member was ignored,
	 * is no longer accepted, or the view identity changed.
	 */
	void topicChanged(long seq, RoomName room, ChatTopic topic);

	/** The user joined a room, from any interface. */
	void roomJoined(long seq, RoomName room);

	/** The user left a room, from any interface. */
	void roomLeft(long seq, RoomName room);

	/** Whether the user's own identity is present in a room changed. */
	void ownPresenceChanged(long seq, RoomName room, RoomView.OwnPresence presence);

	/** The identities, the pending switch or the problems changed. */
	void statusChanged(long seq, ChatStatus status);

	/**
	 * The user ignored or stopped ignoring a member, from any interface. Messages already shown
	 * of a newly ignored member should be hidden; those of a member no longer ignored are not
	 * given again: the service never kept them.
	 */
	void ignoreListChanged(long seq, Set<ChatMember> ignored);

	/**
	 * The plugin is stopping: no event follows, and every pending future fails with TERMINATED.
	 * The IRC server closes its connections.
	 */
	void serviceStopping(long seq);
}
