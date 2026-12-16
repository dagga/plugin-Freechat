/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

/**
 * A member of a room as the user interfaces show it: its WoT identity ID and its nickname.
 * Nicknames are not unique, so the interfaces show them with the start of the ID, in the spirit
 * of IRC: {@code nick|LXR1}, see {@link #getDisplayName()}.
 */
public final class ChatMember {

	/** The number of characters of the ID which {@link #getDisplayName()} shows. */
	public static final int SHORT_ID_LENGTH = 4;

	private final String id;
	private final String nickname;

	/**
	 * @param id The WoT identity ID, not null.
	 * @param nickname The WoT nickname, or null while it is not known.
	 */
	public ChatMember(String id, String nickname) {
		if(id == null || id.length() < SHORT_ID_LENGTH)
			throw new IllegalArgumentException("Invalid identity ID: " + id);
		this.id = id;
		this.nickname = nickname;
	}

	public String getID() {
		return id;
	}

	/** @return The WoT nickname, or null while it is not known. */
	public String getNickname() {
		return nickname;
	}

	/** @return The first {@link #SHORT_ID_LENGTH} characters of the ID. */
	public String getShortID() {
		return id.substring(0, SHORT_ID_LENGTH);
	}

	/**
	 * @return {@code nickname|SHRT}, or {@code ?|SHRT} while the nickname is not known. The
	 *     nickname is the one WoT gives, which may contain any character: each interface escapes
	 *     or replaces what it cannot show.
	 */
	public String getDisplayName() {
		return (nickname != null ? nickname : "?") + "|" + getShortID();
	}

	@Override public boolean equals(Object o) {
		if(!(o instanceof ChatMember))
			return false;
		ChatMember other = (ChatMember) o;
		return id.equals(other.id)
			&& (nickname == null ? other.nickname == null : nickname.equals(other.nickname));
	}

	@Override public int hashCode() {
		return id.hashCode();
	}

	@Override public String toString() {
		return getDisplayName();
	}
}
