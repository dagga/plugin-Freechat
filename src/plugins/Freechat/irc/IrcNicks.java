/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.text.Normalizer;

import plugins.Freechat.chat.ChatMember;

/**
 * The rules of IRC nicknames, and how a member's WoT nickname, which may contain any
 * character, becomes one.
 *
 * A valid nickname, RFC 2812 section 2.3.1, has at most {@link #MAX_LENGTH} characters: a
 * letter or one of {@code [ ] \ ` _ ^ { | }}, then letters, digits, those characters and
 * {@code -}. Nicknames are compared with the {@code ascii} case mapping: only A to Z and a to z
 * are the same letter.
 *
 * A member is shown by its {@link ChatMember#getDisplayName()}, {@code nick|LXR1}: the WoT
 * nickname, then {@code |} and the start of its identity ID, as the service gives it, unique
 * and without spaces or control characters, but with any other character. See
 * {@link #nicknamePart} and {@link #suffixPart} for how each part is made valid, and
 * {@link NickRegistry} for the collisions which this may cause.
 */
public final class IrcNicks {

	/** The longest nickname, announced to the clients as NICKLEN. */
	public static final int MAX_LENGTH = 50;

	/** The longest part of a member's nickname before the {@code |}. */
	public static final int MAX_NICKNAME_PART = 30;

	/**
	 * The longest part after the {@code |}. With the separator and the nickname part, a
	 * nickname has at most 47 characters, which leaves room for the counter which
	 * {@link NickRegistry} adds on a collision.
	 */
	public static final int MAX_SUFFIX_PART = 16;

	/** What replaces a character which an IRC nickname cannot hold. */
	static final char REPLACEMENT = '_';

	/** The separator between the nickname and the start of the identity ID. */
	static final char SEPARATOR = '|';

	private IrcNicks() {}

	/** @return Whether the string is a valid IRC nickname, of at most {@link #MAX_LENGTH}. */
	public static boolean isValid(String nick) {
		if(nick == null || nick.isEmpty() || nick.length() > MAX_LENGTH)
			return false;
		if(!isLetter(nick.charAt(0)) && !isSpecial(nick.charAt(0)))
			return false;
		for(int i = 1; i < nick.length(); i++) {
			if(!isAllowedAfterFirst(nick.charAt(i)))
				return false;
		}
		return true;
	}

	/**
	 * The nickname in lower case with the {@code ascii} case mapping: two nicknames are the
	 * same for IRC if their folded forms are equal.
	 */
	public static String fold(String nick) {
		StringBuilder result = new StringBuilder(nick.length());
		for(int i = 0; i < nick.length(); i++) {
			char c = nick.charAt(i);
			result.append(c >= 'A' && c <= 'Z' ? (char)(c - 'A' + 'a') : c);
		}
		return result.toString();
	}

	/**
	 * The IRC nickname of a member when no other one collides with it: its
	 * {@link ChatMember#getDisplayName()}, for example {@code nick|LXR1}, made valid. The part
	 * before the last {@code |} goes through {@link #nicknamePart}, the part after it through
	 * {@link #suffixPart}. A display name without {@code |} is all nickname. Always valid.
	 */
	public static String nickname(ChatMember member) {
		String displayName = member.getDisplayName();
		int separator = displayName.lastIndexOf(SEPARATOR);
		if(separator < 0)
			return nicknamePart(displayName);
		return nicknamePart(displayName.substring(0, separator)) + SEPARATOR
			+ suffixPart(displayName.substring(separator + 1));
	}

	/**
	 * Makes a WoT nickname fit before the {@code |}:
	 * - accents are removed, for example an acute e becomes e, and compatibility characters
	 *   become what they stand for, for example a fullwidth A becomes A and the fi ligature fi
	 *   (Unicode NFKD);
	 * - every other character which a nickname cannot hold, {@code |} and spaces included,
	 *   becomes {@code _}, one per character;
	 * - a leading digit or {@code -}, which cannot start a nickname, gets a {@code _} before it;
	 * - the result is cut to {@link #MAX_NICKNAME_PART} characters;
	 * - an unknown (null) or empty nickname gives {@code _}, as does the {@code ?} which a
	 *   display name shows for it.
	 */
	public static String nicknamePart(String nickname) {
		if(nickname == null || nickname.isEmpty())
			return String.valueOf(REPLACEMENT);
		String decomposed = Normalizer.normalize(nickname, Normalizer.Form.NFKD);
		StringBuilder result = new StringBuilder(decomposed.length());
		for(int i = 0; i < decomposed.length(); ) {
			int codePoint = decomposed.codePointAt(i);
			i += Character.charCount(codePoint);
			int type = Character.getType(codePoint);
			if(type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
					|| type == Character.COMBINING_SPACING_MARK) {
				if(result.length() > 0)
					continue; // The accent of the letter before.
			}
			boolean allowed = codePoint < 0x80 && codePoint != SEPARATOR
				&& isAllowedAfterFirst((char)codePoint);
			result.append(allowed ? (char)codePoint : REPLACEMENT);
		}
		if(result.length() == 0)
			return String.valueOf(REPLACEMENT);
		char first = result.charAt(0);
		if(!isLetter(first) && !isSpecial(first))
			result.insert(0, REPLACEMENT);
		if(result.length() > MAX_NICKNAME_PART)
			result.setLength(MAX_NICKNAME_PART);
		return result.toString();
	}

	/**
	 * Makes the part of a display name after its last {@code |}, the start of the identity ID,
	 * valid in a nickname: the {@code ~} of fred's Base64 becomes {@code ^}, {@code -} stays,
	 * and any other invalid character, which an ID never has, becomes {@code _}. The result is
	 * cut to {@link #MAX_SUFFIX_PART} characters, and is {@code _} if it would be empty.
	 */
	public static String suffixPart(String suffix) {
		int end = Math.min(MAX_SUFFIX_PART, suffix.length());
		StringBuilder result = new StringBuilder(end);
		for(int i = 0; i < end; i++) {
			char c = suffix.charAt(i);
			if(c == '~')
				c = '^';
			else if(!isAllowedAfterFirst(c) || c == SEPARATOR)
				c = REPLACEMENT;
			result.append(c);
		}
		return result.length() > 0 ? result.toString() : String.valueOf(REPLACEMENT);
	}

	private static boolean isLetter(char c) {
		return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
	}

	private static boolean isSpecial(char c) {
		return "[]\\`_^{|}".indexOf(c) >= 0;
	}

	private static boolean isAllowedAfterFirst(char c) {
		return isLetter(c) || isSpecial(c) || (c >= '0' && c <= '9') || c == '-';
	}
}
