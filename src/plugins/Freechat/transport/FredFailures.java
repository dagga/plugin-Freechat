/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.client.FetchException;
import freenet.client.FetchException.FetchExceptionMode;
import freenet.client.InsertException;
import freenet.client.InsertException.InsertExceptionMode;

/**
 * Turns fred's errors into the results of the transport. As Freetalk's FetchFailureLog, it relies
 * on fred's own {@code isFatal()} to tell a failure which may go away from one which cannot.
 */
final class FredFailures {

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

	/** @return The failure of a fetch which is not {@link #isNotFound(FetchException)}. */
	static TransportFailure toFailure(FetchException e) {
		return new TransportFailure(e.isFatal() ? TransportFailure.Kind.FATAL
			: TransportFailure.Kind.TRANSIENT, e.getMessage());
	}

	/**
	 * @return The failure of an insert. A collision is fatal for fred, since the same insert
	 *     would collide again, but the engine can insert at the next edition.
	 */
	static TransportFailure toFailure(InsertException e) {
		TransportFailure.Kind kind;
		if(e.getMode() == InsertExceptionMode.COLLISION)
			kind = TransportFailure.Kind.COLLISION;
		else if(e.isFatal())
			kind = TransportFailure.Kind.FATAL;
		else
			kind = TransportFailure.Kind.TRANSIENT;
		return new TransportFailure(kind, e.getMessage());
	}
}
