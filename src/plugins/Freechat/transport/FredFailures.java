/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.util.EnumSet;
import java.util.Set;

import freenet.client.FetchException;
import freenet.client.FetchException.FetchExceptionMode;
import freenet.client.InsertException;
import freenet.client.InsertException.InsertExceptionMode;

/**
 * Turns fred's errors into the results of the transport.
 *
 * Fred's own {@code isFatal()} is not used: it also calls fatal the errors of the local node, such
 * as a full temporary disk, an internal error or a cancellation at shutdown. A fatal fetch makes
 * the room engine drop an edition which exists, so only the errors which come from the data or
 * the key are fatal here, and every other error is transient.
 */
final class FredFailures {

	/**
	 * The fetch errors which come from the data as it was inserted, or from the key: requesting
	 * the same key again gives the same error. Most cannot happen with the fetch context of
	 * {@link FredEditionFetcher}, which allows neither redirects nor splitfiles nor archives, but
	 * a member may insert anything under its key. The modes which fred deprecated as unused are
	 * left out.
	 */
	private static final Set<FetchExceptionMode> FATAL_FETCH_ERRORS = EnumSet.of(
		FetchExceptionMode.TOO_BIG,
		FetchExceptionMode.TOO_BIG_METADATA,
		FetchExceptionMode.INVALID_METADATA,
		FetchExceptionMode.UNKNOWN_METADATA,
		FetchExceptionMode.BLOCK_DECODE_ERROR,
		FetchExceptionMode.INVALID_URI,
		FetchExceptionMode.TOO_MUCH_RECURSION,
		FetchExceptionMode.TOO_MANY_PATH_COMPONENTS,
		FetchExceptionMode.NOT_ENOUGH_PATH_COMPONENTS,
		FetchExceptionMode.TOO_MANY_BLOCKS_PER_SEGMENT,
		FetchExceptionMode.ARCHIVE_FAILURE,
		FetchExceptionMode.NOT_IN_ARCHIVE,
		FetchExceptionMode.TOO_MANY_ARCHIVE_RESTARTS,
		FetchExceptionMode.SPLITFILE_DECODE_ERROR,
		FetchExceptionMode.CONTENT_HASH_FAILED,
		FetchExceptionMode.PERMANENT_REDIRECT,
		FetchExceptionMode.WRONG_MIME_TYPE,
		FetchExceptionMode.CONTENT_VALIDATION_FAILED,
		FetchExceptionMode.CONTENT_VALIDATION_UNKNOWN_MIME,
		FetchExceptionMode.CONTENT_VALIDATION_BAD_MIME,
		FetchExceptionMode.MIME_INCOMPATIBLE_WITH_EXTENSION);

	/**
	 * The insert errors which come from the data or the key: inserting them again gives the same
	 * error. {@link InsertExceptionMode#COLLISION} has a kind of its own.
	 */
	private static final Set<InsertExceptionMode> FATAL_INSERT_ERRORS = EnumSet.of(
		InsertExceptionMode.INVALID_URI,
		InsertExceptionMode.META_STRINGS_NOT_SUPPORTED,
		InsertExceptionMode.BINARY_BLOB_FORMAT_ERROR,
		InsertExceptionMode.TOO_BIG,
		InsertExceptionMode.TOO_MANY_FILES);

	private FredFailures() {}

	/**
	 * @return Whether a fetch failed because the edition was not found, which usually means that
	 *     it does not exist yet. "Recently failed" is fred's short form of "data not found": the
	 *     node or its peers searched for the key in the last minutes and did not find it.
	 *
	 *     "Route not found" is not counted: it says that the request could not search enough
	 *     nodes, not that the key is missing, and a node with too few peers gets it for every
	 *     key. It is a transient failure.
	 */
	static boolean isNotFound(FetchException e) {
		FetchExceptionMode mode = e.getMode();
		return mode == FetchExceptionMode.DATA_NOT_FOUND
			|| mode == FetchExceptionMode.RECENTLY_FAILED;
	}

	/**
	 * @return The failure of a fetch which is not {@link #isNotFound(FetchException)}. A
	 *     cancellation which Freechat did not ask for, for example at the shutdown of the node, is
	 *     transient.
	 */
	static TransportFailure toFailure(FetchException e) {
		return new TransportFailure(FATAL_FETCH_ERRORS.contains(e.getMode())
			? TransportFailure.Kind.FATAL : TransportFailure.Kind.TRANSIENT, e.getMessage());
	}

	/**
	 * @return The failure of an insert. A collision is fatal for fred, since the same insert
	 *     would collide again, but the engine can insert at the next edition.
	 */
	static TransportFailure toFailure(InsertException e) {
		TransportFailure.Kind kind;
		if(e.getMode() == InsertExceptionMode.COLLISION)
			kind = TransportFailure.Kind.COLLISION;
		else if(FATAL_INSERT_ERRORS.contains(e.getMode()))
			kind = TransportFailure.Kind.FATAL;
		else
			kind = TransportFailure.Kind.TRANSIENT;
		return new TransportFailure(kind, e.getMessage());
	}
}
