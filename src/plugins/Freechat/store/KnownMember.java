/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

/**
 * What the node remembers of a member of a room whose editions it received, so that after a
 * restart it can:
 * - poll the member as "known in the room" for 30 days (protocol, section 6.1);
 * - request the edition after the last one read, instead of a slower USK lookup.
 *
 * Immutable.
 */
public final class KnownMember {

	private final long lastEdition;
	private final long lastReceivedTime;

	/**
	 * @param lastEdition The highest edition number of the member read in the room.
	 * @param lastReceivedTime When the node last received an edition of the member in the room,
	 *     in milliseconds since 1970-01-01 UTC, by the clock of the node.
	 */
	public KnownMember(long lastEdition, long lastReceivedTime) {
		if(lastEdition < 0)
			throw new IllegalArgumentException("Negative edition: " + lastEdition);
		this.lastEdition = lastEdition;
		this.lastReceivedTime = lastReceivedTime;
	}

	public long getLastEdition() {
		return lastEdition;
	}

	/** In milliseconds since 1970-01-01 UTC. */
	public long getLastReceivedTime() {
		return lastReceivedTime;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof KnownMember))
			return false;
		KnownMember other = (KnownMember) o;
		return lastEdition == other.lastEdition && lastReceivedTime == other.lastReceivedTime;
	}

	@Override
	public int hashCode() {
		return (int) (lastEdition * 31 + lastReceivedTime);
	}

	@Override
	public String toString() {
		return "KnownMember[lastEdition=" + lastEdition + ", lastReceivedTime="
			+ lastReceivedTime + "]";
	}
}
