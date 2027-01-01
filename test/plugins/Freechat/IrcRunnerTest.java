/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.Timeout;

import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.store.SettingsFile;
import plugins.Freechat.ui.IrcSettings;
import plugins.Freechat.ui.IrcStatus;

/**
 * The IRC server of the plugin on real sockets of the loopback address, its settings and its
 * status. No test uses the usual port of IRC, which the machine may use.
 */
public final class IrcRunnerTest {

	@Rule public final Timeout timeout = new Timeout(60, TimeUnit.SECONDS);
	@Rule public final TemporaryFolder folder = new TemporaryFolder();

	private final FakeChatService service = new FakeChatService();
	private File directory;
	private SettingsFile settingsFile;
	private IrcRunner runner;
	private ServerSocket blocker;

	@Before public void setUp() throws IOException {
		directory = folder.newFolder();
		settingsFile = new SettingsFile(directory);
	}

	@After public void stop() throws IOException {
		if(runner != null)
			runner.stop();
		if(blocker != null)
			blocker.close();
	}

	/** @return A port which was free a moment ago. */
	static int freePort() throws IOException {
		try(ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			return socket.getLocalPort();
		}
	}

	/** @return Whether a client can connect to the port of the loopback address. */
	static boolean listens(int port) {
		try(Socket socket = new Socket()) {
			socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
			return true;
		} catch(IOException e) {
			return false;
		}
	}

	/** A runner whose saved settings are these. */
	private IrcRunner runner(boolean enabled, int port) throws IOException {
		settingsFile.writeIrc(new IrcSettings(enabled, port));
		runner = new IrcRunner(service, settingsFile);
		return runner;
	}

	private void assertRunning(int port) {
		IrcStatus status = runner.get();
		assertEquals(status.toString(), IrcStatus.State.RUNNING, status.getState());
		assertEquals(InetAddress.getLoopbackAddress().getHostAddress(), status.getAddress());
		assertEquals(port, status.getPort());
		assertTrue(listens(port));
	}

	@Test
	public void testDefaultSettings() {
		runner = new IrcRunner(service, settingsFile);
		assertEquals(IrcSettings.DEFAULT, runner.getIrcSettings());
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		// Off until the user turns it on.
		runner.start();
		assertEquals(IrcStatus.State.DISABLED, runner.get().getState());
	}

	@Test
	public void testRunning() throws IOException {
		int port = freePort();
		runner(true, port).start();
		assertEquals(new IrcSettings(true, port), runner.getIrcSettings());
		assertRunning(port);

		runner.stop();
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		assertFalse(listens(port));
	}

	@Test
	public void testDisabled() throws IOException {
		int port = freePort();
		runner(false, port).start();
		assertEquals(IrcStatus.State.DISABLED, runner.get().getState());
		assertFalse(listens(port));
	}

	@Test
	public void testPortInUse() throws IOException {
		blocker = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		int port = blocker.getLocalPort();
		runner(true, port).start();
		IrcStatus status = runner.get();
		assertEquals(IrcStatus.State.FAILED, status.getState());
		assertEquals(port, status.getPort());
		assertNull(status.getAddress());
		assertFalse(status.getReason().isEmpty());

		// Saving the same settings once the port is free tries again.
		blocker.close();
		runner.setIrcSettings(new IrcSettings(true, port));
		assertRunning(port);
	}

	@Test
	public void testChangePort() throws IOException {
		int first = freePort();
		runner(true, first).start();
		int second = freePort();
		runner.setIrcSettings(new IrcSettings(true, second));
		assertRunning(second);
		assertFalse(listens(first));
		assertEquals(new IrcSettings(true, second), runner.getIrcSettings());
		assertEquals(new IrcSettings(true, second), new SettingsFile(directory).readIrc());
	}

	@Test
	public void testTurnOffAndOn() throws IOException {
		int port = freePort();
		runner(true, port).start();
		runner.setIrcSettings(new IrcSettings(false, port));
		assertEquals(IrcStatus.State.DISABLED, runner.get().getState());
		assertFalse(listens(port));
		assertEquals(new IrcSettings(false, port), new SettingsFile(directory).readIrc());

		runner.setIrcSettings(new IrcSettings(true, port));
		assertRunning(port);
	}

