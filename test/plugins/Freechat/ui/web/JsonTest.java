/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class JsonTest {

	@Test
	public void testString() {
		assertEquals("\"plain \u00e9\"", Json.string("plain \u00e9"));
		assertEquals("\"\\\"q\\\" \\\\ \\n\\r\\t\\u0001\"", Json.string("\"q\" \\ \n\r\t\u0001"));
		assertEquals("\"\\u003c/script\\u003e \\u0026 \\u2028\"",
			Json.string("</script> & \u2028"));
		assertEquals("\"a\\u2029b\"", Json.string("a\u2029b"));
	}
}
