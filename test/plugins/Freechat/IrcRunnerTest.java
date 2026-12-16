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

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.Timeout;

import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.store.IrcSettings;
import plugins.Freechat.store.SettingsFile;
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
	public void testReason() {
		assertEquals("Address already in use",
			IrcRunner.reason(new IOException("Address already in use")));
		assertEquals("IOException", IrcRunner.reason(new IOException()));
		assertEquals("IOException", IrcRunner.reason(new IOException("")));
	}
}
