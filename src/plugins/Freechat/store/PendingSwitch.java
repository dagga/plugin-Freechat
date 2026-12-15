/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

/**
 * A switch of the active own identity which was requested but cannot be completed yet: the new
 * identity publishes nothing until the old one expired in every room, plus a random delay
 * (protocol, section 7.2).
 *
 * The earliest time is stored rather than recomputed after a restart: drawing the random delay
 * again at each restart would let the user, or a crash loop, shorten it.
 *
 * Immutable.
 */
public final class PendingSwitch {

	private final String targetIdentity;
	private final long earliestPublishTime;

	/**
	 * @param targetIdentity The ID of the own identity which becomes active.
	 * @param earliestPublishTime When it may publish for the first time, in milliseconds since
	 *     1970-01-01 UTC.
	 */
	public PendingSwitch(String targetIdentity, long earliestPublishTime) {
		StateStore.checkValue("identity", targetIdentity, false);
		this.targetIdentity = targetIdentity;
		this.earliestPublishTime = earliestPublishTime;
	}

	public String getTargetIdentity() {
		return targetIdentity;
	}

	/** In milliseconds since 1970-01-01 UTC. */
	public long getEarliestPublishTime() {
		return earliestPublishTime;
	}

	/** @param now In milliseconds since 1970-01-01 UTC. */
	public boolean isDue(long now) {
		return now >= earliestPublishTime;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof PendingSwitch))
			return false;
		PendingSwitch other = (PendingSwitch) o;
		return targetIdentity.equals(other.targetIdentity)
			&& earliestPublishTime == other.earliestPublishTime;
	}

	@Override
	public int hashCode() {
		return targetIdentity.hashCode() * 31 + (int) earliestPublishTime;
	}

	@Override
	public String toString() {
		return "PendingSwitch[targetIdentity=" + targetIdentity + ", earliestPublishTime="
			+ earliestPublishTime + "]";
	}
}
