/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

/** The field {@code Presence} of an edition, section 4.2 of doc/protocol.md. */
public enum Presence {

	/** The member is in the room. */
	HERE("here"),

	/** The member leaves the room explicitly: it is no longer present. */
	LEAVING("leaving");

	private final String value;

	private Presence(String value) {
		this.value = value;
	}

	/** The value as published. */
	public String getValue() {
		return value;
	}

	/** The presence with the given published value, or null if there is none. */
	public static Presence fromValue(String value) {
		for(Presence presence : values()) {
			if(presence.value.equals(value))
				return presence;
		}
		return null;
	}
}
