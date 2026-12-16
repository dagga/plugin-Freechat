/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

/**
 * An own identity of the Web of Trust which the user may choose, and whether it already has the
 * Freechat context. Immutable.
 */
public final class ChatOwnIdentity {

	private final ChatMember member;
	private final boolean hasFreechatContext;

	public ChatOwnIdentity(ChatMember member, boolean hasFreechatContext) {
		if(member == null)
			throw new NullPointerException();
		this.member = member;
		this.hasFreechatContext = hasFreechatContext;
	}

	public ChatMember getMember() {
		return member;
	}

	/**
	 * @return Whether the identity has the Freechat context, which
	 *     {@link ChatService#setActiveIdentity(String)} requires.
	 */
	public boolean hasFreechatContext() {
		return hasFreechatContext;
	}

	@Override public String toString() {
		return member + (hasFreechatContext ? "" : " (no Freechat context)");
	}
}
