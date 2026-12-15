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
import freenet.client.async.ClientGetter;
import freenet.client.async.ClientPutCallback;
import freenet.client.async.ClientPutter;
import freenet.keys.FreenetURI;
import freenet.node.Node;
import freenet.node.NodeClientCore;
import freenet.support.Logger;
import freenet.support.Ticker;

/**
 * {@link FredNode} on a running node. It only passes the calls on to fred, so that the rest of the
 * transport can be tested without a node; it is not unit tested itself. Its cancellations catch
 * whatever fred throws, since fred may log or fail when a request is cancelled in an unusual
 * state.
 */
final class PluginFredNode implements FredNode {

	private final HighLevelSimpleClient client;

	private final ClientContext clientContext;

	private final Ticker ticker;

	PluginFredNode(Node node) {
		// A real time client, as NodeClientCore.makeClient() documents it. Its flag only applies
		// to its blocking methods: the asynchronous ones used here take the flag of the callback's
		// RequestClient, which is FredRequest.REAL_TIME_CLIENT.
		NodeClientCore core = node.getClientCore();
		client = core.makeClient(FredRequest.PRIORITY, false, true);
		clientContext = core.getClientContext();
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
	public Cancellable fetch(final FreenetURI uri, FetchContext context, short priority,
			ClientGetCallback callback) throws FetchException {
		final ClientGetter getter = client.fetch(uri, callback, context, priority);
		return new Cancellable() {
			@Override public void cancel() {
				try {
					getter.cancel(clientContext);
				} catch(Throwable t) {
					Logger.error(this, "Cancelling the fetch of " + uri + " failed", t);
				}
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
				try {
					putter.cancel(clientContext);
				} catch(Throwable t) {
					Logger.error(this, "Cancelling an insert failed", t);
				}
			}
		};
	}

	@Override
	public Cancellable schedule(final Runnable job, long delayMillis) {
		ticker.queueTimedJob(job, "Freechat transport", delayMillis, false, false);
		return new Cancellable() {
			@Override public void cancel() {
				try {
					ticker.removeQueuedJob(job);
				} catch(Throwable t) {
					Logger.error(this, "Removing a job from the ticker failed", t);
				}
			}
		};
	}

	@Override
	public long currentTimeMillis() {
		return System.currentTimeMillis();
	}
}
