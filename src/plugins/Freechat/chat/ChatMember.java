/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

/**
 * A member as the user interfaces show it: its WoT identity ID, its nickname, and the name to
 * show, in the spirit of IRC: {@code nick|LXR1}. Nicknames are not unique, so the name to show
 * adds the start of the ID; the service lengthens that start where two members would otherwise
 * show the same name, see {@link DisplayNames}, and tells the interfaces with
 * {@link ChatListener#memberRenamed}.
 *
 * Two ChatMembers are equal if they have the same ID: interfaces key their maps by ID, and a
 * renamed member stays the same member. Immutable.
 */
public final class ChatMember {

	private final String id;
	private final String nickname;
	private final String displayName;

	/**
	 * @param id The WoT identity ID, not null.
	 * @param nickname The WoT nickname, or null while it is not known.
	 * @param displayName The name to show, unique among the members the service knows.
	 */
	public ChatMember(String id, String nickname, String displayName) {
		if(id == null || id.length() < DisplayNames.MIN_ID_CHARS || displayName == null)
			throw new IllegalArgumentException("Invalid member: " + id + ", " + displayName);
		this.id = id;
		this.nickname = nickname;
		this.displayName = displayName;
	}

	public String getID() {
		return id;
	}

	/** @return The WoT nickname, which may contain any character, or null while unknown. */
	public String getNickname() {
		return nickname;
	}

	/**
	 * @return The name to show, e.g. {@code alice|LXR1}, or {@code ?|LXR1} while the nickname is
	 *     unknown. It contains no control character, no space and no {@code |} but the one
	 *     before the ID; each interface still escapes or maps what it cannot show, e.g. into an
	 *     IRC nick.
	 */
	public String getDisplayName() {
		return displayName;
	}

	@Override public boolean equals(Object o) {
		return o instanceof ChatMember && id.equals(((ChatMember) o).id);
	}

	@Override public int hashCode() {
		return id.hashCode();
	}

	@Override public String toString() {
		return displayName;
	}
}
