/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.keys.FreenetURI;

/**
 * Finds the latest edition of a member in a room, for the first request of a member which the node
 * never read in this room (doc/protocol.md section 6.1, "First request"). Afterwards the room
 * engine requests the edition after the last one it knows, with {@link EditionFetcher}.
 *
 * The lookup starts from the date hints of the member's room USK (section 3), then searches
 * forward with single requests of editions, exponentially then by bisection. It is not a
 * background poll: it ends once it has searched.
 */
public interface LatestEditionLookup {

	/**
	 * Starts a lookup. Returns at once: the result is given to the callback.
	 *
	 * @param identityRequestURI The request URI of the member's WoT identity, as WoT gives it.
	 * @param room A room name, see {@link RoomKeys#isValidRoomName(String)}.
	 * @param fromEdition The edition from which to search: 0, or the edition after the last one
	 *     the node knows. This edition itself is requested too.
	 * @param timeoutMillis After this delay the lookup is stopped and
	 *     {@link Callback#onTimedOut(long)} is called.
	 * @return A handle to cancel the lookup.
	 * @throws IllegalArgumentException If the URI, the room name or the edition is not valid, see
	 *     {@link RoomKeys}, or if the timeout is not positive.
	 * @throws IllegalStateException If the transport was terminated.
	 */
	Cancellable lookUp(FreenetURI identityRequestURI, String room, long fromEdition,
		long timeoutMillis, Callback callback);

	/**
	 * The result of a lookup, given at most once per lookup, never after
	 * {@link Cancellable#cancel()}. It is usually called on a thread of fred, and must return
	 * quickly. If fred refuses a request at once, it may be called on the caller's thread before
	 * {@link LatestEditionLookup#lookUp} returns: the caller must not hold a lock which the
	 * callback takes.
	 */
	interface Callback {

		/**
		 * @param latestEdition The latest edition found, at least the {@code fromEdition} of the
		 *     lookup. Its data is requested again with {@link EditionFetcher}.
		 */
		void onFound(long latestEdition);

		/** The edition {@code fromEdition} was not found, nor any later one which a date hint
		 *  named: the member may never have published in this room since. */
		void onNoneFound();

		/**
		 * A request of the lookup failed other than by "not found", for example "route not
		 * found" when the node has too few peers: nothing can be concluded. Usually
		 * {@link TransportFailure.Kind#TRANSIENT}.
		 */
		void onFailed(TransportFailure failure);

		/**
		 * The lookup did not finish within its timeout.
		 *
		 * @param latestFoundEdition The latest edition which the lookup found until then, or -1.
		 */
		void onTimedOut(long latestFoundEdition);
	}
}
