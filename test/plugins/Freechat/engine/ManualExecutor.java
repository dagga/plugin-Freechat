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
 * with {@link #advance(long)} and {@link #moveClock(long)}: jobs take no time. Jobs due at the
 * same time run in the order they were given, as in {@link SingleThreadExecutor}.
 */
public final class ManualExecutor implements EngineExecutor {

	/** 2026-01-01 00:00:00 UTC. */
	public static final long START = 1767225600000L;

	private static final class Job {
		final Runnable runnable;
		final long time;
		final long order;

		Job(Runnable runnable, long time, long order) {
			this.runnable = runnable;
			this.time = time;
			this.order = order;
		}
	}

	private static final Cancellable NOTHING = new Cancellable() {
		@Override public void cancel() {
		}
	};

	private final List<Job> jobs = new ArrayList<Job>();
	private long now = START;
	/** Added to the time which {@link #currentTimeMillis()} gives, see {@link #moveClock(long)}. */
	private long clockOffset = 0;
	private long nextOrder = 0;
	private boolean shutdown = false;
	private boolean running = false;

	@Override public void execute(Runnable job) {
		schedule(job, 0);
	}

	@Override public Cancellable schedule(Runnable runnable, long delayMillis) {
		if(runnable == null)
			throw new NullPointerException("job");
		if(delayMillis < 0)
			throw new IllegalArgumentException("Negative delay: " + delayMillis);
		if(shutdown)
			return NOTHING;
		final Job job = new Job(runnable, plus(now, delayMillis), nextOrder++);
		jobs.add(job);
		return new Cancellable() {
			@Override public void cancel() {
				jobs.remove(job);
			}
		};
	}

	@Override public long currentTimeMillis() {
		return now + clockOffset;
	}

	/** Not moved by {@link #moveClock(long)}. */
	@Override public long elapsedMillis() {
		return now;
	}

	/** Moves the clock forward or back, as when the user sets the clock of the computer. The
	 *  jobs keep their delays: they run when {@link #advance(long)} reaches them. */
	public void moveClock(long millis) {
		clockOffset += millis;
	}

	/** @return Whether this is called from a job, which runs within advance(). */
	@Override public boolean isEngineThread() {
		return running;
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
	 *
	 * @throws IllegalStateException If called from a job: the real executor never runs a job
	 *     within another.
	 */
	public void advance(long millis) {
		if(millis < 0)
			throw new IllegalArgumentException("Negative: " + millis);
		if(running)
			throw new IllegalStateException("advance() called from a job");
		long end = plus(now, millis);
		running = true;
		try {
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
		} finally {
			running = false;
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

	/** @return a + b, or Long.MAX_VALUE instead of overflowing. */
	private static long plus(long a, long b) {
		long sum = a + b;
		return sum < a ? Long.MAX_VALUE : sum;
	}
}
