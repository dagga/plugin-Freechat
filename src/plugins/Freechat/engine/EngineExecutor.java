/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import plugins.Freechat.transport.Cancellable;

/**
 * Runs every job of the room engine, one at a time, on a single thread.
 *
 * The engine's state is touched only by these jobs, so it needs no lock. The callbacks of the
 * transport and of WoT, which arrive on fred's threads or even on the caller's thread, only hand
 * a job to {@link #execute(Runnable)}: they never touch the engine's state themselves, and the
 * engine never holds a lock which a callback could wait for.
 *
 * <b>Order:</b> jobs run in the order of their due time; a job given to {@link #execute(Runnable)}
 * is due at once; jobs due at the same time run in the order they were given. So a delayed job
 * which fell due while another job ran may run before a job given to execute() afterwards.
 *
 * <b>Clocks:</b> {@link #currentTimeMillis()} is the wall clock, but a delay may be measured on
 * another clock, which on some systems stops while the computer sleeps. A delayed job may thus
 * run later than its delay says. The wall clock also moves when the user or NTP sets it, which is
 * common just after the start of a node: a job which must know whether something is due, or how
 * long ago something happened in the session, compares times of {@link #elapsedMillis()}. Those of
 * currentTimeMillis() are for what is published, stored, or compared with a time read.
 *
 * {@link SingleThreadExecutor} is the implementation for a running node; the tests use a manual
 * one, whose clock they move themselves and whose jobs take no time.
 */
public interface EngineExecutor {

	/**
	 * Runs the job as soon as possible, after the jobs due before it, see the order above. A job
	 * which throws is logged, and does not stop the jobs after it. Does nothing once
	 * {@link #shutdown()} was called.
	 *
	 * @throws NullPointerException If job is null.
	 */
	void execute(Runnable job);

	/**
	 * Runs the job once, at least delayMillis after now, unless it is cancelled before.
	 *
	 * Cancelling it from a job of this executor guarantees that it does not run. From another
	 * thread, a cancel is only best effort: the job may be running already, or about to. Once
	 * {@link #shutdown()} was called, nothing is scheduled and the returned Cancellable does
	 * nothing.
	 *
	 * @param delayMillis 0 or more.
	 * @throws NullPointerException If job is null.
	 */
	Cancellable schedule(Runnable job, long delayMillis);

	/** @return The time in ms since 1970, by the clock of the computer, which may be set. */
	long currentTimeMillis();

	/**
	 * The clock on which the delays of {@link #schedule(Runnable, long)} are measured, from any
	 * origin: it never moves back, and does not follow a change of the wall clock. By default the
	 * wall clock, for an executor whose wall clock is never set.
	 *
	 * @return A time in ms, only to compare with others of this method in the same session.
	 */
	default long elapsedMillis() {
		return currentTimeMillis();
	}

	/** @return Whether the calling thread is the one which runs the jobs, within a job. */
	boolean isEngineThread();

	/**
	 * Drops the jobs which have not run yet, refuses new ones, and waits for the job which runs at
	 * the time of the call, up to {@link #SHUTDOWN_WAIT} ms: once this returns, the engine does not
	 * write the state files any more, unless the job did not finish in time, which is logged. The
	 * running job is not interrupted. Called from a job, this does not wait, since that job is the
	 * running one.
	 *
	 * To be called from the plugin's {@code terminate()}, after the transport's, so that no
	 * callback queues a job afterwards, and before the state store is closed.
	 */
	void shutdown();

	/** The longest time which {@link #shutdown()} waits for the running job, in ms. */
	long SHUTDOWN_WAIT = 10 * 1000;
}
