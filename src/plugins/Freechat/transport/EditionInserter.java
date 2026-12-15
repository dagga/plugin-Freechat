/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.keys.FreenetURI;
import freenet.keys.SSKBlock;

/**
 * Inserts the editions of the own identity in a room, doc/protocol.md section 5.
 *
 * An edition is always inserted as a single SSK block, at the exact edition number given, never
 * through a redirect to a CHK (section 4.1). The caller numbers the editions: after a transient
 * failure it should insert the same edition again rather than skip it, because fred's USK lookup
 * ({@link LatestEditionLookup}) stops at a gap of a few missing editions.
 */
public interface EditionInserter {

	/**
	 * The largest edition, in bytes: the data of one SSK block. Fred inserts data of at most this
	 * size as is, without compression, in a single block (SingleFileInserter compresses only data
	 * larger than a block), so a larger edition is refused rather than inserted as a redirect.
	 */
	int MAX_EDITION_SIZE = SSKBlock.DATA_LENGTH;

	/**
	 * Starts the insert of an edition. Returns at once: the result is given to the callback.
	 *
	 * @param identityInsertURI The insert URI of the own WoT identity, as WoT gives it.
	 * @param room A room name, see {@link RoomKeys#isValidRoomName(String)}.
	 * @param edition The edition number, from 0.
	 * @param data The encoded edition, at most {@link #MAX_EDITION_SIZE} bytes. Not copied: it must
	 *     not be changed afterwards.
	 * @return A handle to cancel the insert.
	 * @throws IllegalArgumentException If the data is larger than {@link #MAX_EDITION_SIZE}, or
	 *     if the URI, the room name or the edition is not valid, see {@link RoomKeys}. Nothing is
	 *     inserted then.
	 */
	Cancellable insert(FreenetURI identityInsertURI, String room, long edition, byte[] data,
		Callback callback);

	/**
	 * The result of an insert. Called on a thread of fred, at most once per insert, never after
	 * {@link Cancellable#cancel()}: it must return quickly.
	 */
	interface Callback {

		/**
		 * The insert succeeded: the edition is on the network. The editions are usually received
		 * by the other members before that (epic #1, section 2).
		 *
		 * @param timeMillis When fred reported the success, in milliseconds since 1970 UTC: the
		 *     time to show the "published" mark.
		 */
		void onInserted(long timeMillis);

		/** The insert failed. {@link TransportFailure.Kind#COLLISION} means that the edition
		 *  number is used already. */
		void onFailed(TransportFailure failure);
	}
}
