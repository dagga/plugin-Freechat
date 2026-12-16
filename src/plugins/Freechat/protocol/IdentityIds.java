/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import freenet.support.Base64;
import freenet.support.IllegalBase64Exception;

/**
 * Validation of the ID of a Web of Trust identity, as found in the {@code Seen.<j>} entries of
 * an edition (sections 4.2 and 6.1 of doc/protocol.md).
 *
 * WoT's ID is the routing key of the identity's request URI (32 bytes, the hash of its public
 * key) encoded with fred's {@link Base64}, whose alphabet ends with {@code ~} and {@code -}
 * instead of {@code +} and {@code /}, without padding: 43 characters. See
 * {@code plugins.WebOfTrust.Identity.IdentityID} in the WoT plugin.
 */
public final class IdentityIds {

	/** Length of an ID in characters. */
	public static final int LENGTH = 43;

	/** Length of the routing key which an ID encodes, in bytes. */
	public static final int ROUTING_KEY_LENGTH = 32;

	private IdentityIds() {}

	/**
	 * True if the string is an ID as WoT writes it. Besides the length and the alphabet, the
	 * encoding must be canonical: the 43rd character carries 2 unused bits, which must be zero,
	 * so that one identity has a single ID and two different strings are never the same
	 * member.
	 */
	public static boolean isValid(String id) {
		if(id == null || id.length() != LENGTH)
			return false;
		for(int i = 0; i < LENGTH; i++) {
			if(!isInAlphabet(id.charAt(i)))
				return false;
		}
		try {
			byte[] routingKey = Base64.decode(id);
			return routingKey.length == ROUTING_KEY_LENGTH && Base64.encode(routingKey).equals(id);
		} catch(IllegalBase64Exception e) {
			return false;
		}
	}

	private static boolean isInAlphabet(char c) {
		return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
			|| c == '~' || c == '-';
	}
}
