/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.transport.Cancellable;

/**
 * Runs every job of the room engine, one at a time and in order, on a single thread.
 *
 * The engine's state is touched only by these jobs, so it needs no lock. The callbacks of the
 * transport and of WoT, which arrive on fred's threads or even on the caller's thread, only hand
 * a job to {@link #execute(Runnable)}: they never touch the engine's state themselves, and the
 * engine never holds a lock which a callback could wait for.
 *
 * {@link SingleThreadExecutor} is the implementation for a running node; the tests use a manual
 * one, whose clock they move themselves.
 */
public interface EngineExecutor {

	/**
	 * Runs the job as soon as the jobs before it have run. A job which throws is logged, and does
	 * not stop the jobs after it. Does nothing once {@link #shutdown()} was called.
	 */
	void execute(Runnable job);

	/**
	 * Runs the job once, at least delayMillis after now, unless it is cancelled before.
	 * Cancelling it from a job of this executor guarantees that it does not run. Once
	 * {@link #shutdown()} was called, nothing is scheduled and the returned Cancellable does
	 * nothing.
	 *
	 * @param delayMillis 0 or more.
	 */
	Cancellable schedule(Runnable job, long delayMillis);

	/** @return The time in ms since 1970, the clock of every delay of the engine. */
	long currentTimeMillis();

	/**
	 * Drops the jobs which have not run yet and refuses new ones. A job which runs at the time
	 * of the call may finish. To be called from the plugin's {@code terminate()}, after the
	 * transport's, so that no callback queues a job afterwards.
	 */
	void shutdown();
}
