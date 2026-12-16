/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.List;

import plugins.Freechat.transport.Cancellable;

/**
 * An {@link EngineExecutor} for the tests: nothing runs until the test calls {@link #runReady()}
 * or {@link #advance(long)}, on the test's thread. Its clock starts at a fixed time and moves only
 * with {@link #advance(long)}. Jobs due at the same time run in the order they were given.
 */
public final class ManualExecutor implements EngineExecutor {

	/** 2026-01-01 00:00:00 UTC. */
	public static final long START = 1767225600000L;

	private static final class Job {
		final Runnable runnable;
		final long time;
		final long order;
		boolean cancelled = false;

		Job(Runnable runnable, long time, long order) {
			this.runnable = runnable;
			this.time = time;
			this.order = order;
		}
	}

	private final List<Job> jobs = new ArrayList<Job>();
	private long now = START;
	private long nextOrder = 0;
	private boolean shutdown = false;

	@Override public void execute(Runnable job) {
		schedule(job, 0);
	}

	@Override public Cancellable schedule(Runnable runnable, long delayMillis) {
		if(delayMillis < 0)
			throw new IllegalArgumentException("Negative delay: " + delayMillis);
		if(shutdown)
			return new Cancellable() {
				@Override public void cancel() {
				}
			};
		final Job job = new Job(runnable, now + delayMillis, nextOrder++);
		jobs.add(job);
		return new Cancellable() {
			@Override public void cancel() {
				job.cancelled = true;
				jobs.remove(job);
			}
		};
	}

	@Override public long currentTimeMillis() {
		return now;
	}

	@Override public void shutdown() {
		shutdown = true;
		jobs.clear();
	}

	/** Runs the jobs which are due now, including those which they queue for now. */
	public void runReady() {
		advance(0);
	}

	/**
	 * Moves the clock forward by millis, running every job which falls due on the way, at its own
	 * time and in order. A job which throws fails the test.
	 */
	public void advance(long millis) {
		if(millis < 0)
			throw new IllegalArgumentException("Negative: " + millis);
		long end = now + millis;
		while(true) {
			Job next = null;
			for(Job job : jobs)
				if(job.time <= end && (next == null || job.time < next.time
						|| (job.time == next.time && job.order < next.order)))
					next = job;
			if(next == null)
				break;
			jobs.remove(next);
			now = Math.max(now, next.time);
			next.runnable.run();
		}
		now = end;
	}

	/** @return The number of jobs which have not run and were not cancelled. */
	public int pendingCount() {
		return jobs.size();
	}

	/** @return The delay from now to the next job, or -1 if there is none. */
	public long delayToNext() {
		long next = -1;
		for(Job job : jobs)
			if(next == -1 || job.time - now < next)
				next = job.time - now;
		return next;
	}
}
