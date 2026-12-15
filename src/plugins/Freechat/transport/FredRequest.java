/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.node.RequestClient;
import freenet.node.RequestClientBuilder;
import freenet.node.RequestStarter;

/**
 * The common part of an insert, a fetch and a lookup: it ends exactly once, either by its result
 * or by {@link #cancel()}, whichever comes first. Fred may call back before the request is even
 * started, from another thread, or after it was cancelled.
 */
abstract class FredRequest implements Cancellable {

	/**
	 * The RequestClient of every insert and request of Freechat. Its real time flag is what makes
	 * them real time: fred takes it from the callback's {@code getRequestClient()}, not from the
	 * HighLevelSimpleClient which starts them. doc/protocol.md sections 5 and 6: real time was 1.5
	 * times faster than bulk in the measurement of epic #1.
	 *
	 * One instance for all of them, as Freetalk does: fred chooses among the RequestClients in
	 * turn, so Freechat as a whole gets its share, however many requests it runs.
	 */
	static final RequestClient REAL_TIME_CLIENT = new RequestClientBuilder().realTime().build();

	/** For the date hints, which nobody waits for, see {@link FredEditionInserter}. */
	static final RequestClient BULK_CLIENT = new RequestClientBuilder().build();

	/**
	 * The priority of the inserts, the fetches and the lookups: a chat is interactive.
	 */
	static final short PRIORITY = RequestStarter.INTERACTIVE_PRIORITY_CLASS;

	/** Guarded by this. */
	private boolean finished = false;

	/** Guarded by this. */
	private boolean stopped = false;

	/** Guarded by this. Null until {@link #started(Cancellable)}. */
	private Cancellable fredRequest = null;

	/** To be called once fred returned the request; stops it at once if it was stopped before. */
	final void started(Cancellable request) {
		boolean stopNow;
		synchronized(this) {
			fredRequest = request;
			stopNow = stopped;
		}
		if(stopNow)
			request.cancel();
	}

	/**
	 * @return True for the first caller only, which then delivers the result. False once the
	 *     request was cancelled or has already delivered its result.
	 */
	final synchronized boolean finish() {
		if(finished)
			return false;
		finished = true;
		return true;
	}

	/** Stops the request in fred, now or as soon as {@link #started(Cancellable)} is called. */
	final void stopFredRequest() {
		Cancellable request;
		synchronized(this) {
			stopped = true;
			request = fredRequest;
		}
		if(request != null)
			request.cancel();
	}

	@Override
	public void cancel() {
		if(!finish())
			return;
		stopFredRequest();
		onCancelledByFreechat();
	}

	/** Called once by {@link #cancel()} if the request had not finished. */
	void onCancelledByFreechat() {}
}
