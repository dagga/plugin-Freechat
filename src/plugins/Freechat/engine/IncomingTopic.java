/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.Topic;

/**
 * The topic of a room, as a member set it. Immutable. The topic of a room is the one with the
 * latest {@link #getTime()}, then the one first received last (doc/protocol.md section 6). It
 * carries no authority.
 */
public final class IncomingTopic {

	private final RoomName room;
	private final String author;
	private final Topic topic;
	private final long sequence;
	private final boolean timeUnknown;

	/** @param timeUnknown See {@link #isTimeUnknown()}. */
	IncomingTopic(RoomName room, String author, Topic topic, long sequence,
			boolean timeUnknown) {
		this.room = room;
		this.author = author;
		this.topic = topic;
		this.sequence = sequence;
		this.timeUnknown = timeUnknown;
	}

	public RoomName getRoom() {
		return room;
	}

	/** The identity ID of the member who set it. */
	public String getAuthor() {
		return author;
	}

	/** The text, empty if the member cleared the topic. */
	public String getText() {
		return topic.getText();
	}

	/** When the member set it, in seconds since 1970-01-01 UTC, a multiple of 60. */
	public long getTime() {
		return topic.getTime();
	}

	Topic getTopic() {
		return topic;
	}

	/** The order of its first reception, as {@link IncomingMessage#getSequence()}. */
	public long getSequence() {
		return sequence;
	}

	/**
	 * Whether nobody can tell when the topic was set: its time was in the future, and it was in
	 * the first edition of the member read in the session, which may repeat a topic set long ago.
	 * {@link #getTime()} is then the time of reception, and any topic whose time is known wins.
	 */
	public boolean isTimeUnknown() {
		return timeUnknown;
	}

	/** Whether this topic replaces the other one as the topic of the room. */
	boolean isAfter(IncomingTopic other) {
		if(timeUnknown != other.timeUnknown)
			return !timeUnknown;
		return getTime() > other.getTime()
			|| (getTime() == other.getTime() && sequence > other.sequence);
	}

	@Override
	public String toString() {
		return "Topic of " + author + " in #" + room + " at " + getTime() + ": " + getText();
	}
}
