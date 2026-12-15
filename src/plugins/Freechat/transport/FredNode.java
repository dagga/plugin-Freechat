/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.client.FetchContext;
import freenet.client.FetchException;
import freenet.client.InsertBlock;
import freenet.client.InsertContext;
import freenet.client.InsertException;
import freenet.client.async.ClientGetCallback;
import freenet.client.async.ClientPutCallback;
import freenet.client.async.USKFetcherCallback;
import freenet.keys.FreenetURI;
import freenet.keys.USK;

/**
 * The few calls which the transport makes to a running node, see {@link PluginFredNode}.
 *
 * Everything else of the transport, which builds the keys and the contexts and turns fred's
 * callbacks into its own, is tested against a fake of this interface: these calls cannot run
 * without a node.
 */
interface FredNode {

	/** @return A new fetch context with the defaults of fred's HighLevelSimpleClient, which the
	 *  caller may change. */
	FetchContext newFetchContext();

	/** @return A new non-persistent insert context with the defaults of fred's
	 *  HighLevelSimpleClient, which the caller may change. */
	InsertContext newInsertContext();

	/**
	 * Starts a non-persistent fetch. The real time flag is the one of the callback's
	 * {@link ClientGetCallback#getRequestClient()}.
	 *
	 * @throws FetchException If fred refuses to start it. The callback may also have been called.
	 */
	Cancellable fetch(FreenetURI uri, FetchContext context, short priority,
		ClientGetCallback callback) throws FetchException;

	/**
	 * Starts a non-persistent insert. The real time flag is the one of the callback's
	 * {@link ClientPutCallback#getRequestClient()}.
	 *
	 * @throws InsertException If fred refuses to start it. The callback may also have been called.
	 */
	Cancellable insert(InsertBlock block, InsertContext context, short priority,
		ClientPutCallback callback) throws InsertException;

	/**
	 * Starts a one-shot USK lookup from the suggested edition of the USK, which calls the
	 * callback once when it has searched. The priority is the one of the callback.
	 */
	Cancellable lookUp(USK usk, FetchContext context, boolean realTime,
		USKFetcherCallback callback);

	/** @return The latest edition of the USK which the node has seen, or -1. */
	long latestKnownEdition(USK usk);

	/** Runs the job once after the delay, on a thread of the node. */
	Cancellable schedule(Runnable job, long delayMillis);

	long currentTimeMillis();
}
