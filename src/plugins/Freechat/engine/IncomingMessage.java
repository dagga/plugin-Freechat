/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.RoomName;

/**
 * A message of another member, received in a room and shown to the user. Immutable.
 *
 * Messages are shown by their {@link #getTime()}, then in the order of reception within the same
 * minute (doc/protocol.md section 6): {@link #getSequence()} gives that order.
 */
public final class IncomingMessage {

	private final RoomName room;
	private final String author;
	private final Message message;
	private final long receivedTime;
	private final long sequence;

	/**
	 * @param author The identity ID of the member who sent it.
	 * @param receivedTime When the node received it, in ms since 1970, by its clock.
	 * @param sequence Grows with each message and topic which the reader receives.
	 */
	IncomingMessage(RoomName room, String author, Message message, long receivedTime,
			long sequence) {
		this.room = room;
		this.author = author;
		this.message = message;
		this.receivedTime = receivedTime;
		this.sequence = sequence;
	}

	public RoomName getRoom() {
		return room;
	}

	/** The identity ID of the member who sent it. */
	public String getAuthor() {
		return author;
	}

	/** Its number for its author in the room, see doc/protocol.md section 4.3. */
	public long getNumber() {
		return message.getNumber();
	}

	/** When the author sent it, in seconds since 1970-01-01 UTC, a multiple of 60. */
	public long getTime() {
		return message.getTime();
	}

	/** The text, which follows section 4.4: no control character. May be empty. */
	public String getText() {
		return message.getText();
	}

	/** True for an IRC {@code /me}. */
	public boolean isAction() {
		return message.isAction();
	}

	/** When the node received it, in ms since 1970-01-01 UTC, by the clock of the node. */
	public long getReceivedTime() {
		return receivedTime;
	}

	/** The order of reception: greater for a message received later. */
	public long getSequence() {
		return sequence;
	}

	/** Whether this message is shown before the other one: by time, then by reception. */
	boolean isBefore(IncomingMessage other) {
		return getTime() < other.getTime()
			|| (getTime() == other.getTime() && sequence < other.sequence);
	}

	@Override
	public String toString() {
		return "Message " + getNumber() + " of " + author + " in #" + room + " at " + getTime();
	}
}