	@Test
	public void testSameSettingsKeepTheServer() throws IOException {
		int port = freePort();
		runner(true, port).start();
		IrcStatus before = runner.get();
		try(Socket client = new Socket(InetAddress.getLoopbackAddress(), port)) {
			runner.setIrcSettings(new IrcSettings(true, port));
			assertSame(before, runner.get());
			// The client is still connected: the server never closed it.
			client.setSoTimeout(200);
			try {
				assertTrue(client.getInputStream().read() != -1);
			} catch(SocketTimeoutException e) {
				// Nothing to read, and still open.
			}
		}
	}

	@Test
	public void testSettingsBeforeStartApplyAtTheStart() throws IOException {
		int first = freePort();
		runner(true, first);
		int second = freePort();
		runner.setIrcSettings(new IrcSettings(true, second));
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		assertFalse(listens(second));
		runner.start();
		assertRunning(second);
	}

	@Test
	public void testNothingStartsOnceStopped() throws IOException {
		int port = freePort();
		runner(true, port);
		runner.stop();
		runner.start();
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		runner.setIrcSettings(new IrcSettings(true, port));
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		assertFalse(listens(port));
		// Saved for the next start.
		assertEquals(new IrcSettings(true, port), new SettingsFile(directory).readIrc());
	}

	@Test
	public void testSettingsNotSavedChangeNothing() throws IOException {
		int port = freePort();
		runner(true, port).start();
		assertTrue(new File(directory, "settings.sfs").delete());
		assertTrue(directory.delete());
		try {
			runner.setIrcSettings(new IrcSettings(false, port));
			fail();
		} catch(IOException e) {
			// Expected.
		}
		assertEquals(new IrcSettings(true, port), runner.getIrcSettings());
		assertRunning(port);
	}

	@Test
	public void testUnreadableSettingsUseTheDefaultsAndSaySo() throws IOException {
		Files.write(new File(directory, "settings.sfs").toPath(),
			"garbage\n".getBytes(StandardCharsets.UTF_8));
		runner = new IrcRunner(service, settingsFile);
		assertEquals(IrcSettings.DEFAULT, runner.getIrcSettings());
		String problem = runner.get().getSettingsProblem();
		assertTrue(problem, problem.contains("settings.sfs"));
		// Saving them again ends the problem; not started, so port 6667 is never opened.
		runner.setIrcSettings(new IrcSettings(false, 7000));
		assertNull(runner.get().getSettingsProblem());
		assertEquals(new IrcSettings(false, 7000), new SettingsFile(directory).readIrc());
	}

	@Test
	public void testClientsAreToldWhenTheSettingsChange() throws IOException {
		int first = freePort();
		runner(true, first).start();
		try(Socket client = new Socket(InetAddress.getLoopbackAddress(), first)) {
			client.setSoTimeout(10000);
			BufferedReader in = new BufferedReader(new InputStreamReader(
				client.getInputStream(), StandardCharsets.UTF_8));
			// Once the server answers, it accepted the client.
			client.getOutputStream().write("CAP LS 302\r\n".getBytes(StandardCharsets.UTF_8));
			String answer = in.readLine();
			assertTrue(answer, answer.contains(" CAP * LS "));
			runner.setIrcSettings(new IrcSettings(true, freePort()));
			StringBuilder received = new StringBuilder();
			try {
				for(String line = in.readLine(); line != null; line = in.readLine())
					received.append(line).append('\n');
			} catch(IOException e) {
				// Reset once closed.
			}
			assertTrue(received.toString(), received.toString().contains(
				"ERROR :Closing link: Freechat's IRC settings changed\n"));
		}
	}

	@Test
	public void testStartWhichThrowsFails() throws IOException {
		FakeChatService broken = new FakeChatService() {
			@Override public synchronized void addListener(ChatListener listener) {
				throw new IllegalStateException("No listener");
			}
		};
		int port = freePort();
		settingsFile.writeIrc(new IrcSettings(true, port));
		runner = new IrcRunner(broken, settingsFile);
		runner.start();
		IrcStatus status = runner.get();
		assertEquals(IrcStatus.State.FAILED, status.getState());
		assertEquals("No listener", status.getReason());
		assertFalse(listens(port));
		// The port was closed again.
		new ServerSocket(port, 1, InetAddress.getLoopbackAddress()).close();
	}

