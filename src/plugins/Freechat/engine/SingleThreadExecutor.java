/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import freenet.support.Logger;
import plugins.Freechat.transport.Cancellable;

/**
 * The {@link EngineExecutor} of a running node: one daemon thread of its own, named
 * "Freechat engine". It does not use the node's ticker, whose jobs may run in parallel.
 */
public final class SingleThreadExecutor implements EngineExecutor {

	private static final Cancellable NOTHING = new Cancellable() {
		@Override public void cancel() {
		}
	};

	private final ScheduledThreadPoolExecutor executor;

	public SingleThreadExecutor() {
		executor = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
			@Override public Thread newThread(Runnable runnable) {
				Thread thread = new Thread(runnable, "Freechat engine");
				thread.setDaemon(true);
				return thread;
			}
		});
		executor.setRemoveOnCancelPolicy(true);
		executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
	}

	@Override public void execute(Runnable job) {
		schedule(job, 0);
	}

	@Override public Cancellable schedule(final Runnable job, long delayMillis) {
		if(delayMillis < 0)
			throw new IllegalArgumentException("Negative delay: " + delayMillis);
		final CancellableJob wrapped = new CancellableJob(job);
		final ScheduledFuture<?> future;
		try {
			future = executor.schedule(wrapped, delayMillis, TimeUnit.MILLISECONDS);
		} catch(RejectedExecutionException e) {
			return NOTHING; // Shut down.
		}
		return new Cancellable() {
			@Override public void cancel() {
				wrapped.cancelled = true;
				future.cancel(false);
			}
		};
	}

	@Override public long currentTimeMillis() {
		return System.currentTimeMillis();
	}

	@Override public void shutdown() {
		executor.shutdownNow();
	}

	/**
	 * A job which logs what it throws, since the executor would keep it silently in its Future,
	 * and which does not run once cancelled. The flag is what makes a cancel from a job of the
	 * executor certain: it is set and read on the executor's only thread.
	 */
	private static final class CancellableJob implements Runnable {
		private final Runnable job;
		volatile boolean cancelled = false;

		CancellableJob(Runnable job) {
			this.job = job;
		}

		@Override public void run() {
			if(cancelled)
				return;
			try {
				job.run();
			} catch(Throwable t) {
				Logger.error(this, "A job of the Freechat engine failed: " + job, t);
			}
		}
	}
}
