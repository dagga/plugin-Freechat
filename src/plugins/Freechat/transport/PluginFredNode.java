/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.client.FetchContext;
import freenet.client.FetchException;
import freenet.client.HighLevelSimpleClient;
import freenet.client.InsertBlock;
import freenet.client.InsertContext;
import freenet.client.InsertException;
import freenet.client.async.ClientContext;
import freenet.client.async.ClientGetCallback;
import freenet.client.async.ClientGetState;
import freenet.client.async.ClientGetter;
import freenet.client.async.ClientPutCallback;
import freenet.client.async.ClientPutter;
import freenet.client.async.USKFetcherCallback;
import freenet.client.async.USKManager;
import freenet.keys.FreenetURI;
import freenet.keys.USK;
import freenet.node.Node;
import freenet.node.NodeClientCore;
import freenet.support.Ticker;

/**
 * {@link FredNode} on a running node. It only passes the calls on to fred, so that the rest of the
 * transport can be tested without a node; it is not unit tested itself.
 */
final class PluginFredNode implements FredNode {

	private final HighLevelSimpleClient client;

	private final ClientContext clientContext;

	private final USKManager uskManager;

	private final Ticker ticker;

	PluginFredNode(Node node) {
		// A real time client, as NodeClientCore.makeClient() documents it. Its flag only applies
		// to its blocking methods: the asynchronous ones used here take the flag of the callback's
		// RequestClient, which is FredRequest.REAL_TIME_CLIENT.
		NodeClientCore core = node.getClientCore();
		client = core.makeClient(FredRequest.PRIORITY, false, true);
		clientContext = core.getClientContext();
		uskManager = core.getUskManager();
		ticker = node.getTicker();
	}

	@Override
	public FetchContext newFetchContext() {
		return client.getFetchContext();
	}

	@Override
	public InsertContext newInsertContext() {
		return client.getInsertContext(true);
	}

	@Override
	public Cancellable fetch(FreenetURI uri, FetchContext context, short priority,
			ClientGetCallback callback) throws FetchException {
		final ClientGetter getter = client.fetch(uri, callback, context, priority);
		return new Cancellable() {
			@Override public void cancel() {
				getter.cancel(clientContext);
			}
		};
	}

	@Override
	public Cancellable insert(InsertBlock block, InsertContext context, short priority,
			ClientPutCallback callback) throws InsertException {
		// No file name and no metadata: a file name or a MIME type would need a manifest or a
		// metadata block, and then a CHK.
		final ClientPutter putter = client.insert(block, null, false, context, callback, priority);
		return new Cancellable() {
			@Override public void cancel() {
				putter.cancel(clientContext);
			}
		};
	}

	@Override
	public Cancellable lookUp(USK usk, FetchContext context, boolean realTime,
			USKFetcherCallback callback) {
		// As Freetalk's WoTNewMessageListFetcher.Check: a USKFetcherTag which is not persistent,
		// does not keep the data and searches the network, then calls back once.
		final ClientGetState tag = uskManager.getFetcher(usk, context, false, false, realTime,
			callback, false, clientContext, false);
		tag.schedule(clientContext);
		return new Cancellable() {
			@Override public void cancel() {
				tag.cancel(clientContext);
			}
		};
	}

	@Override
	public long latestKnownEdition(USK usk) {
		return uskManager.lookupLatestSlot(usk);
	}

	@Override
	public Cancellable schedule(final Runnable job, long delayMillis) {
		ticker.queueTimedJob(job, "Freechat transport", delayMillis, false, false);
		return new Cancellable() {
			@Override public void cancel() {
				ticker.removeQueuedJob(job);
			}
		};
	}

	@Override
	public long currentTimeMillis() {
		return System.currentTimeMillis();
	}
}
