/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

/**
 * A member as the user interfaces show it: its WoT identity ID, its nickname, and the name to
 * show, in the spirit of IRC: {@code nick|LXR1}. Nicknames are not unique, and anyone may take
 * any nickname, so the name to show adds the start of the ID, which is unique among all the
 * members the service knows, whatever their nicknames: the service lengthens it where two IDs
 * start alike, as they are seen, see {@link DisplayNames}, and tells the interfaces with
 * {@link ChatListener#memberRenamed}. A member is told apart by the ID part; the nickname only
 * decorates.
 *
 * The service makes invisible and control characters of nicknames visible, but leaves
 * right-to-left letters and characters which look like others (confusables) to the interfaces:
 * the web pages isolate each name, with {@code <bdi>} or {@code dir=auto}, so that it cannot
 * reorder the text around it; the IRC server maps names to ASCII nicks injectively, so that two
 * names never give the same nick.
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
	 * @param displayName The name to show, whose ID part is unique among the members the service
	 *     knows.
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
	 *     unknown. It contains none of the characters which {@link DisplayNames#safeNickname}
	 *     replaces: no control, format or known invisible character, no space and no
	 *     {@code |} but the one before the ID part, which never gets shorter during a session;
	 *     each interface still escapes or maps what it cannot show, e.g. into an IRC nick.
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
