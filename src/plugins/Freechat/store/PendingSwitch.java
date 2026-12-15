/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

/**
 * A switch of own identity which was requested but cannot be completed yet (protocol,
 * section 7.2). The previous identity stopped publishing at once; the target is already used to
 * read the rooms, but publishes nothing until the previous one expired in every room, plus a
 * random delay.
 *
 * The earliest time is stored rather than recomputed after a restart: drawing the random delay
 * again at each restart would let the user, or a crash loop, shorten it. It only moves later,
 * when an insert of the previous identity which was in flight completes.
 *
 * Immutable.
 */
public final class PendingSwitch {

	private final String previousIdentity;
	private final String targetIdentity;
	private final long earliestPublishTime;

	/**
	 * @param previousIdentity The ID of the own identity which published until the switch.
	 * @param targetIdentity The ID of the own identity which will publish.
	 * @param earliestPublishTime When the target may publish for the first time, in
	 *     milliseconds since 1970-01-01 UTC.
	 */
	public PendingSwitch(String previousIdentity, String targetIdentity,
			long earliestPublishTime) {
		StateStore.checkValue("previous identity", previousIdentity, false);
		StateStore.checkValue("target identity", targetIdentity, false);
		this.previousIdentity = previousIdentity;
		this.targetIdentity = targetIdentity;
		this.earliestPublishTime = earliestPublishTime;
	}

	public String getPreviousIdentity() {
		return previousIdentity;
	}

	public String getTargetIdentity() {
		return targetIdentity;
	}

	/** In milliseconds since 1970-01-01 UTC. */
	public long getEarliestPublishTime() {
		return earliestPublishTime;
	}

	/** Whether the time has come. {@link StateStore#completeSwitchIfDue(long)} also waits for
	 *  the inserts of the previous identity which are in flight. */
	public boolean isDue(long now) {
		return now >= earliestPublishTime;
	}

	PendingSwitch withTarget(String target) {
		return new PendingSwitch(previousIdentity, target, earliestPublishTime);
	}

	PendingSwitch withEarliestPublishTime(long time) {
		return new PendingSwitch(previousIdentity, targetIdentity, time);
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof PendingSwitch))
			return false;
		PendingSwitch other = (PendingSwitch) o;
		return previousIdentity.equals(other.previousIdentity)
			&& targetIdentity.equals(other.targetIdentity)
			&& earliestPublishTime == other.earliestPublishTime;
	}

	@Override
	public int hashCode() {
		return (previousIdentity.hashCode() * 31 + targetIdentity.hashCode()) * 31
			+ (int) earliestPublishTime;
	}

	@Override
	public String toString() {
		return "PendingSwitch[previousIdentity=" + previousIdentity + ", targetIdentity="
			+ targetIdentity + ", earliestPublishTime=" + earliestPublishTime + "]";
	}
}
