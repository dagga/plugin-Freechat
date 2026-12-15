/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.util.regex.Pattern;

import freenet.keys.FreenetURI;

/**
 * The keys of the editions of a member in a room, doc/protocol.md section 3, derived from the
 * URIs of its WoT identity.
 *
 * <h3>From a WoT identity to the keys of a room</h3>
 * WoT gives the request URI of an identity as {@code USK@<routing key>,<crypto key>,<extra>/
 * WebOfTrust/<edition>}, and the insert URI of an own identity in the same form with the private
 * routing key. A USK and an SSK with the same keys are the same key pair: only the document name
 * and the edition differ. So the keys of a room keep the routing key, the crypto key and the
 * extra bytes of the identity's URI, and replace the rest:
 * <ul>
 * <li>{@link #roomUSK}: {@code USK@<keys>/freechat-<room>/<edition>}, the key of the protocol;
 * </li>
 * <li>{@link #editionRequestURI} and {@link #editionInsertURI}: {@code SSK@<keys>/
 * freechat-<room>-<edition>}, the single SSK block which holds that edition.</li>
 * </ul>
 * The SSK form is what fred itself requests for edition N of the USK: {@code USK.getSSK(N)} and
 * {@link FreenetURI#sskForUSK()} both append {@code "-" + N} to the document name. Freechat
 * inserts and requests the SSK directly, because:
 * <ul>
 * <li>an insert to a USK URI goes through fred's {@code USKInserter}, which first searches the
 * network for the latest edition, may insert at a later edition than asked, and inserts four
 * date hints after every edition: slow and costly for a chat;</li>
 * <li>a request of a USK URI starts a background USK fetcher in the node, and may follow a
 * redirect: Freechat polls the editions itself (section 6) and never wants a redirect.</li>
 * </ul>
 * The editions are nevertheless a valid USK, which fred's USK lookup can search
 * ({@link LatestEditionLookup}).
 *
 * <h3>No two rooms share a key</h3>
 * The edition is the digits after the last {@code '-'} of the document name, so two different
 * pairs of a valid room name and an edition never give the same document name. The date hints
 * of fred ({@code freechat-<room>-DATEHINT-...}) cannot be the document name of an edition
 * either, since a room name has no upper case letter.
 */
public final class RoomKeys {

	/** The document name of the USK of a room is this prefix followed by the room name. */
	public static final String DOC_NAME_PREFIX = "freechat-";

	/**
	 * The room names which section 3 allows. The transport checks them although the protocol
	 * layer does too, because a room name becomes part of a key: a {@code '/'} for example would
	 * add a path to it.
	 */
	private static final Pattern ROOM_NAME = Pattern.compile("[a-z0-9_-]{1,32}");

	private RoomKeys() {}

	/**
	 * @return Whether the given room name is allowed by doc/protocol.md section 3.
	 */
	public static boolean isValidRoomName(String room) {
		return room != null && ROOM_NAME.matcher(room).matches();
	}

	/**
	 * @return The document name of the USK of the given room: {@code freechat-<room>}.
	 * @throws IllegalArgumentException If the room name is not valid.
	 */
	public static String docName(String room) {
		if(!isValidRoomName(room))
			throw new IllegalArgumentException("Invalid room name: " + room);
		return DOC_NAME_PREFIX + room;
	}

	/**
	 * @param identityURI The request URI of a WoT identity, USK or SSK. Its document name, edition
	 *     and path are ignored. With an insert URI, the result is the insert USK of the room.
	 * @return {@code USK@<keys of the identity>/freechat-<room>/<edition>}.
	 * @throws IllegalArgumentException If the URI is not a USK or an SSK, or if the room name or
	 *     the edition is not valid.
	 */
	public static FreenetURI roomUSK(FreenetURI identityURI, String room, long edition) {
		if(edition < 0)
			throw new IllegalArgumentException("Negative edition: " + edition);
		String docName = docName(room);
		if(identityURI == null || !(identityURI.isUSK() || identityURI.isSSK()))
			throw new IllegalArgumentException("Not the URI of a WoT identity: " + identityURI);
		if(identityURI.getRoutingKey() == null || identityURI.getCryptoKey() == null
				|| identityURI.getExtra() == null)
			throw new IllegalArgumentException("URI without keys: " + identityURI);
		return identityURI.setKeyType("USK").setDocName(docName).setMetaString(null)
			.setSuggestedEdition(edition);
	}

	/**
	 * @param identityRequestURI The request URI of the member's WoT identity, USK or SSK.
	 * @return {@code SSK@<keys of the identity>/freechat-<room>-<edition>}: the URI to request
	 *     edition {@code edition} of the member in the room.
	 * @throws IllegalArgumentException See {@link #roomUSK}.
	 */
	public static FreenetURI editionRequestURI(FreenetURI identityRequestURI, String room,
			long edition) {
		return roomUSK(identityRequestURI, room, edition).sskForUSK();
	}

	/**
	 * @param identityInsertURI The insert URI of an own WoT identity, USK or SSK.
	 * @return {@code SSK@<insert keys of the identity>/freechat-<room>-<edition>}: the URI to
	 *     insert edition {@code edition} of the own identity in the room.
	 * @throws IllegalArgumentException See {@link #roomUSK}.
	 */
	public static FreenetURI editionInsertURI(FreenetURI identityInsertURI, String room,
			long edition) {
		// The same transformation as for the request URI: an insert URI differs only by its
		// routing key, which is the private key, and by a flag in its extra bytes.
		return roomUSK(identityInsertURI, room, edition).sskForUSK();
	}
}
