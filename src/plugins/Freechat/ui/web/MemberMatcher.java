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
	 * @param target What the user typed after the command.
	 * @param candidates The members the user may mean, for example those of the room.
	 * @return The members which match, without duplicates; the best kind of match only: a full
	 *     ID, then the name as shown, then the nickname, then the start of the ID. A full ID
	 *     which is not among the candidates gives a member without nickname.
	 */
	static List<ChatMember> find(String target, Collection<ChatMember> candidates) {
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
				if(nickname.equals(candidate.getNickname()) && !idStart.isEmpty()
						&& candidate.getID().startsWith(idStart))
					result.add(candidate);
			}
			return result;
		}
		for(ChatMember candidate : byID.values()) {
			if(target.equals(candidate.getNickname()))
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
}
