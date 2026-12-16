/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Gives the members unique names to show: the nickname made safe, {@code |}, then the start of
 * the ID, {@link #MIN_ID_CHARS} characters or more where needed. Four characters alone are not
 * enough against impersonation: an attacker can make keys until its ID starts like another's,
 * and take the same nickname. So two members whose names would be equal both get more of their
 * IDs, until the names differ.
 *
 * Not thread-safe: the service uses it on one thread.
 */
public final class DisplayNames {

	/** The fewest characters of the ID which a name to show has. */
	public static final int MIN_ID_CHARS = 4;

	/** The longest a nickname is shown, in characters, before the ID. */
	public static final int MAX_NICKNAME_CHARS = 30;

	/** ID → nickname, or null if unknown. Sorted, so that the result does not depend on order. */
	private final Map<String, String> nicknames = new TreeMap<String, String>();

	/** ID → the name to show, for every ID in nicknames. */
	private final Map<String, String> names = new HashMap<String, String>();

	/**
	 * Adds a member or changes its nickname, and gives the new names of every member whose name
	 * changed, including this one if it is new or renamed.
	 *
	 * @return ID → new name to show, of the members whose name changed.
	 */
	public Map<String, String> put(String id, String nickname) {
		if(id == null || id.length() < MIN_ID_CHARS)
			throw new IllegalArgumentException("Invalid ID: " + id);
		nicknames.put(id, nickname);
		return recompute();
	}

	/** Forgets a member, which may shorten the names of others; gives those which changed. */
	public Map<String, String> remove(String id) {
		if(nicknames.remove(id) == null && !names.containsKey(id))
			return new HashMap<String, String>();
		names.remove(id);
		return recompute();
	}

	/** @return The name to show of a member which was put, or null. */
	public String get(String id) {
		return names.get(id);
	}

	/**
	 * @return The nickname as it can be shown: control characters, spaces and {@code |} replaced
	 *     by {@code _}, at most {@link #MAX_NICKNAME_CHARS} characters, {@code ?} if unknown or
	 *     empty.
	 */
	public static String safeNickname(String nickname) {
		if(nickname == null || nickname.isEmpty())
			return "?";
		StringBuilder safe = new StringBuilder();
		for(int i = 0; i < nickname.length() && safe.length() < MAX_NICKNAME_CHARS; ) {
			int c = nickname.codePointAt(i);
			i += Character.charCount(c);
			if(Character.isISOControl(c) || Character.isWhitespace(c) || Character.isSpaceChar(c)
					|| c == '|' || Character.getType(c) == Character.FORMAT
					|| Character.getType(c) == Character.SURROGATE)
				safe.append('_');
			else
				safe.appendCodePoint(c);
		}
		return safe.toString();
	}

	private Map<String, String> recompute() {
		// Group the IDs by safe nickname: only names within a group can collide.
		Map<String, Map<String, String>> groups = new TreeMap<String, Map<String, String>>();
		for(Map.Entry<String, String> entry : nicknames.entrySet()) {
			String safe = safeNickname(entry.getValue());
			Map<String, String> group = groups.get(safe);
			if(group == null)
				groups.put(safe, group = new TreeMap<String, String>());
			group.put(entry.getKey(), null);
		}
		Map<String, String> changed = new HashMap<String, String>();
		for(Map.Entry<String, Map<String, String>> group : groups.entrySet()) {
			for(String id : group.getValue().keySet()) {
				int length = MIN_ID_CHARS;
				while(length < id.length() && sharesPrefix(id, group.getValue().keySet(), length))
					length++;
				String name = group.getKey() + "|" + id.substring(0, length);
				if(!name.equals(names.put(id, name)))
					changed.put(id, name);
			}
		}
		return changed;
	}

	private static boolean sharesPrefix(String id, Iterable<String> others, int length) {
		for(String other : others)
			if(!other.equals(id) && other.regionMatches(0, id, 0, length))
				return true;
		return false;
	}
}
