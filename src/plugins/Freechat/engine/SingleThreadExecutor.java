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
 * "Freechat engine", of normal priority whichever thread starts it. It does not use the node's
 * ticker, whose jobs may run in parallel.
 */
public final class SingleThreadExecutor implements EngineExecutor {

	private static final Cancellable NOTHING = new Cancellable() {
		@Override public void cancel() {
		}
	};

	private final ScheduledThreadPoolExecutor executor;

	/**
	 * Set by shutdown(), and read by every job before it runs: the executor's own shutdown() keeps
	 * the jobs which are due already (since Java 9), and only the delayed ones are dropped.
	 */
	private volatile boolean shutdown = false;

	/** The thread which runs the jobs, once it was started. */
	private volatile Thread engineThread;

	public SingleThreadExecutor() {
		executor = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
			@Override public Thread newThread(Runnable runnable) {
				Thread thread = new Thread(runnable, "Freechat engine");
				thread.setDaemon(true);
				thread.setPriority(Thread.NORM_PRIORITY);
				engineThread = thread;
				return thread;
			}
		});
		executor.setRemoveOnCancelPolicy(true);
		// With these, shutdown() drops the delayed jobs; the flag above drops the others.
		executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
		executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
	}

	@Override public void execute(Runnable job) {
		schedule(job, 0);
	}

	@Override public Cancellable schedule(Runnable job, long delayMillis) {
		if(job == null)
			throw new NullPointerException("job");
		if(delayMillis < 0)
			throw new IllegalArgumentException("Negative delay: " + delayMillis);
		final ScheduledFuture<?> future;
		try {
			future = executor.schedule(new LoggingJob(job), delayMillis, TimeUnit.MILLISECONDS);
		} catch(RejectedExecutionException e) {
			return NOTHING; // Shut down.
		}
		// On the engine thread, a job which has not started cannot start any more once this
		// returns: the executor's FutureTask then refuses to run.
		return new Cancellable() {
			@Override public void cancel() {
				future.cancel(false);
			}
		};
	}

	@Override public long currentTimeMillis() {
		return System.currentTimeMillis();
	}

	/** The clock of the ScheduledThreadPoolExecutor. */
	@Override public long elapsedMillis() {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
	}

	@Override public boolean isEngineThread() {
		return Thread.currentThread() == engineThread;
	}

	@Override public void shutdown() {
		shutdown = true;
		executor.shutdown();
		if(isEngineThread())
			return;
		boolean interrupted = false;
		long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SHUTDOWN_WAIT);
		while(true) {
			try {
				if(!executor.awaitTermination(end - System.nanoTime(), TimeUnit.NANOSECONDS))
					Logger.error(this, "A job of the Freechat engine still runs after "
						+ SHUTDOWN_WAIT + " ms: it may write the state after the plugin stopped");
				break;
			} catch(InterruptedException e) {
				interrupted = true; // Wait anyway: the state files are at stake.
			}
		}
		if(interrupted)
			Thread.currentThread().interrupt();
	}

	/**
	 * Does not run once the executor is shut down, and logs what the job throws, which the
	 * executor would otherwise keep silently in its Future.
	 */
	private final class LoggingJob implements Runnable {
		private final Runnable job;

		LoggingJob(Runnable job) {
			this.job = job;
		}

		@Override public void run() {
			if(shutdown)
				return;
			try {
				job.run();
			} catch(Throwable t) {
				Logger.error(this, "A job of the Freechat engine failed: " + job, t);
			}
		}
	}
}
