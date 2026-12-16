/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.DisplayNames;
import plugins.Freechat.protocol.IdentityIds;

/**
 * Finds the member which the user names in {@code /ignore} and {@code /unignore}: by its name as
 * shown, {@code nick|LXR1}, by its nickname alone, or by the start of its identity ID.
 */
final class MemberMatcher {

	private MemberMatcher() {}

	/**
	 * @param target What the user typed after the command. The bidirectional controls are
	 *     removed first: the pages isolate every name between U+2068 and U+2069, which a name
	 *     copied from them brings along.
	 * @param candidates The members the user may mean, for example those of the room.
	 * @return The members which match, without duplicates; the best kind of match only: a full
	 *     ID, then the name as shown, then the nickname, then the start of the ID. A full ID
	 *     which is not among the candidates gives a member without nickname.
	 */
	static List<ChatMember> find(String typed, Collection<ChatMember> candidates) {
		String target = withoutBidiControls(typed).trim();
		Map<String, ChatMember> byID = new LinkedHashMap<String, ChatMember>();
		for(ChatMember candidate : candidates)
			byID.put(candidate.getID(), candidate);

		List<ChatMember> result = new ArrayList<ChatMember>();
		if(IdentityIds.isValid(target)) {
			ChatMember known = byID.get(target);
			String name = DisplayNames.safeNickname(null) + "|"
				+ target.substring(0, DisplayNames.MIN_ID_CHARS);
			result.add(known != null ? known : new ChatMember(target, null, name));
			return result;
		}
		for(ChatMember candidate : byID.values()) {
			if(candidate.getDisplayName().equals(target))
				result.add(candidate);
		}
		if(!result.isEmpty())
			return result;
		// "nick|LXR1ab": the nickname and a longer start of the ID.
		int bar = target.lastIndexOf('|');
		if(bar >= 0) {
			String nickname = target.substring(0, bar);
			String idStart = target.substring(bar + 1);
			for(ChatMember candidate : byID.values()) {
				// As shown: the safe form of the nickname.
				String shown = DisplayNames.safeNickname(candidate.getNickname());
				if(nickname.equals(shown) && !idStart.isEmpty()
						&& candidate.getID().startsWith(idStart))
					result.add(candidate);
			}
			return result;
		}
		for(ChatMember candidate : byID.values()) {
			if(target.equals(candidate.getNickname())
					|| target.equals(DisplayNames.safeNickname(candidate.getNickname())))
				result.add(candidate);
		}
		if(!result.isEmpty())
			return result;
		for(ChatMember candidate : byID.values()) {
			if(candidate.getID().startsWith(target))
				result.add(candidate);
		}
		return result;
	}

	/**
	 * @return Whether the target names the member exactly, by its name as shown or its whole
	 *     ID, rather than by a nickname or the start of an ID, which others may share.
	 */
	static boolean isExact(String typed, ChatMember member) {
		String target = withoutBidiControls(typed).trim();
		return target.equals(member.getDisplayName()) || target.equals(member.getID());
	}

	/** @return The text without U+200E, U+200F, U+202A to U+202E and U+2066 to U+2069. */
	static String withoutBidiControls(String text) {
		StringBuilder result = new StringBuilder(text.length());
		for(int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			boolean control = c == '\u200e' || c == '\u200f' || (c >= '\u202a' && c <= '\u202e')
				|| (c >= '\u2066' && c <= '\u2069');
			if(!control)
				result.append(c);
		}
		return result.toString();
	}
}
