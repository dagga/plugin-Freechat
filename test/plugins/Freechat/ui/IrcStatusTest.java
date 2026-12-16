/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import org.junit.Test;

public final class IrcStatusTest {

	@Test
	public void testRunning() {
		IrcStatus status = IrcStatus.running("127.0.0.1", 6667);
		assertEquals(IrcStatus.State.RUNNING, status.getState());
		assertEquals("127.0.0.1", status.getAddress());
		assertEquals(6667, status.getPort());
		assertNull(status.getReason());
		assertEquals("IRC server listening on 127.0.0.1:6667", status.toString());
	}

	@Test
	public void testFailed() {
		IrcStatus status = IrcStatus.failed(6667, "Address already in use");
		assertEquals(IrcStatus.State.FAILED, status.getState());
		assertNull(status.getAddress());
		assertEquals(6667, status.getPort());
		assertEquals("Address already in use", status.getReason());
	}

	@Test
	public void testStopped() {
		IrcStatus status = IrcStatus.stopped();
		assertEquals(IrcStatus.State.STOPPED, status.getState());
		assertNull(status.getAddress());
		assertEquals(0, status.getPort());
		assertNull(status.getReason());
	}

	@Test
	public void testDisabled() {
		IrcStatus status = IrcStatus.disabled();
		assertEquals(IrcStatus.State.DISABLED, status.getState());
		assertNull(status.getAddress());
		assertEquals(0, status.getPort());
		assertNull(status.getReason());
	}

	@Test
	public void testSettingsProblem() {
		IrcStatus running = IrcStatus.running("127.0.0.1", 6667);
		assertNull(running.getSettingsProblem());
		IrcStatus status = running.withSettingsProblem("damaged");
		assertEquals("damaged", status.getSettingsProblem());
		assertEquals(IrcStatus.State.RUNNING, status.getState());
		assertEquals("127.0.0.1", status.getAddress());
		assertEquals(6667, status.getPort());
		assertEquals("damaged", IrcStatus.disabled().withSettingsProblem("damaged")
			.getSettingsProblem());
		assertNull(IrcStatus.disabled().getSettingsProblem());
	}

	@Test
	public void testInvalid() {
		for(int port : new int[] { 0, 65536 }) {
			try {
				IrcStatus.running("127.0.0.1", port);
				fail("Accepted " + port);
			} catch(IllegalArgumentException e) {
				// Expected.
			}
		}
		try {
			IrcStatus.running(null, 6667);
			fail();
		} catch(NullPointerException e) {
			// Expected.
		}
		try {
			IrcStatus.failed(6667, null);
			fail();
		} catch(NullPointerException e) {
			// Expected.
		}
	}
}
