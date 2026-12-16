/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.protocol.RoomName;

/**
 * What {@link RoomReader} tells the user interface. Every method is called on the thread of the
 * {@link EngineExecutor}, in the order of the events: it must return quickly, and must not wait
 * for the engine. What it throws is logged and ignored.
 *
 * Events are only about the other members: the own identity is never read. The events of a room
 * stop when the user leaves it, without a {@link #memberLeft} for each member.
 */
public interface ReaderListener {

	/** Why a member is no longer present. */
	enum Departure {
		/** Its edition said {@code Presence=leaving}: an IRC PART. */
		LEAVING,
		/** No edition of it arrived for {@link RoomReader#MEMBER_EXPIRY}: an IRC QUIT. */
		EXPIRED,
		/** The view identity no longer accepts it (Score below 0, or no context Freechat), or
		 *  the view identity changed: the room is read again from nothing. */
		NOT_ACCEPTED
	}

	/** A problem which keeps the node from reading the rooms, worth showing to the user. */
	enum Problem {
		/** WoT does not give the list of members: not loaded, busy or failing. Nothing can be
		 *  read until it does. */
		WOT_UNAVAILABLE,
		/** The last {@link RoomReader#NETWORK_FAILURE_THRESHOLD} requests failed without an
		 *  answer from the network, for example "route not found": the node has too few
		 *  peers. */
		NETWORK_UNREACHABLE
	}

	/** A member became present: an edition of it with {@code Presence=here} arrived. Called
	 *  before the messages of that edition. */
	void memberJoined(RoomName room, String identityID);

	/** A member is no longer present. Called after the messages of its last edition. */
	void memberLeft(RoomName room, String identityID, Departure departure);

	/**
	 * A new message, called once per message, in the order of reception: a message may come
	 * after one with a later time. Never called for an ignored member, a repeated message, or a
	 * message more than {@link RoomReader#MAX_AGE} old when received.
	 */
	void messageReceived(IncomingMessage message);

	/** The topic of the room changed. @param topic Null if no member sets one any more. */
	void topicChanged(RoomName room, IncomingTopic topic);

	/** A problem started. Called once until {@link #problemEnded(Problem)}. */
	void problemStarted(Problem problem, String detail);

	/** A problem started earlier is over. */
	void problemEnded(Problem problem);
}
