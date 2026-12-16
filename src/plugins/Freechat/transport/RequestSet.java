/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import freenet.support.Logger;

/**
 * The requests of the transport which have not finished, so that {@link FredTransport#terminate()}
 * can stop them all: once the plugin is unloaded, fred must not call back into its classes, nor
 * keep inserting date hints which nobody owns.
 */
final class RequestSet {

	/** Guarded by this. */
	private final Set<Cancellable> running = new HashSet<Cancellable>();

	/** Guarded by this. */
	private boolean terminated = false;

	/**
	 * @throws IllegalStateException If the transport was terminated: it starts nothing anymore.
	 */
	synchronized void add(Cancellable request) {
		if(terminated)
			throw new IllegalStateException("The transport was terminated");
		running.add(request);
	}

	synchronized void remove(Cancellable request) {
		running.remove(request);
	}

	synchronized int size() {
		return running.size();
	}

	/** Cancels every request which has not finished, and refuses new ones. */
	void terminate() {
		List<Cancellable> toCancel;
		synchronized(this) {
			terminated = true;
			toCancel = new ArrayList<Cancellable>(running);
			running.clear();
		}
		for(Cancellable request : toCancel) {
			try {
				request.cancel();
			} catch(Throwable t) {
				Logger.error(this, "Cancelling " + request + " at termination failed", t);
			}
		}
	}
}
