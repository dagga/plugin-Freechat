/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.protocol.RoomName;

/**
 * A message which the user sent, as {@link Publisher#sendMessage(RoomName, String, boolean)}
 * queued it. The {@link PublisherListener} receives the same object when it is published or
 * fails, so the UI can tell its messages apart by identity: this class does not override
 * {@code equals}. Immutable.
 *
 * It has no number yet: the number is taken when the message first goes into an edition, so
 * that a message sent before the counters of the room are known (doc/protocol.md section 4.3,
 * and {@link plugins.Freechat.store.StateStore#hasPublicationRecord(String, String)}) never gets
 * a number which was used already.
 */
public final class OutgoingMessage {

	private final String identity;
	private final RoomName room;
	private final long time;
	private final String text;
	private final boolean action;

	/**
	 * @param identity The ID of the own identity which sends it.
	 * @param time When the user sent it, in milliseconds since 1970-01-01 UTC, unrounded.
	 * @param text A text which follows section 4.4 of the protocol, at most
	 *     {@link plugins.Freechat.protocol.TextRules#MAX_MESSAGE_BYTES}.
	 * @param action True for an IRC {@code /me}.
	 */
	OutgoingMessage(String identity, RoomName room, long time, String text, boolean action) {
		if(identity == null || room == null || text == null)
			throw new NullPointerException();
		this.identity = identity;
		this.room = room;
		this.time = time;
		this.text = text;
		this.action = action;
	}

	/** The ID of the own identity which sends it. */
	public String getIdentity() {
		return identity;
	}

	public RoomName getRoom() {
		return room;
	}

	/** When the user sent it, in milliseconds since 1970-01-01 UTC. The edition publishes it
	 *  rounded down to the minute. */
	public long getTime() {
		return time;
	}

	public String getText() {
		return text;
	}

	/** True for an IRC {@code /me}. */
	public boolean isAction() {
		return action;
	}

	/** Without the text, which the log need not hold. */
	@Override
	public String toString() {
		return "OutgoingMessage[" + room + ", " + time + (action ? ", action" : "") + "]";
	}
}
