/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.transport.Cancellable;

/**
 * What {@link RoomReader} knows of one member in one room. Touched only on the executor's
 * thread. All the times are in ms since 1970, by the clock of the node.
 */
final class ReaderMember {

	static final long NONE = Long.MIN_VALUE;

	final String id;

	/** The edition to request next, or -1 if unknown: the next request is a lookup. */
	long nextEdition = -1;

	/** A later edition which a lookup found while {@link #nextEdition} may be missing: if the
	 *  editions from nextEdition on are not found, the reader goes on from this one. -1 if
	 *  none. */
	long skipTo = -1;

	/** When the last lookup ended with a result, or when {@link #nextEdition} was loaded. */
	long lastLookupTime = NONE;

	/** The fetch or lookup running, or null. */
	Cancellable request;

	/** Identifies {@link #request}: a callback of an older request is ignored. */
	Object requestToken;

	long lastRequestStart = NONE;

	/** The next poll, or null. */
	Cancellable pollTimer;

	long pollDue = NONE;

	boolean present;

	/** Present until then, unless a newer edition arrives. */
	long presentUntil = NONE;

	Cancellable expiryTimer;

	/** When it last became present, and the order of that arrival among all the others. */
	long arrivalTime = NONE;
	long arrivalSequence;

	/** The highest message number read: a message with this number or a lower one is a repeat
	 *  (doc/protocol.md section 4.3). */
	long highestNumber = -1;

	/** The latest time which makes the member "known in the room" (section 6.1), or NONE. */
	long lastActive = NONE;

	/** Set once the member is no longer read in the room. */
	boolean removed;

	ReaderMember(String id) {
		this.id = id;
	}

	void cancelPoll() {
		if(pollTimer != null) {
			pollTimer.cancel();
			pollTimer = null;
		}
	}

	void cancelRequest() {
		if(request != null) {
			request.cancel();
			request = null;
		}
		requestToken = null;
	}

	void cancelExpiry() {
		if(expiryTimer != null) {
			expiryTimer.cancel();
			expiryTimer = null;
		}
	}

	void cancelAll() {
		cancelPoll();
		cancelRequest();
		cancelExpiry();
	}
}
