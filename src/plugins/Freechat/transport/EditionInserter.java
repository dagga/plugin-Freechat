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
 * failure it should insert the same edition again rather than skip it, because
 * {@link LatestEditionLookup} assumes that the editions have no gaps.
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
	 * @param isPresenceEdition True for an edition which carries no new message: joining the room,
	 *     the presence at startup and every 10 min (doc/protocol.md section 5). Only such editions
	 *     are followed by the date hints which {@link LatestEditionLookup} reads, so that their
	 *     time never tells when the member was typing.
	 * @return A handle to cancel the insert.
	 * @throws IllegalArgumentException If the data is larger than {@link #MAX_EDITION_SIZE}, or
	 *     if the URI, the room name or the edition is not valid, see {@link RoomKeys}. Nothing is
	 *     inserted then.
	 * @throws IllegalStateException If the transport was terminated.
	 */
	Cancellable insert(FreenetURI identityInsertURI, String room, long edition, byte[] data,
		boolean isPresenceEdition, Callback callback);

	/**
	 * The identity stops publishing, at a switch to another own identity (doc/protocol.md section
	 * 7.2): the date hints which wait for their delay or are being inserted are cancelled, and no
	 * date hint follows its editions whose insert is running. The inserts of editions go on. If the
	 * identity publishes again later, its next presence edition is followed by the hints which were
	 * cancelled. Does nothing by default, for an inserter without date hints.
	 *
	 * @param identityInsertURI The insert URI given to {@link #insert} for its editions.
	 */
	default void cancelDateHints(FreenetURI identityInsertURI) {}

	/**
	 * The result of an insert, given at most once per insert, never after
	 * {@link Cancellable#cancel()}. It is usually called on a thread of fred, and must return
	 * quickly. If fred refuses the insert at once, it is called on the caller's thread before
	 * {@link EditionInserter#insert} returns: the caller must not hold a lock which the callback
	 * takes.
	 */
	interface Callback {

		/**
		 * The insert succeeded: the edition is on the network, as far as fred knows. The editions
		 * are usually received by the other members before that (epic #1, section 2).
		 *
		 * It is best-effort: fred also reports success when the block got "route not found" twice
		 * in a row (InsertContext.consecutiveRNFsCountAsSuccess, SingleBlockInserter), since it
		 * then assumes that the network is small and that the block reached the nodes it could.
		 * Fred does not tell this case apart.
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
