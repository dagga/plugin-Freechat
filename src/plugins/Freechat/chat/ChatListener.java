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
 * reflects every event up to N and none after, see their {@code getEventSeq()}: an interface
 * applies to it the events above N. The ChatStatus holds the global state, the joined rooms and
 * the ignored members included, so that roomJoined, roomLeft and ignoreListChanged apply to it
 * as the room events apply to a RoomView.
 *
 * <b>Rooms.</b> For a room, roomJoined comes before any other event of it. After roomLeft, the
 * room may still get messageUpdated (the outcome of the user's last messages, e.g. FAILED with
 * ROOM_LEFT, or PUBLISHED with the leaving edition) and ownPresenceChanged to ABSENT, nothing
 * else of that membership: the service drops the rest. If the user joins the room again while
 * its leaving edition is inserted, ownPresenceChanged to ABSENT, then to WAITING, may follow the
 * new roomJoined, and so may messageUpdated of the earlier messages. An interface ignores a
 * messageUpdated whose message ID it does not know.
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
	 * The name to show of a member changed: its nickname became known or changed, or a member
	 * new to the service, whose ID starts alike, made the service lengthen its ID part, which
	 * never gets shorter during a session. For all rooms, like IRC's NICK. Members of the user's
	 * own identities may be renamed too.
	 */
	void memberRenamed(long seq, ChatMember previous, ChatMember member);

	/** A new message, received or written by the user. Ignored members' messages never come. */
	void messageAdded(long seq, ChatMessage message);

	/**
	 * The state of one of the user's messages changed: same ID, new state. Ignored if the
	 * interface does not know the ID, e.g. of a message of a room left, or sent before the view
	 * which the interface took.
	 */
	void messageUpdated(long seq, ChatMessage message);

	/**
	 * The topic shown in a room changed.
	 *
	 * @param topic The topic shown now: the latest set by a member who is not ignored and still
	 *     accepted; null if none. Ignoring a member may bring back an earlier topic of another,
	 *     and unignoring it its own.
	 */
	void topicChanged(long seq, RoomName room, ChatTopic topic);

	/** The user joined a room, from any interface. */
	void roomJoined(long seq, RoomName room);

	/** The user left a room, from any interface. */
	void roomLeft(long seq, RoomName room);

	/**
	 * Whether the user's own identity is present in a room changed: WAITING after a join and at
	 * the start of a switch, PRESENT once an edition is out, ABSENT after a part.
	 */
	void ownPresenceChanged(long seq, RoomName room, RoomView.OwnPresence presence);

	/**
	 * The identities, the pending switch or the problems changed; not sent for a change of the
	 * joined rooms or of the ignored members, which have their own events. The status is
	 * complete all the same: its {@link ChatStatus#getEventSeq()} is this event's seq.
	 */
	void statusChanged(long seq, ChatStatus status);

	/**
	 * The user ignored or stopped ignoring a member, from any interface. The service keeps the
	 * messages received before a member was ignored, and its RoomViews filter them by the
	 * current ignore list, so that unignoring a member shows them again: an interface takes its
	 * RoomViews again after this event, rather than hiding or showing messages itself. The
	 * topics which change come as topicChanged.
	 *
	 * @param ignored All the members ignored now.
	 */
	void ignoreListChanged(long seq, Set<ChatMember> ignored);

	/**
	 * The service is stopping: no event follows, and every pending future fails with
	 * TERMINATED. An interface which still listens then closes, as the IRC server closes its
	 * connections. When the plugin stops, it removes its interfaces before the service, so they
	 * may not get this event.
	 */
	void serviceStopping(long seq);
}
