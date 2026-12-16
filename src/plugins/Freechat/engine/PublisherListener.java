/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.protocol.RoomName;

/**
 * What the UI learns from {@link Publisher}: the fate of the messages which the user sent, and
 * whether the own identity is visible in each room.
 *
 * Every method is called on the engine's thread, and must return quickly. It may call the
 * methods of the publisher. An exception which it throws is logged and ignored.
 */
public interface PublisherListener {

	/** The presence of the own identity in a room, as the other members can see it. */
	enum OwnPresence {
		/** The user is not in the room, or left it. */
		ABSENT,
		/**
		 * The user is in the room, but no edition with {@code Presence=here} was inserted yet
		 * by the identity which publishes now: the delay at startup, a pending switch of
		 * identity, the check of the counters, or the first insert, run.
		 */
		WAITING,
		/** An edition with {@code Presence=here} was inserted since the node started or the
		 *  identity became the one which publishes. */
		PRESENT
	}

	/** Why a message was dropped without being published. */
	enum FailureReason {
		/** The insert of its edition failed in a way which retrying cannot help, see
		 *  {@link plugins.Freechat.transport.TransportFailure.Kind#FATAL}. */
		INSERT_FAILED,
		/** The user switched to another own identity before it was published: the previous
		 *  identity stops publishing at once (doc/protocol.md section 7.2). */
		IDENTITY_SWITCHED,
		/** The user left the room before it was published, and nothing was published in the
		 *  room since the node started (doc/protocol.md section 5). */
		ROOM_LEFT
	}

	/** The message was queued, and will be published in the next edition of its room. */
	void messageQueued(OutgoingMessage message);

	/**
	 * An edition which holds the message for the first time was inserted.
	 *
	 * @param number The number which the message got in the room (protocol, section 4.3).
	 * @param timeMillis When the insert succeeded, in milliseconds since 1970-01-01 UTC.
	 */
	void messagePublished(OutgoingMessage message, long number, long timeMillis);

	/** The message is dropped: it will never be published. */
	void messageFailed(OutgoingMessage message, FailureReason reason);

	/** The presence of the own identity in the room changed. */
	void ownPresenceChanged(RoomName room, OwnPresence presence);
}
