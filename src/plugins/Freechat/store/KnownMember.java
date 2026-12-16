/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

/**
 * What the node remembers of a member of a room whose editions it received, so that after a
 * restart it can:
 * - poll the member as "known in the room" for 30 days (protocol, section 6.1);
 * - request the edition after the last one read, instead of a slower USK lookup;
 * - not show again the messages which the next editions of the member repeat (section 4.3).
 *
 * Immutable.
 */
public final class KnownMember {

	/** Returned by {@link #getHighestShownMessage()} when no message of the member was shown. */
	public static final long NO_MESSAGE = -1;

	private final long lastEdition;
	private final long lastReceivedTime;
	private final long highestShownMessage;

	/**
	 * @param lastEdition The highest edition number of the member read in the room.
	 * @param lastReceivedTime When the node last received an edition of the member in the room,
	 *     in milliseconds since 1970-01-01 UTC, by the clock of the node.
	 */
	public KnownMember(long lastEdition, long lastReceivedTime) {
		this(lastEdition, lastReceivedTime, NO_MESSAGE);
	}

	/**
	 * @param lastEdition See {@link #KnownMember(long, long)}.
	 * @param lastReceivedTime See {@link #KnownMember(long, long)}.
	 * @param highestShownMessage The highest message number of the member shown in the room, or
	 *     {@link #NO_MESSAGE}.
	 */
	public KnownMember(long lastEdition, long lastReceivedTime, long highestShownMessage) {
		if(lastEdition < 0)
			throw new IllegalArgumentException("Negative edition: " + lastEdition);
		if(highestShownMessage < NO_MESSAGE)
			throw new IllegalArgumentException("Negative message number: "
				+ highestShownMessage);
		this.lastEdition = lastEdition;
		this.lastReceivedTime = lastReceivedTime;
		this.highestShownMessage = highestShownMessage;
	}

	public long getLastEdition() {
		return lastEdition;
	}

	/** In milliseconds since 1970-01-01 UTC. */
	public long getLastReceivedTime() {
		return lastReceivedTime;
	}

	/** The highest message number of the member which the node showed in the room, or
	 *  {@link #NO_MESSAGE}. A reader drops a message whose number is not above it. */
	public long getHighestShownMessage() {
		return highestShownMessage;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof KnownMember))
			return false;
		KnownMember other = (KnownMember) o;
		return lastEdition == other.lastEdition && lastReceivedTime == other.lastReceivedTime
			&& highestShownMessage == other.highestShownMessage;
	}

	@Override
	public int hashCode() {
		return (int) ((lastEdition * 31 + lastReceivedTime) * 31 + highestShownMessage);
	}

	@Override
	public String toString() {
		return "KnownMember[lastEdition=" + lastEdition + ", lastReceivedTime="
			+ lastReceivedTime + ", highestShownMessage=" + highestShownMessage + "]";
	}
}
