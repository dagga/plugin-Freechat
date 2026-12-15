/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

/**
 * The name of a room, section 3 of doc/protocol.md: the name of the IRC channel without its
 * {@code #}, in lower case, made of {@code a-z 0-9 - _}, 1 to 32 characters.
 *
 * The name is part of the USK of every edition, so a room must always map to the same name:
 * that is why any other name is refused instead of being cleaned up.
 */
public final class RoomName implements Comparable<RoomName> {

	/** Maximal length of a room name, in characters (which are all ASCII). */
	public static final int MAX_LENGTH = 32;

	/** Prefix of the document name of the USK, see {@link #getDocumentName()}. */
	public static final String DOCUMENT_NAME_PREFIX = "freechat-";

	private final String name;

	private RoomName(String name) {
		this.name = name;
	}

	/**
	 * Parses a room name as the user types it: an optional leading {@code #} (an IRC channel),
	 * then the name in any case.
	 *
	 * @throws IllegalArgumentException If the name is not allowed. The message says why and can
	 *     be shown to the user.
	 */
	public static RoomName parse(String input) {
		if(input == null)
			throw new IllegalArgumentException("No room name");
		String name = input.startsWith("#") ? input.substring(1) : input;
		if(name.isEmpty() || name.length() > MAX_LENGTH) {
			throw new IllegalArgumentException("A room name has 1 to " + MAX_LENGTH
				+ " characters: " + input);
		}
		// The characters are checked before the conversion to lower case: String.toLowerCase()
		// maps some non-ASCII characters to ASCII ones, for example the Kelvin sign to "k".
		StringBuilder lowerCase = new StringBuilder(name.length());
		for(int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if(c >= 'A' && c <= 'Z')
				c = (char)(c - 'A' + 'a');
			else if(!isAllowed(c)) {
				throw new IllegalArgumentException("A room name has only the characters a-z, 0-9,"
					+ " - and _: " + input);
			}
			lowerCase.append(c);
		}
		return new RoomName(lowerCase.toString());
	}

	/** True if the given string is a room name exactly as published: no {@code #}, in lower
	 *  case. */
	public static boolean isValid(String name) {
		if(name == null || name.isEmpty() || name.length() > MAX_LENGTH)
			return false;
		for(int i = 0; i < name.length(); i++) {
			if(!isAllowed(name.charAt(i)))
				return false;
		}
		return true;
	}

	private static boolean isAllowed(char c) {
		return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
	}

	/** The document name of the USK of the editions in this room: {@code freechat-<room>}. */
	public String getDocumentName() {
		return DOCUMENT_NAME_PREFIX + name;
	}

	/** The name as published, without {@code #}. */
	@Override
	public String toString() {
		return name;
	}

	@Override
	public boolean equals(Object o) {
		return o instanceof RoomName && name.equals(((RoomName)o).name);
	}

	@Override
	public int hashCode() {
		return name.hashCode();
	}

	@Override
	public int compareTo(RoomName other) {
		return name.compareTo(other.name);
	}
}
