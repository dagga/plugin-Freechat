/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

import freenet.keys.FreenetURI;
import freenet.support.Base64;

public final class IdentityIdsTest {

	/** The request URI of a WoT identity, from the seed identities of WoT. */
	private static final String REQUEST_URI = "USK@QeTBVWTwBldfI-lrF~xf0nqFVDdQoSUghT~PvhyJ1NE,"
		+ "OjEywGD063La2H-IihD7iYtZm3rC0BP6UTvvwyF5Zh4,AQACAAE/WebOfTrust/1";

	@Test
	public void testAcceptsTheIdOfAnIdentity() throws Exception {
		String id = Base64.encode(new FreenetURI(REQUEST_URI).getRoutingKey());
		assertEquals("QeTBVWTwBldfI-lrF~xf0nqFVDdQoSUghT~PvhyJ1NE", id);
		assertTrue(IdentityIds.isValid(id));
	}

	@Test
	public void testAcceptsRandomRoutingKeys() {
		Random random = new Random(1);
		for(int i = 0; i < 1000; i++) {
			String id = ProtocolTestData.randomId(random);
			assertEquals(IdentityIds.LENGTH, id.length());
			assertTrue(id, IdentityIds.isValid(id));
		}
		byte[] zeros = new byte[IdentityIds.ROUTING_KEY_LENGTH];
		assertTrue(IdentityIds.isValid(Base64.encode(zeros)));
	}

	@Test
	public void testRefusesInvalidIds() {
		String valid = "QeTBVWTwBldfI-lrF~xf0nqFVDdQoSUghT~PvhyJ1NE";
		assertFalse(IdentityIds.isValid(null));
		assertFalse(IdentityIds.isValid(""));
		assertFalse(IdentityIds.isValid(valid.substring(1)));
		assertFalse(IdentityIds.isValid(valid + "A"));
		assertFalse(IdentityIds.isValid(valid + "="));
		// The alphabet of standard Base64 instead of fred's.
		assertFalse(IdentityIds.isValid(valid.replace('~', '+')));
		assertFalse(IdentityIds.isValid(valid.replace('-', '/')));
		assertFalse(IdentityIds.isValid(valid.replace('Q', '=')));
		assertFalse(IdentityIds.isValid(valid.replace('Q', ' ')));
		assertFalse(IdentityIds.isValid(valid.replace('Q', '\u00e9')));
		assertFalse(IdentityIds.isValid(valid.replace('Q', '\u0100')));
	}

	/** The last character carries 2 bits beyond the 256 of the key: they must be zero. */
	@Test
	public void testRefusesANonCanonicalEncoding() {
		String valid = "QeTBVWTwBldfI-lrF~xf0nqFVDdQoSUghT~PvhyJ1NE";
		// 'E' is 4 = 000100: its 2 low bits are zero. 'F' decodes to the same key.
		String sameKey = valid.substring(0, 42) + "F";
		assertFalse(IdentityIds.isValid(sameKey));
	}
}
