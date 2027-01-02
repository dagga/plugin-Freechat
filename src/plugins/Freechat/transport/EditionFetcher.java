/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.keys.FreenetURI;

/**
 * Requests one edition of a member in a room, doc/protocol.md section 6.
 *
 * A request tries the network once and fails at once if the edition does not exist yet. It leaves
 * ULPR entries on its path, which offer the edition to the node as soon as it is inserted: the
 * room engine requests the next editions of each member again every 20 s to 2 min. Meanwhile, it
 * looks for the offered editions in the datastore of the node, see {@link #fetchLocally}. Freechat
 * does not rely on fred's background polling of USKs, which waits 30 min and more between rounds.
 */
public interface EditionFetcher {

	/**
	 * The largest edition accepted, in bytes once decompressed (section 6, "Validation"). A larger
	 * one fails with {@link TransportFailure.Kind#FATAL}, before it is decompressed further.
	 */
	int MAX_EDITION_SIZE = EditionInserter.MAX_EDITION_SIZE;

	/** The latest edition accepted from a date hint or a lookup. An honest member never comes near
	 *  it. Without it, a member could publish edition 2^63 - 1, and the one after it would be a
	 *  negative number. */
	long MAX_EDITION = 1L << 62;

	/**
	 * Starts the request of an edition. Returns at once: the result is given to the callback.
	 *
	 * @param identityRequestURI The request URI of the member's WoT identity, as WoT gives it.
	 * @param room A room name, see {@link RoomKeys#isValidRoomName(String)}.
	 * @param edition The edition number, from 0.
	 * @return A handle to cancel the request.
	 * @throws IllegalArgumentException If the URI, the room name or the edition is not valid, see
	 *     {@link RoomKeys}.
	 * @throws IllegalStateException If the transport was terminated.
	 */
	Cancellable fetch(FreenetURI identityRequestURI, String room, long edition, Callback callback);

	/**
	 * The same as {@link #fetch}, but only looks in the datastore of the node: nothing is sent to
	 * the network, whatever the result. An edition which is not in the datastore is "not found",
	 * which does not tell whether it exists.
	 */
	Cancellable fetchLocally(FreenetURI identityRequestURI, String room, long edition,
		Callback callback);

	/**
	 * The result of a request, given at most once per request, never after
	 * {@link Cancellable#cancel()}. It is usually called on a thread of fred, and must return
	 * quickly. If fred refuses the request at once, it is called on the caller's thread before
	 * {@link EditionFetcher#fetch} returns: the caller must not hold a lock which the callback
	 * takes.
	 */
	interface Callback {

		/**
		 * @param data The edition, at most {@link #MAX_EDITION_SIZE} bytes, not validated yet.
		 */
		void onFetched(long edition, byte[] data);

		/**
		 * The edition was not found: "data not found", or "recently failed" when the node or its
		 * peers searched for it in the last minutes. Usually it does not exist yet: this is the
		 * normal result of the requests of section 6.
		 */
		void onNotFound(long edition);

		/** The request failed for another reason, for example "route not found" when the node
		 *  has too few peers to search, which is {@link TransportFailure.Kind#TRANSIENT}. */
		void onFailed(long edition, TransportFailure failure);
	}
}
