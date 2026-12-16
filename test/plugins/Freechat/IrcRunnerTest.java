/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.ui.IrcStatus;

/** The IRC server of the plugin on real sockets of the loopback address, and its status. */
public final class IrcRunnerTest {

	@Rule public final Timeout timeout = new Timeout(60, TimeUnit.SECONDS);

	private final FakeChatService service = new FakeChatService();
	private IrcRunner runner;
	private ServerSocket blocker;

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

	@Test
	public void testStoppedBeforeStart() {
		runner = new IrcRunner(service, 6667);
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
	}

	@Test
	public void testRunning() throws IOException {
		int port = freePort();
		runner = new IrcRunner(service, port);
		runner.start();
		IrcStatus status = runner.get();
		assertEquals(IrcStatus.State.RUNNING, status.getState());
		assertEquals(InetAddress.getLoopbackAddress().getHostAddress(), status.getAddress());
		assertEquals(port, status.getPort());
		assertTrue(listens(port));

		runner.stop();
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		assertFalse(listens(port));
	}

	@Test
	public void testPortInUse() throws IOException {
		blocker = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		int port = blocker.getLocalPort();
		runner = new IrcRunner(service, port);
		runner.start();
		IrcStatus status = runner.get();
		assertEquals(IrcStatus.State.FAILED, status.getState());
		assertEquals(port, status.getPort());
		assertNull(status.getAddress());
		assertFalse(status.getReason().isEmpty());
		// Nothing runs, so stopping is harmless.
		runner.stop();
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
	}

	@Test
	public void testNothingStartsOnceStopped() throws IOException {
		int port = freePort();
		runner = new IrcRunner(service, port);
		runner.stop();
		runner.start();
		assertEquals(IrcStatus.State.STOPPED, runner.get().getState());
		assertFalse(listens(port));
	}

	@Test
	public void testInvalidPort() {
		for(int port : new int[] { -1, 0, 65536 }) {
			try {
				new IrcRunner(service, port);
				fail("Accepted " + port);
			} catch(IllegalArgumentException e) {
				// Expected.
			}
		}
	}

	@Test
	public void testReason() {
		assertEquals("Address already in use",
			IrcRunner.reason(new IOException("Address already in use")));
		assertEquals("IOException", IrcRunner.reason(new IOException()));
		assertEquals("IOException", IrcRunner.reason(new IOException("")));
	}
}
