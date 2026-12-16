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
import java.util.concurrent.atomic.AtomicReference;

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

	@Test public void shutdownDropsPendingJobsAndRefusesNewOnes() throws InterruptedException {
		final AtomicBoolean ran = new AtomicBoolean(false);
		Runnable mark = new Runnable() {
			@Override public void run() {
				ran.set(true);
			}
		};
		final CountDownLatch running = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);
		executor.execute(new Runnable() {
			@Override public void run() {
				running.countDown();
				try {
					release.await();
				} catch(InterruptedException e) {
					throw new RuntimeException(e);
				}
			}
		});
		assertTrue(running.await(10, TimeUnit.SECONDS));
		executor.execute(mark); // Queued behind the running job.
		executor.schedule(mark, 50);
		Thread releaser = new Thread() {
			@Override public void run() {
				try {
					Thread.sleep(200);
				} catch(InterruptedException e) {
					throw new RuntimeException(e);
				}
				release.countDown();
			}
		};
		releaser.start();
		executor.shutdown();
		executor.execute(mark);
		executor.schedule(mark, 0);
		Thread.sleep(300);
		assertFalse(ran.get());
		releaser.join();
	}

	@Test public void shutdownWaitsForTheRunningJobWithoutInterruptingIt()
			throws InterruptedException {
		final CountDownLatch running = new CountDownLatch(1);
		final AtomicBoolean finished = new AtomicBoolean(false);
		final AtomicBoolean interrupted = new AtomicBoolean(false);
		executor.execute(new Runnable() {
			@Override public void run() {
				running.countDown();
				long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300);
				while(System.nanoTime() < end)
					if(Thread.currentThread().isInterrupted())
						interrupted.set(true);
				finished.set(true);
			}
		});
		assertTrue(running.await(10, TimeUnit.SECONDS));
		executor.shutdown();
		assertTrue(finished.get());
		assertFalse(interrupted.get());
	}

	@Test public void shutdownFromAJobDoesNotWaitForItself() throws InterruptedException {
		final CountDownLatch done = new CountDownLatch(1);
		final AtomicBoolean ran = new AtomicBoolean(false);
		executor.execute(new Runnable() {
			@Override public void run() {
				executor.execute(new Runnable() {
					@Override public void run() {
						ran.set(true);
					}
				});
				executor.shutdown();
				done.countDown();
			}
		});
		assertTrue(done.await(5, TimeUnit.SECONDS));
		Thread.sleep(100);
		assertFalse(ran.get());
	}

	@Test public void knowsItsThread() throws InterruptedException {
		final AtomicBoolean inJob = new AtomicBoolean(false);
		final CountDownLatch done = new CountDownLatch(1);
		executor.execute(new Runnable() {
			@Override public void run() {
				inJob.set(executor.isEngineThread());
				done.countDown();
			}
		});
		assertTrue(done.await(10, TimeUnit.SECONDS));
		assertTrue(inJob.get());
		assertFalse(executor.isEngineThread());
	}

	@Test public void runsAtNormalPriorityWhoeverStartsIt() throws InterruptedException {
		final AtomicReference<Integer> priority = new AtomicReference<Integer>();
		Thread low = new Thread() {
			@Override public void run() {
				executor.execute(new Runnable() {
					@Override public void run() {
						priority.set(Thread.currentThread().getPriority());
					}
				});
			}
		};
		low.setPriority(Thread.MIN_PRIORITY);
		low.start();
		low.join();
		waitForQueue();
		assertEquals(Thread.NORM_PRIORITY, (int) priority.get());
	}

	@Test(expected = NullPointerException.class) public void refusesANullJob() {
		executor.execute(null);
	}

	@Test(expected = IllegalArgumentException.class) public void refusesANegativeDelay() {
		executor.schedule(new Runnable() {
			@Override public void run() {
			}
		}, -1);
	}
}
