/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import plugins.Freechat.transport.Cancellable;

/** The fake which the tests of the engine rely on must itself be right. */
public final class ManualExecutorTest {

	private final ManualExecutor executor = new ManualExecutor();
	private final List<String> log = new ArrayList<String>();

	private Runnable record(final String name) {
		return new Runnable() {
			@Override public void run() {
				log.add(name + "@" + (executor.currentTimeMillis() - ManualExecutor.START));
			}
		};
	}

	@Test public void runsJobsAtTheirTimeInOrder() {
		executor.schedule(record("b"), 20);
		executor.schedule(record("a"), 10);
		executor.schedule(record("c"), 20);
		executor.execute(record("now"));
		assertEquals(4, executor.pendingCount());
		assertEquals(0, executor.delayToNext());
		executor.advance(15);
		assertEquals("[now@0, a@10]", log.toString());
		assertEquals(15, executor.currentTimeMillis() - ManualExecutor.START);
		assertEquals(5, executor.delayToNext());
		executor.advance(100);
		assertEquals("[now@0, a@10, b@20, c@20]", log.toString());
		assertEquals(-1, executor.delayToNext());
	}

	@Test public void runsJobsWhichJobsQueueWithinTheSameAdvance() {
		executor.schedule(new Runnable() {
			@Override public void run() {
				executor.execute(record("queued"));
				executor.schedule(record("later"), 30);
			}
		}, 10);
		executor.advance(50);
		assertEquals("[queued@10, later@40]", log.toString());
	}

	@Test public void doesNotRunCancelledOrShutDownJobs() {
		Cancellable cancelled = executor.schedule(record("cancelled"), 10);
		executor.schedule(record("kept"), 10);
		cancelled.cancel();
		executor.advance(10);
		executor.schedule(record("dropped"), 10);
		executor.shutdown();
		executor.execute(record("refused"));
		executor.advance(100);
		assertEquals("[kept@10]", log.toString());
		assertEquals(0, executor.pendingCount());
	}

	@Test public void knowsWhetherAJobRuns() {
		final List<Boolean> seen = new ArrayList<Boolean>();
		executor.execute(new Runnable() {
			@Override public void run() {
				seen.add(executor.isEngineThread());
			}
		});
		assertFalse(executor.isEngineThread());
		executor.runReady();
		assertEquals("[true]", seen.toString());
	}

	@Test(expected = IllegalStateException.class) public void refusesToAdvanceFromAJob() {
		executor.execute(new Runnable() {
			@Override public void run() {
				executor.runReady();
			}
		});
		executor.runReady();
	}

	@Test public void aHugeDelayNeverFallsDue() {
		executor.schedule(record("never"), Long.MAX_VALUE);
		executor.advance(365L * 24 * 3600 * 1000);
		assertEquals("[]", log.toString());
		assertEquals(1, executor.pendingCount());
	}
}
