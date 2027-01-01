/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.engine.SingleThreadExecutor;

/** A {@link Run} on two real nodes, from the connection to the results. */
final class LiveRun {

	private final Settings settings;
	private final InetSocketAddress authorAddress;
	private final InetSocketAddress subscriberAddress;
	private final Path directory;
	private final boolean acceptUncheckedPeers;
	private final EngineExecutor executor = new SingleThreadExecutor();
	private final CountDownLatch ended = new CountDownLatch(1);

	/** Set on the thread of the executor. */
	private volatile Run run;

	/** Why the run must not start, if it was stopped before. */
	private volatile String stopReason;

	LiveRun(Settings settings, InetSocketAddress authorAddress,
			InetSocketAddress subscriberAddress, Path directory, boolean acceptUncheckedPeers) {
		this.settings = settings;
		this.authorAddress = authorAddress;
		this.subscriberAddress = subscriberAddress;
		this.directory = directory;
		this.acceptUncheckedPeers = acceptUncheckedPeers;
	}

	/**
	 * Runs until the end, and writes the results even if the run is stopped or loses a node.
	 *
	 * @return Why the run ended: "complete" if it was not interrupted.
	 * @throws IOException If the run could not start: nothing was then inserted.
	 */
	String execute() throws IOException {
		FcpTransport.LossListener onLost = new FcpTransport.LossListener() {
			@Override public void onLost(String reason) {
				stop("connection lost: " + reason);
			}
		};
		try(FcpTransport author = new FcpTransport(authorAddress, executor, onLost);
				FcpTransport subscriber = new FcpTransport(subscriberAddress, executor,
					onLost)) {
			PeerCheck.Result before = PeerCheck.check(author, subscriber);
			if(before == PeerCheck.Result.PEERS || before == PeerCheck.Result.SAME_NODE)
				throw new IOException("The nodes are " + before.description);
			if(before == PeerCheck.Result.UNKNOWN && !acceptUncheckedPeers)
				throw new IOException("Cannot check that the nodes are not peers. Give this"
					+ " computer full FCP access to both, or check it by hand and add"
					+ " --peers-checked-by-hand");
			return measure(author, subscriber, before);
		} finally {
			executor.shutdown();
		}
	}

	private String measure(final FcpTransport author, final FcpTransport subscriber,
			PeerCheck.Result before) throws IOException {
		try(final Recorder recorder = new Recorder(settings, executor.currentTimeMillis(),
				directory)) {
			executor.execute(new Runnable() {
				@Override public void run() {
					run = new Run(settings, executor, author, subscriber, recorder,
						new Runnable() {
							@Override public void run() {
								ended.countDown();
							}
						});
					if(stopReason != null)
						run.stop(stopReason);
					else
						run.start();
				}
			});
			awaitEnd();
			long end = executor.currentTimeMillis();
			PeerCheck.Result after = PeerCheck.check(author, subscriber);
			author.close();
			subscriber.close();
			executor.shutdown();
			String reason = run == null ? stopReason : run.getEndReason();
			List<String> notes = new ArrayList<String>();
			notes.add("MEASUREMENT on two real nodes, seed " + settings.seed);
			notes.add("End: " + reason);
			notes.add("Author: " + (settings.overlap ? "overlapping inserts" : "as the plugin")
				+ "; reader: " + (settings.lookAhead ? "looks ahead" : "as the plugin")
				+ (settings.localChecks ? ", with local checks"
					+ (settings.lookAhead ? " of two editions" : "") : ", without local checks"));
			notes.add("Nodes at the start: " + before.description + "; at the end: "
				+ after.description);
			recorder.writeResults(end, notes);
			return reason;
		}
	}

	private void awaitEnd() {
		boolean interrupted = false;
		while(true) {
			try {
				ended.await();
				break;
			} catch(InterruptedException e) {
				interrupted = true;
				stop("interrupted");
			}
		}
		if(interrupted)
			Thread.currentThread().interrupt();
	}

	/** Ends the run, from any thread: {@link #execute()} then cancels the requests, and returns. */
	void stop(final String reason) {
		stopReason = reason;
		executor.execute(new Runnable() {
			@Override public void run() {
				if(run != null)
					run.stop(reason);
			}
		});
	}
}
