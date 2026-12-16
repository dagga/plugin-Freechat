/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public final class RoomNameTest {

	@Test
	public void testParseAcceptsChannelAndConvertsToLowerCase() {
		assertEquals("hyphanet", RoomName.parse("#Hyphanet").toString());
		assertEquals("hyphanet", RoomName.parse("hyphanet").toString());
		assertEquals("hyphanet", RoomName.parse("HYPHANET").toString());
		assertEquals("a-b_c-09", RoomName.parse("#A-B_c-09").toString());
		assertEquals("z", RoomName.parse("Z").toString());
	}

	@Test
	public void testLength() {
		String max = "abcdefghijklmnopqrstuvwxyz012345";
		assertEquals(RoomName.MAX_LENGTH, max.length());
		assertEquals(max, RoomName.parse(max).toString());
		assertEquals(max, RoomName.parse("#" + max).toString());
		assertInvalid(max + "6");
		assertInvalid("#" + max + "6");
		assertInvalid("");
		assertInvalid("#");
	}

	@Test
	public void testRefusesOtherCharacters() {
		assertInvalid(null);
		assertInvalid("##hyphanet"); // Only one '#' is the channel prefix.
		assertInvalid("hyph anet");
		assertInvalid("hyphanet ");
		assertInvalid("hyph.anet");
		assertInvalid("hyph#anet");
		assertInvalid("caf\u00e9");
		assertInvalid("\u00c9t\u00e9");
		// String.toLowerCase() would map these to ASCII letters.
		assertInvalid("\u212a"); // Kelvin sign, lower case "k".
		assertInvalid("\u0130stanbul"); // Capital I with dot.
		assertInvalid("room\u0000");
		assertInvalid("&local");
	}

	@Test
	public void testIsValidAcceptsOnlyThePublishedForm() {
		assertTrue(RoomName.isValid("hyphanet"));
		assertTrue(RoomName.isValid("a-b_c-09"));
		assertFalse(RoomName.isValid("#hyphanet"));
		assertFalse(RoomName.isValid("Hyphanet"));
		assertFalse(RoomName.isValid(""));
		assertFalse(RoomName.isValid(null));
		assertFalse(RoomName.isValid("abcdefghijklmnopqrstuvwxyz0123456"));
	}

	@Test
	public void testDocumentName() {
		assertEquals("freechat-hyphanet", RoomName.parse("#Hyphanet").getDocumentName());
	}

	@Test
	public void testEquality() {
		assertEquals(RoomName.parse("#Hyphanet"), RoomName.parse("hyphanet"));
		assertEquals(RoomName.parse("#Hyphanet").hashCode(), RoomName.parse("hyphanet").hashCode());
		assertNotEquals(RoomName.parse("hyphanet"), RoomName.parse("freenet"));
		assertTrue(RoomName.parse("a").compareTo(RoomName.parse("b")) < 0);
	}

	private static void assertInvalid(String input) {
		try {
			RoomName.parse(input);
			fail("Accepted " + input);
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		if(input != null && !input.startsWith("#"))
			assertFalse(RoomName.isValid(input));
	}
}