	@Test
	public void testStopWhichThrowsStillRestarts() throws IOException {
		FakeChatService broken = new FakeChatService() {
			@Override public synchronized void removeListener(ChatListener listener) {
				throw new IllegalStateException("Cannot remove");
			}
		};
		int first = freePort();
		settingsFile.writeIrc(new IrcSettings(true, first));
		runner = new IrcRunner(broken, settingsFile);
		runner.start();
		int second = freePort();
		runner.setIrcSettings(new IrcSettings(true, second));
		assertRunning(second);
		assertFalse(listens(first));
	}

	/**
	 * A service on which the server starts slowly once armed, so that saves and stops overlap.
	 * {@link #starting} opens when a slow start begins.
	 */
	private static final class SlowStart extends FakeChatService {
		private final long delayMillis;
		volatile boolean armed = false;
		final CountDownLatch starting = new CountDownLatch(1);

		SlowStart(long delayMillis) {
			this.delayMillis = delayMillis;
		}

		@Override public void addListener(ChatListener listener) {
			if(armed) {
				starting.countDown();
				try {
					Thread.sleep(delayMillis);
				} catch(InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			super.addListener(listener);
		}
	}

	/** Asserts that all is stopped and the file holds the settings in use, without leftovers. */
	private void assertStoppedAndSaved(int... ports) throws IOException {
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		for(int port : ports)
			assertFalse(Integer.toString(port), listens(port));
		assertEquals(runner.getIrcSettings(), new SettingsFile(directory).readIrc());
		String[] names = directory.list();
		assertEquals(Arrays.toString(names), 1, names.length);
		assertEquals("settings.sfs", names[0]);
	}

	@Test
	public void testSaveRacingStop() throws Exception {
		SlowStart slow = new SlowStart(300);
		int first = freePort();
		int second = freePort();
		settingsFile.writeIrc(new IrcSettings(true, first));
		runner = new IrcRunner(slow, settingsFile);
		runner.start();
		slow.armed = true;
		final List<Throwable> failures = new CopyOnWriteArrayList<Throwable>();
		Thread save = new Thread(() -> {
			try {
				runner.setIrcSettings(new IrcSettings(true, second));
			} catch(Throwable e) {
				failures.add(e);
			}
		});
		save.start();
		// The save is restarting the server on the second port: stop now.
		slow.starting.await();
		runner.stop();
		save.join();
		assertTrue(failures.toString(), failures.isEmpty());
		assertEquals(new IrcSettings(true, second), runner.getIrcSettings());
		assertStoppedAndSaved(first, second);
	}

	@Test
	public void testConcurrentSavesThenStop() throws Exception {
		SlowStart slow = new SlowStart(10);
		final int[] ports = { freePort(), freePort(), freePort() };
		settingsFile.writeIrc(new IrcSettings(true, ports[0]));
		runner = new IrcRunner(slow, settingsFile);
		runner.start();
		slow.armed = true;
		final List<Throwable> failures = new CopyOnWriteArrayList<Throwable>();
		List<Thread> threads = new ArrayList<Thread>();
		for(int t = 0; t < 8; t++) {
			final int thread = t;
			threads.add(new Thread(() -> {
				try {
					for(int i = 0; i < 5; i++) {
						runner.setIrcSettings(new IrcSettings((thread + i) % 3 != 0,
							ports[(thread + i) % ports.length]));
					}
				} catch(Throwable e) {
					failures.add(e);
				}
			}));
		}
		for(Thread thread : threads)
			thread.start();
		for(Thread thread : threads)
			thread.join();
		assertTrue(failures.toString(), failures.isEmpty());
		IrcStatus status = runner.get();
		IrcSettings last = runner.getIrcSettings();
		if(last.isEnabled())
			assertRunning(last.getPort());
		else
			assertEquals(status.toString(), IrcStatus.State.DISABLED, status.getState());
		runner.stop();
		assertStoppedAndSaved(ports);
	}

	@Test
	public void testReason() {
		assertEquals("Address already in use",
			IrcRunner.reason(new IOException("Address already in use")));
		assertEquals("IOException", IrcRunner.reason(new IOException()));
		assertEquals("IOException", IrcRunner.reason(new IOException("")));
	}
}
