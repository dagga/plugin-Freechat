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
 * The lookup is fred's own search of a USK: it reads the date hints of the member's room USK, then
 * requests a few editions after the latest one it knows, and further ones at random, until a few
 * consecutive editions are missing. It is not a background poll: it ends once it has searched.
 */
public interface LatestEditionLookup {

	/**
	 * Starts a lookup. Returns at once: the result is given to the callback.
	 *
	 * @param identityRequestURI The request URI of the member's WoT identity, as WoT gives it.
	 * @param room A room name, see {@link RoomKeys#isValidRoomName(String)}.
	 * @param fromEdition The edition from which to search: 0, or the edition after the last one
	 *     the node knows.
	 * @param timeoutMillis After this delay the lookup is stopped and
	 *     {@link Callback#onTimedOut(long)} is called.
	 * @return A handle to cancel the lookup.
	 * @throws IllegalArgumentException If the URI, the room name or the edition is not valid, see
	 *     {@link RoomKeys}, or if the timeout is not positive.
	 */
	Cancellable lookUp(FreenetURI identityRequestURI, String room, long fromEdition,
		long timeoutMillis, Callback callback);

	/**
	 * The result of a lookup. Called on a thread of fred, at most once per lookup, never after
	 * {@link Cancellable#cancel()}: it must return quickly.
	 */
	interface Callback {

		/**
		 * @param latestEdition The latest edition found, at least the {@code fromEdition} of the
		 *     lookup. Only its SSK block was seen: its data is requested with
		 *     {@link EditionFetcher}.
		 */
		void onFound(long latestEdition);

		/** No edition from {@code fromEdition} on was found: the member may never have
		 *  published in this room. */
		void onNoneFound();

		/**
		 * The lookup did not finish within its timeout, or fred stopped it, for example because
		 * the node is shutting down.
		 *
		 * @param latestKnownEdition The latest edition of the room USK which the node knows of,
		 *     from this lookup or from earlier requests, or -1 if it knows none. It may be lower
		 *     than {@code fromEdition}.
		 */
		void onTimedOut(long latestKnownEdition);
	}
}
