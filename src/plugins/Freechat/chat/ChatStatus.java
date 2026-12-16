/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * The state of Freechat as a whole, for the user interfaces: which identity reads, which
 * publishes, whether a switch is pending, and the problems worth showing. Immutable.
 *
 * Only one identity of the node is ever used at a time, see doc/protocol.md section 7.2. During
 * a switch from A to B, the view identity is B: the user reads with B's view of the Web of Trust,
 * and IRC logs in as B; but no identity publishes, so that A expires before B appears: the
 * publishing identity is null and the previous identity is A until the switch time.
 */
public final class ChatStatus {

	/** A problem the user should know of, which may end by itself. */
	public enum Problem {
		/** The Web of Trust plugin does not answer, or is not loaded. */
		WOT_UNAVAILABLE,
		/** The Web of Trust does not know the view identity any more. */
		IDENTITY_UNKNOWN,
		/** Requests to the network keep failing. */
		NETWORK_UNREACHABLE
	}

	private final long session;
	private final ChatMember viewIdentity;
	private final ChatMember publishingIdentity;
	private final ChatMember previousIdentity;
	private final long switchTime;
	private final Set<Problem> problems;

	/**
	 * @param session Random, chosen when the service starts: an interface which sees it change
	 *     knows that the plugin restarted, and that message IDs and seqs started again.
	 * @param viewIdentity The identity whose view is shown, the target during a switch; null if
	 *     the user has not chosen one yet.
	 * @param publishingIdentity The identity which publishes; null during a switch or if none
	 *     was chosen.
	 * @param previousIdentity During a switch, the identity which is expiring; null otherwise.
	 * @param switchTime During a switch, the earliest time at which it completes, in ms since
	 *     1970; it may move later while an insert of the previous identity runs. -1 otherwise.
	 */
	public ChatStatus(long session, ChatMember viewIdentity, ChatMember publishingIdentity,
			ChatMember previousIdentity, long switchTime, Set<Problem> problems) {
		if((previousIdentity != null) != (switchTime >= 0))
			throw new IllegalArgumentException("A switch needs both its identity and its time");
		if(previousIdentity != null && publishingIdentity != null)
			throw new IllegalArgumentException("Nobody publishes during a switch");
		this.session = session;
		this.viewIdentity = viewIdentity;
		this.publishingIdentity = publishingIdentity;
		this.previousIdentity = previousIdentity;
		this.switchTime = switchTime;
		this.problems = Collections.unmodifiableSet(problems.isEmpty()
			? EnumSet.noneOf(Problem.class) : EnumSet.copyOf(problems));
	}

	public long getSession() {
		return session;
	}

	/** @return The identity whose view is shown, the target during a switch, or null. */
	public ChatMember getViewIdentity() {
		return viewIdentity;
	}

	/** @return The identity which publishes, or null during a switch or before a choice. */
	public ChatMember getPublishingIdentity() {
		return publishingIdentity;
	}

	/** @return During a switch, the identity which expires; choosing it cancels the switch. */
	public ChatMember getPreviousIdentity() {
		return previousIdentity;
	}

	/** @return Whether a switch is pending. */
	public boolean isSwitching() {
		return previousIdentity != null;
	}

	/** @return The earliest time at which the pending switch completes, or -1. */
	public long getSwitchTime() {
		return switchTime;
	}

	public Set<Problem> getProblems() {
		return problems;
	}

	@Override public boolean equals(Object o) {
		if(!(o instanceof ChatStatus))
			return false;
		ChatStatus other = (ChatStatus) o;
		return session == other.session && switchTime == other.switchTime
			&& same(viewIdentity, other.viewIdentity)
			&& same(publishingIdentity, other.publishingIdentity)
			&& same(previousIdentity, other.previousIdentity) && problems.equals(other.problems);
	}

	private static boolean same(ChatMember a, ChatMember b) {
		return a == null ? b == null : (b != null && a.equals(b)
			&& a.getDisplayName().equals(b.getDisplayName()));
	}

	@Override public int hashCode() {
		return (int) session ^ problems.hashCode();
	}

	@Override public String toString() {
		return "view " + viewIdentity + ", publishing " + publishingIdentity
			+ (isSwitching() ? ", switching from " + previousIdentity + " at " + switchTime : "")
			+ ", problems " + problems;
	}
}
