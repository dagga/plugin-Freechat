/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.MalformedURLException;

import org.junit.Test;

import freenet.keys.FreenetURI;
import freenet.keys.USK;

public final class RoomKeysTest {

	private final TestIdentity identity = new TestIdentity(1);

	@Test
	public void testRequestURIIsTheSSKOfTheEdition() {
		FreenetURI uri = RoomKeys.editionRequestURI(identity.requestURI, "hyphanet", 42);
		assertEquals("SSK", uri.getKeyType());
		assertEquals("freechat-hyphanet-42", uri.getDocName());
		assertEquals(0, uri.listMetaStrings().size());
		assertArrayEquals(identity.requestURI.getRoutingKey(), uri.getRoutingKey());
		assertArrayEquals(identity.requestURI.getCryptoKey(), uri.getCryptoKey());
		assertArrayEquals(identity.requestURI.getExtra(), uri.getExtra());
	}

	@Test
	public void testRoomUSK() {
		FreenetURI uri = RoomKeys.roomUSK(identity.requestURI, "hyphanet", 42);
		String keys = identity.requestURI.toString().split("/")[0].substring("USK@".length());
		assertEquals("USK@" + keys + "/freechat-hyphanet/42", uri.toString());
	}

	/** Fred requests edition N of the protocol's USK at the SSK which the transport uses. */
	@Test
	public void testFredMapsTheUSKEditionToTheSameSSK() throws MalformedURLException {
		USK usk = USK.create(RoomKeys.roomUSK(identity.requestURI, "hyphanet", 0));
		assertEquals(RoomKeys.editionRequestURI(identity.requestURI, "hyphanet", 42),
			usk.getSSK(42).getURI());
		FreenetURI uri = RoomKeys.editionRequestURI(identity.requestURI, "hyphanet", 42);
		assertEquals(RoomKeys.roomUSK(identity.requestURI, "hyphanet", 42), uri.uskForSSK());
	}

	/** The edition inserted with the insert URI is the one requested with the request URI. */
	@Test
	public void testInsertURIMatchesTheRequestURI() throws MalformedURLException {
		FreenetURI insert = RoomKeys.editionInsertURI(identity.insertURI, "hyphanet", 42);
		assertEquals("SSK", insert.getKeyType());
		assertEquals("freechat-hyphanet-42", insert.getDocName());
		assertEquals(RoomKeys.editionRequestURI(identity.requestURI, "hyphanet", 42),
			insert.deriveRequestURIFromInsertURI());
	}

	@Test
	public void testDocNameEditionAndPathOfTheIdentityAreIgnored() throws MalformedURLException {
		FreenetURI withPath = new FreenetURI(identity.requestURI.toString() + "/some/path");
		FreenetURI ssk = identity.requestURI.sskForUSK();
		FreenetURI expected = RoomKeys.editionRequestURI(identity.requestURI, "room", 7);
		assertEquals(expected, RoomKeys.editionRequestURI(withPath, "room", 7));
		assertEquals(expected, RoomKeys.editionRequestURI(ssk, "room", 7));
		assertEquals(expected,
			RoomKeys.editionRequestURI(identity.requestURI.setSuggestedEdition(99), "room", 7));
	}

	@Test
	public void testRoomsAndEditionsHaveDistinctKeys() {
		assertNotEquals(RoomKeys.editionRequestURI(identity.requestURI, "a-1", 2),
			RoomKeys.editionRequestURI(identity.requestURI, "a", 12));
		assertNotEquals(RoomKeys.editionRequestURI(identity.requestURI, "room", 1),
			RoomKeys.editionRequestURI(identity.requestURI, "room", 10));
		assertNotEquals(RoomKeys.editionRequestURI(identity.requestURI, "room", 1),
			RoomKeys.editionRequestURI(new TestIdentity(2).requestURI, "room", 1));
	}

	@Test
	public void testRoomNames() {
		assertTrue(RoomKeys.isValidRoomName("a"));
		assertTrue(RoomKeys.isValidRoomName("hyphanet_dev-2"));
		assertTrue(RoomKeys.isValidRoomName("abcdefghijklmnopqrstuvwxyz012345"));
		assertFalse(RoomKeys.isValidRoomName(null));
		assertFalse(RoomKeys.isValidRoomName(""));
		assertFalse(RoomKeys.isValidRoomName("abcdefghijklmnopqrstuvwxyz0123456"));
		assertFalse(RoomKeys.isValidRoomName("Hyphanet"));
		assertFalse(RoomKeys.isValidRoomName("#hyphanet"));
		assertFalse(RoomKeys.isValidRoomName("a/b"));
		assertFalse(RoomKeys.isValidRoomName("a b"));
		assertFalse(RoomKeys.isValidRoomName("café"));
	}

	@Test
	public void testInvalidArgumentsAreRefused() throws MalformedURLException {
		assertRefused(identity.requestURI, "a/b", 0);
		assertRefused(identity.requestURI, "room", -1);
		assertRefused(null, "room", 0);
		assertRefused(new FreenetURI("KSK@freechat"), "room", 0);
		assertRefused(new FreenetURI("CHK@"), "room", 0);
	}

	private static void assertRefused(FreenetURI uri, String room, long edition) {
		try {
			RoomKeys.editionRequestURI(uri, room, edition);
			fail("Accepted " + uri + ", " + room + ", " + edition);
		} catch(IllegalArgumentException e) {
			// Expected
		}
	}
}
