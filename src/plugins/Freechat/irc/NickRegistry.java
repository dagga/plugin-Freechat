/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.util.HashMap;
import java.util.Map;

import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.DisplayNames;

/**
 * The IRC nicknames which one client sees: its own, and one per member, unique with the
 * {@code ascii} case mapping. Each client has its own, since the nickname it chose is local.
 *
 * The own nickname is the one the client chose with NICK. It stands for the user's own
 * identity, whichever it is: the other members never see it, they see the identity's own
 * nickname. It is refused if a member has it already.
 *
 * A member gets {@link IrcNicks#nickname(ChatMember)}, its display name made valid, such as
 * {@code nick|LXR1}. The service makes display names unique, but two of them may still give
 * the same IRC nickname: IRC does not tell {@code LXR1} from {@code lxr1}, and the characters
 * which IRC refuses are all replaced with {@code _}. The client may also have chosen that
 * nickname for itself. The member which comes second then gets more characters of its ID, up
 * to {@link IrcNicks#MAX_SUFFIX_PART}: {@code nick|lxr1b}, {@code nick|lxr1bT}... and, if that
 * is not enough, which takes two IDs equal but for the case of their first 16 characters, a
 * counter: {@code nick|lxr1bTbdCKsfTxzV-2}. The first one keeps the short form: the result
 * depends only on the order in which the client met the members, and a member keeps its
 * nickname until it is renamed. Two members never get the same nickname.
 *
 * A member is kept for as long as the client is connected: the members are limited by those
 * the Web of Trust accepts in the joined rooms. Not thread-safe.
 */
public final class NickRegistry {

	/** The members by ID. */
	private final Map<String, Entry> byID = new HashMap<String, Entry>();
	/** The members by folded nickname. */
	private final Map<String, Entry> byNick = new HashMap<String, Entry>();
	private String ownNick;

	private static final class Entry {
		ChatMember member;
		String nick;

		Entry(ChatMember member, String nick) {
			this.member = member;
			this.nick = nick;
		}
	}

	/** @param ownNick The client's nickname, which must be valid. */
	public NickRegistry(String ownNick) {
		if(!IrcNicks.isValid(ownNick))
			throw new IllegalArgumentException("Invalid nickname: " + ownNick);
		this.ownNick = ownNick;
	}

	/** @return The client's own nickname. */
	public String getOwnNick() {
		return ownNick;
	}

	/** @return Whether the nickname is the client's own one, in any case. */
	public boolean isOwnNick(String nick) {
		return IrcNicks.fold(nick).equals(IrcNicks.fold(ownNick));
	}

	/**
	 * Changes the client's own nickname, unless a member has it.
	 *
	 * @param nick A valid nickname.
	 * @return False if a member has it: the client must choose another one.
	 */
	public boolean setOwnNick(String nick) {
		if(!IrcNicks.isValid(nick))
			throw new IllegalArgumentException("Invalid nickname: " + nick);
		if(byNick.containsKey(IrcNicks.fold(nick)))
			return false;
		ownNick = nick;
		return true;
	}

	/** @return The nickname of a member, which it gets the first time it is asked for. */
	public String nickOf(ChatMember member) {
		Entry entry = byID.get(member.getID());
		if(entry == null) {
			entry = new Entry(member, chooseNick(member));
			byID.put(member.getID(), entry);
			byNick.put(IrcNicks.fold(entry.nick), entry);
		}
		return entry.nick;
	}

	/**
	 * Gives a member the nickname of its new WoT nickname. A member met for the first time
	 * gets one as with {@link #nickOf}.
	 *
	 * @return The new nickname, which may be the previous one.
	 */
	public String rename(ChatMember member) {
		Entry entry = byID.get(member.getID());
		if(entry == null)
			return nickOf(member);
		byNick.remove(IrcNicks.fold(entry.nick));
		entry.member = member;
		entry.nick = chooseNick(member);
		byNick.put(IrcNicks.fold(entry.nick), entry);
		return entry.nick;
	}

	/** @return The member which has the nickname, in any case, or null for none. */
	public ChatMember getMember(String nick) {
		Entry entry = byNick.get(IrcNicks.fold(nick));
		return entry != null ? entry.member : null;
	}

	/** @return The member with the ID as it was last given, or null if it was never met. */
	public ChatMember getMemberByID(String id) {
		Entry entry = byID.get(id);
		return entry != null ? entry.member : null;
	}

	private String chooseNick(ChatMember member) {
		String base = IrcNicks.nickname(member);
		if(isFree(base))
			return base;
		int separator = base.lastIndexOf(IrcNicks.SEPARATOR);
		String nickname = separator >= 0 ? base.substring(0, separator) : base;
		String id = member.getID();
		String longest = base;
		int end = Math.min(IrcNicks.MAX_SUFFIX_PART, id.length());
		for(int length = DisplayNames.MIN_ID_CHARS; length <= end; length++) {
			longest = nickname + IrcNicks.SEPARATOR
				+ IrcNicks.suffixPart(id.substring(0, length));
			if(isFree(longest))
				return longest;
		}
		for(int counter = 2; ; counter++) {
			String suffix = "-" + counter;
			int keep = Math.min(longest.length(), IrcNicks.MAX_LENGTH - suffix.length());
			String nick = longest.substring(0, keep) + suffix;
			if(isFree(nick))
				return nick;
		}
	}

	private boolean isFree(String nick) {
		String folded = IrcNicks.fold(nick);
		return !byNick.containsKey(folded) && !folded.equals(IrcNicks.fold(ownNick));
	}
}
