/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Test;

import plugins.Freechat.transport.Cancellable;

public final class SingleThreadExecutorTest {

	private final SingleThreadExecutor executor = new SingleThreadExecutor();

	@After public void shutdown() {
		executor.shutdown();
	}

	private void waitForQueue() throws InterruptedException {
		final CountDownLatch done = new CountDownLatch(1);
		executor.execute(new Runnable() {
			@Override public void run() {
				done.countDown();
			}
		});
		assertTrue(done.await(10, TimeUnit.SECONDS));
	}

	@Test public void runsJobsInOrderOnOneNamedDaemonThread() throws InterruptedException {
		final List<Integer> order = Collections.synchronizedList(new ArrayList<Integer>());
		final List<Thread> threads = Collections.synchronizedList(new ArrayList<Thread>());
		for(int i = 0; i < 100; i++) {
			final int number = i;
			executor.execute(new Runnable() {
				@Override public void run() {
					order.add(number);
					threads.add(Thread.currentThread());
				}
			});
		}
		waitForQueue();
		assertEquals(100, order.size());
		for(int i = 0; i < 100; i++) {
			assertEquals(i, (int) order.get(i));
			assertTrue(threads.get(i) == threads.get(0));
		}
		assertEquals("Freechat engine", threads.get(0).getName());
		assertTrue(threads.get(0).isDaemon());
	}

	@Test public void aThrowingJobDoesNotStopTheNextOnes() throws InterruptedException {
		final AtomicBoolean ran = new AtomicBoolean(false);
		executor.execute(new Runnable() {
			@Override public void run() {
				throw new RuntimeException("Expected by the test");
			}
		});
		executor.execute(new Runnable() {
			@Override public void run() {
				ran.set(true);
			}
		});
		waitForQueue();
		assertTrue(ran.get());
	}

	@Test public void runsADelayedJobAfterItsDelay() throws InterruptedException {
		final CountDownLatch done = new CountDownLatch(1);
		final long start = System.nanoTime();
		executor.schedule(new Runnable() {
			@Override public void run() {
				done.countDown();
			}
		}, 200);
		assertTrue(done.await(10, TimeUnit.SECONDS));
		assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(200));
	}

	/** The job to cancel falls due while another job runs, which then cancels it. */
	@Test public void aCancelFromAJobIsCertainEvenOnceTheJobIsDue() throws InterruptedException {
		final AtomicBoolean ran = new AtomicBoolean(false);
		executor.execute(new Runnable() {
			@Override public void run() {
				Cancellable due = executor.schedule(new Runnable() {
					@Override public void run() {
						ran.set(true);
					}
				}, 10);
				try {
					Thread.sleep(200);
				} catch(InterruptedException e) {
					throw new RuntimeException(e);
				}
				due.cancel();
			}
		});
		waitForQueue();
		Thread.sleep(100);
		waitForQueue();
		assertFalse(ran.get());
	}

	@Test public void refusesJobsAfterShutdown() throws InterruptedException {
		final AtomicBoolean ran = new AtomicBoolean(false);
		Cancellable delayed = executor.schedule(new Runnable() {
			@Override public void run() {
				ran.set(true);
			}
		}, 100);
		executor.shutdown();
		executor.execute(new Runnable() {
			@Override public void run() {
				ran.set(true);
			}
		});
		executor.schedule(new Runnable() {
			@Override public void run() {
				ran.set(true);
			}
		}, 0).cancel();
		delayed.cancel();
		Thread.sleep(300);
		assertFalse(ran.get());
	}

	@Test(expected = IllegalArgumentException.class) public void refusesANegativeDelay() {
		executor.schedule(new Runnable() {
			@Override public void run() {
			}
		}, -1);
	}
}
