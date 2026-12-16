/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Gives the members unique names to show: the nickname made safe, {@code |}, then the start of
 * the ID, {@link #MIN_ID_CHARS} characters or more where needed.
 *
 * <b>The ID part tells the members apart.</b> It is unique among all the members known, whatever
 * their nicknames: the nickname only decorates, since anyone may take any nickname, and
 * characters which look alike or are invisible can make two different nicknames look the same.
 * Four characters of the ID are not enough either: an attacker can make keys until its ID starts
 * like another's. So a member gets as many characters of its ID as needed to differ from every
 * other member known.
 *
 * The ID parts are compared as they are seen, not as strings: after folding, which ignores case
 * (IRC nicks are case-insensitive) and takes {@code o} for {@code 0} and {@code l} and {@code i}
 * for {@code 1}, see {@link #fold(String)}. The ID part of a member is one character longer than
 * the longest folded start which its ID shares with any other ID, and {@link #MIN_ID_CHARS} at
 * least. Two IDs which are equal once folded both show in full.
 *
 * <b>Names never get shorter during a session:</b> the members known only grow, and each keeps
 * the longest ID part it was given, so that a name once shown stays unique and the same member
 * is not renamed back and forth. A new member changes the names of at most its two neighbours in
 * the order of the folded IDs, which are the only ones whose longest shared start can grow: a
 * put costs O(log n).
 *
 * Not thread-safe: the service uses it on one thread.
 */
public final class DisplayNames {

	/** The fewest characters of the ID which a name to show has. */
	public static final int MIN_ID_CHARS = 4;

	/** The longest a nickname is shown, in Unicode code points, before the ID. */
	public static final int MAX_NICKNAME_CHARS = 30;

	/** ID → the member's safe nickname. */
	private final Map<String, String> nicknames = new HashMap<String, String>();

	/** ID → the length of its ID part, which never decreases. */
	private final Map<String, Integer> lengths = new HashMap<String, Integer>();

	/** Folded ID → the IDs which fold to it, more than one only if they look alike in full. */
	private final TreeMap<String, List<String>> folded = new TreeMap<String, List<String>>();

	/**
	 * Adds a member or changes its nickname, and gives the new names of every member whose name
	 * changed: this one if it is new or its safe nickname changed, and the members whose ID part
	 * it lengthened. A member once put is known for the rest of the session.
	 *
	 * @return ID → new name to show, of the members whose name changed.
	 */
	public Map<String, String> put(String id, String nickname) {
		if(id == null || id.length() < MIN_ID_CHARS)
			throw new IllegalArgumentException("Invalid ID: " + id);
		Map<String, String> changed = new HashMap<String, String>();
		String safe = safeNickname(nickname);
		if(lengths.containsKey(id)) {
			if(!safe.equals(nicknames.put(id, safe)))
				changed.put(id, get(id));
			return changed;
		}
		nicknames.put(id, safe);
		lengths.put(id, 0);
		String key = fold(id);
		List<String> same = folded.get(key);
		if(same != null) {
			// Equal once folded: every ID which folds to it shows in full.
			same.add(id);
			update(key, changed);
			return changed;
		}
		same = new ArrayList<String>(1);
		same.add(id);
		folded.put(key, same);
		update(key, changed);
		String lower = folded.lowerKey(key);
		if(lower != null)
			update(lower, changed);
		String higher = folded.higherKey(key);
		if(higher != null)
			update(higher, changed);
		return changed;
	}

	/** @return The name to show of a member which was put, or null. */
	public String get(String id) {
		Integer length = lengths.get(id);
		return length == null ? null : nicknames.get(id) + "|" + id.substring(0, length);
	}

	/**
	 * @return The ID as it is compared: lower case, {@code o} as {@code 0}, {@code l} and
	 *     {@code i} as {@code 1}. Of the same length as the ID.
	 */
	static String fold(String id) {
		StringBuilder folded = new StringBuilder(id.length());
		for(int i = 0; i < id.length(); i++) {
			char c = id.charAt(i);
			if(c >= 'A' && c <= 'Z')
				c = (char) (c - 'A' + 'a');
			if(c == 'o')
				c = '0';
			else if(c == 'l' || c == 'i')
				c = '1';
			folded.append(c);
		}
		return folded.toString();
	}

	/**
	 * @return The nickname as it can be shown, {@code ?} if unknown or empty, at most
	 *     {@link #MAX_NICKNAME_CHARS} code points, in which {@code _} replaces the characters
	 *     which cannot be shown or are invisible: {@code |}, spaces, control and format
	 *     characters (the bidirectional controls among them), lone surrogates, unassigned and
	 *     private use code points, variation selectors, and the fillers which show as nothing,
	 *     such as U+3164. Look-alike letters stay: this is cosmetic, since the ID part tells the
	 *     members apart.
	 */
	public static String safeNickname(String nickname) {
		if(nickname == null || nickname.isEmpty())
			return "?";
		StringBuilder safe = new StringBuilder();
		int count = 0;
		for(int i = 0; i < nickname.length() && count < MAX_NICKNAME_CHARS; count++) {
			int c = nickname.codePointAt(i);
			i += Character.charCount(c);
			if(isHidden(c))
				safe.append('_');
			else
				safe.appendCodePoint(c);
		}
		return safe.toString();
	}

	private static boolean isHidden(int c) {
		if(c == '|' || Character.isWhitespace(c) || Character.isSpaceChar(c))
			return true;
		switch(Character.getType(c)) {
			case Character.CONTROL:
			case Character.FORMAT:
			case Character.SURROGATE:
			case Character.UNASSIGNED:
			case Character.PRIVATE_USE:
				return true;
			default:
				break;
		}
		return (c >= 0xFE00 && c <= 0xFE0F) // Variation selectors
			|| (c >= 0xE0100 && c <= 0xE01EF) // Variation selectors supplement
			|| (c >= 0x180B && c <= 0x180F) // Mongolian variation selectors
			|| c == 0x034F // Combining grapheme joiner
			|| c == 0x115F || c == 0x1160 || c == 0x3164 || c == 0xFFA0 // Hangul fillers
			|| c == 0x17B4 || c == 0x17B5 // Khmer inherent vowels, invisible
			|| c == 0x2800; // Braille pattern blank
	}

	/** Gives the IDs of a folded ID the length which they need now, if it is longer. */
	private void update(String key, Map<String, String> changed) {
		List<String> ids = folded.get(key);
		if(ids.size() > 1) {
			for(String id : ids)
				lengthen(id, id.length(), changed);
			return;
		}
		int shared = 0;
		String lower = folded.lowerKey(key);
		if(lower != null)
			shared = commonPrefix(key, lower);
		String higher = folded.higherKey(key);
		if(higher != null)
			shared = Math.max(shared, commonPrefix(key, higher));
		String id = ids.get(0);
		lengthen(id, Math.min(id.length(), Math.max(MIN_ID_CHARS, shared + 1)), changed);
	}

	private void lengthen(String id, int length, Map<String, String> changed) {
		if(length > lengths.get(id)) {
			lengths.put(id, length);
			changed.put(id, get(id));
		}
	}

	private static int commonPrefix(String a, String b) {
		int max = Math.min(a.length(), b.length());
		int i = 0;
		while(i < max && a.charAt(i) == b.charAt(i))
			i++;
		return i;
	}
}
