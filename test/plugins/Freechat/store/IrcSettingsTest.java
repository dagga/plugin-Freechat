/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public final class IrcSettingsTest {

	@Test
	public void testDefault() {
		assertTrue(IrcSettings.DEFAULT.isEnabled());
		assertEquals(6667, IrcSettings.DEFAULT.getPort());
		assertFalse(IrcSettings.DEFAULT.isPrivilegedPort());
	}

	@Test
	public void testPortRange() {
		assertEquals(1, new IrcSettings(true, 1).getPort());
		assertEquals(65535, new IrcSettings(false, 65535).getPort());
		for(int port : new int[] { -1, 0, 65536 }) {
			try {
				new IrcSettings(true, port);
				fail("Accepted " + port);
			} catch(IllegalArgumentException e) {
				// Expected.
			}
		}
	}

	@Test
	public void testPrivilegedPort() {
		assertTrue(new IrcSettings(true, 194).isPrivilegedPort());
		assertTrue(new IrcSettings(true, 1023).isPrivilegedPort());
		assertFalse(new IrcSettings(true, 1024).isPrivilegedPort());
	}

	@Test
	public void testEquals() {
		assertEquals(new IrcSettings(true, 6667), IrcSettings.DEFAULT);
		assertEquals(IrcSettings.DEFAULT.hashCode(), new IrcSettings(true, 6667).hashCode());
		assertNotEquals(new IrcSettings(false, 6667), IrcSettings.DEFAULT);
		assertNotEquals(new IrcSettings(true, 6668), IrcSettings.DEFAULT);
	}
}
