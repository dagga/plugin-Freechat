/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.util.PriorityQueue;

import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.transport.Cancellable;

/**
 * An executor with a clock of its own, which jumps from one job to the next: a run of hours takes
 * less than a second. For the plan, and for the tests. Not thread-safe.
 */
final class SimulatedExecutor implements EngineExecutor {

	private static final class Job implements Comparable<Job> {
		final Runnable runnable;
		final long time;
		final long order;
		boolean cancelled = false;

		Job(Runnable runnable, long time, long order) {
			this.runnable = runnable;
			this.time = time;
			this.order = order;
		}

		@Override public int compareTo(Job other) {
			return time != other.time ? Long.compare(time, other.time)
				: Long.compare(order, other.order);
		}
	}

	private final PriorityQueue<Job> jobs = new PriorityQueue<Job>();
	private long now;
	private long nextOrder = 0;
	private boolean running = false;
	private boolean shutdown = false;

	SimulatedExecutor(long startMillis) {
		now = startMillis;
	}

	/** Runs the jobs until none is left, {@link #shutdown()}, or the given time is reached. */
	void runUntil(long endMillis) {
		while(!shutdown && !jobs.isEmpty() && jobs.peek().time <= endMillis) {
			Job job = jobs.poll();
			if(job.cancelled)
				continue;
			now = job.time;
			running = true;
			try {
				job.runnable.run();
			} finally {
				running = false;
			}
		}
	}

	@Override public void execute(Runnable job) {
		schedule(job, 0);
	}

	@Override public Cancellable schedule(Runnable runnable, long delayMillis) {
		if(delayMillis < 0)
			throw new IllegalArgumentException("Negative delay: " + delayMillis);
		final Job job = new Job(runnable, now + delayMillis, nextOrder++);
		if(!shutdown)
			jobs.add(job);
		return new Cancellable() {
			@Override public void cancel() {
				job.cancelled = true;
			}
		};
	}

	@Override public long currentTimeMillis() {
		return now;
	}

	@Override public boolean isEngineThread() {
		return running;
	}

	@Override public void shutdown() {
		shutdown = true;
		jobs.clear();
	}
}
