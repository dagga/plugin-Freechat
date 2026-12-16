/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.Collections;
import java.util.List;

/**
 * The state of Freechat as a whole, for the user interfaces: which identity is active, whether
 * a switch is pending, and the problems worth showing. Immutable.
 */
public final class ChatStatus {

	/** A problem the user should know of, which may end by itself. */
	public enum Problem {
		/** The Web of Trust plugin does not answer, or is not loaded. */
		WOT_UNAVAILABLE,
		/** The Web of Trust does not know the active identity any more. */
		IDENTITY_UNKNOWN,
		/** Requests to the network keep failing. */
		NETWORK_UNREACHABLE,
		/** The state files cannot be written. */
		STORAGE_FAILING
	}

	private final ChatMember activeIdentity;
	private final ChatMember switchTarget;
	private final long switchTime;
	private final List<Problem> problems;

	/**
	 * @param activeIdentity The identity whose view of the rooms is shown: during a switch, the
	 *     target. Null if the user has not chosen one yet.
	 * @param switchTarget The identity being switched to, or null if no switch is pending.
	 * @param switchTime In ms since 1970: the earliest time at which the switch completes, the
	 *     target then publishes; -1 if no switch is pending.
	 */
	public ChatStatus(ChatMember activeIdentity, ChatMember switchTarget, long switchTime,
			List<Problem> problems) {
		if(problems == null)
			throw new NullPointerException();
		this.activeIdentity = activeIdentity;
		this.switchTarget = switchTarget;
		this.switchTime = switchTime;
		this.problems = Collections.unmodifiableList(problems);
	}

	/** @return The identity shown, the target during a switch, or null if none was chosen. */
	public ChatMember getActiveIdentity() {
		return activeIdentity;
	}

	/** @return The target of a pending switch, or null. */
	public ChatMember getSwitchTarget() {
		return switchTarget;
	}

	/** @return The earliest time at which the pending switch completes, or -1. */
	public long getSwitchTime() {
		return switchTime;
	}

	public List<Problem> getProblems() {
		return problems;
	}
}
