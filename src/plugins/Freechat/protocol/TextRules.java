/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The rules of the texts of an edition, section 4.4 of doc/protocol.md: UTF-8, no control
 * character, at most {@link #MAX_MESSAGE_BYTES} bytes for a message and
 * {@link #MAX_TOPIC_BYTES} for the topic.
 *
 * The author's node cleans a line with {@link #sanitize(String)}, then splits it with
 * {@link #split(String, int)}, as {@link #toMessageTexts(String)} does, which also handles the
 * CTCPs. A reader only checks the texts with {@link #isValid(String, int)}: an edition with an
 * invalid text is dropped.
 */
public final class TextRules {

	/** Maximal size of the text of a message, in bytes of UTF-8. */
	public static final int MAX_MESSAGE_BYTES = 400;

	/** Maximal size of the topic, in bytes of UTF-8. */
	public static final int MAX_TOPIC_BYTES = 200;

	/**
	 * The IRC colour codes with their parameters: {@code \x03} followed by up to 2 digits of
	 * foreground and an optional comma and up to 2 digits of background, and the hexadecimal
	 * variant {@code \x04RRGGBB[,RRGGBB]}. Removing only the control character would leave the
	 * digits in the text, for example "04red" instead of "red".
	 */
	private static final Pattern IRC_COLOUR = Pattern.compile(
		"\\x03(?:[0-9]{1,2}(?:,[0-9]{1,2})?)?"
		+ "|\\x04(?:[0-9A-Fa-f]{6}(?:,[0-9A-Fa-f]{6})?)?");

	/** The delimiter of an IRC CTCP, at the start and the end of the text of a PRIVMSG. */
	private static final String CTCP_DELIMITER = "\u0001";

	/** The CTCP of IRC's {@code /me}, the only one which is published. */
	private static final String CTCP_ACTION = "ACTION";

	private TextRules() {}

	/**
	 * Removes what a text may not contain: the IRC colour codes with their parameters, the
	 * control characters U+0000 to U+001F and U+007F (which include the other IRC formatting
	 * codes: bold, italic, underline, reverse, reset...), and any unpaired surrogate, which has
	 * no UTF-8 encoding.
	 *
	 * It does not recognize a CTCP: it would turn {@code \x01VERSION\x01} into "VERSION". A line
	 * from IRC goes through {@link #toMessageTexts(String)}, which does.
	 */
	public static String sanitize(String text) {
		String withoutColours = IRC_COLOUR.matcher(text).replaceAll("");
		StringBuilder result = new StringBuilder(withoutColours.length());
		for(int i = 0; i < withoutColours.length(); i++) {
			char c = withoutColours.charAt(i);
			if(isControl(c))
				continue;
			if(Character.isHighSurrogate(c)) {
				if(i + 1 < withoutColours.length()
						&& Character.isLowSurrogate(withoutColours.charAt(i + 1))) {
					result.append(c).append(withoutColours.charAt(i + 1));
					i++;
				}
				continue;
			}
			if(Character.isLowSurrogate(c))
				continue;
			result.append(c);
		}
		return result.toString();
	}

	/**
	 * True if the text follows section 4.4: no control character, no unpaired surrogate, and at
	 * most the given number of bytes of UTF-8. An empty text is valid: the protocol does not
	 * forbid it, and an IRC {@code /me} may be empty.
	 */
	public static boolean isValid(String text, int maxBytes) {
		if(text == null)
			return false;
		for(int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if(isControl(c))
				return false;
			if(Character.isHighSurrogate(c)) {
				if(i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1)))
					return false;
				i++;
			} else if(Character.isLowSurrogate(c))
				return false;
		}
		return utf8Length(text) <= maxBytes;
	}

	/** The size of the text in UTF-8, in bytes. An unpaired surrogate counts 1 byte, as the
	 *  "?" which Java writes for it. */
	public static int utf8Length(String text) {
		int length = 0;
		for(int i = 0; i < text.length(); ) {
			int codePoint = text.codePointAt(i);
			length += utf8Length(codePoint);
			i += Character.charCount(codePoint);
		}
		return length;
	}

	private static int utf8Length(int codePoint) {
		if(codePoint < 0x80)
			return 1;
		if(codePoint < 0x800)
			return 2;
		if(codePoint < 0x10000) {
			// Only here can a code point be an unpaired surrogate: above U+FFFF, the low 16
			// bits of a code point such as U+2D800 look like one but mean nothing.
			return Character.isSurrogate((char)codePoint) ? 1 : 3;
		}
		return 4;
	}

	/**
	 * Splits a text into texts of at most the given number of bytes of UTF-8, cutting only
	 * between two characters, so never inside the UTF-8 sequence of one character (a surrogate
	 * pair is one character). An empty text gives no text.
	 *
	 * @param text A text which {@link #sanitize(String)} returned.
	 * @param maxBytes At least 4, the size of the longest UTF-8 sequence.
	 */
	public static List<String> split(String text, int maxBytes) {
		if(maxBytes < 4)
			throw new IllegalArgumentException("maxBytes must be at least 4: " + maxBytes);
		if(text.isEmpty())
			return Collections.emptyList();
		List<String> parts = new ArrayList<String>();
		int start = 0;
		int bytes = 0;
		for(int i = 0; i < text.length(); ) {
			int codePoint = text.codePointAt(i);
			int length = utf8Length(codePoint);
			if(bytes + length > maxBytes) {
				parts.add(text.substring(start, i));
				start = i;
				bytes = 0;
			}
			bytes += length;
			i += Character.charCount(codePoint);
		}
		parts.add(text.substring(start));
		return parts;
	}

	/**
	 * The texts of the messages which publish one line sent by the user, the text of an IRC
	 * PRIVMSG: the line sanitized, then split into texts of at most {@link #MAX_MESSAGE_BYTES}
	 * bytes.
	 *
	 * A CTCP, a line which starts with {@code \x01}, is handled as section 4.4 says:
	 * - a CTCP {@code ACTION} (IRC {@code /me}) gives the texts of its argument, without its
	 *   delimiters, and at least one text, which may be empty: the caller publishes them with
	 *   the action flag, see {@link #isCtcpAction(String)};
	 * - any other CTCP, such as {@code VERSION}, gives no text: it is never published.
	 *
	 * Otherwise the result is empty if nothing is left of the line.
	 */
	public static List<String> toMessageTexts(String line) {
		if(isCtcp(line)) {
			if(!isCtcpAction(line))
				return Collections.emptyList();
			String argument = line.substring(1 + CTCP_ACTION.length());
			if(argument.endsWith(CTCP_DELIMITER))
				argument = argument.substring(0, argument.length() - 1);
			if(argument.startsWith(" "))
				argument = argument.substring(1);
			List<String> texts = split(sanitize(argument), MAX_MESSAGE_BYTES);
			return texts.isEmpty() ? Collections.singletonList("") : texts;
		}
		return split(sanitize(line), MAX_MESSAGE_BYTES);
	}

	/**
	 * True if the line is a CTCP {@code ACTION}, IRC {@code /me}: {@code \x01ACTION},
	 * optionally followed by a space and the text, and by the closing {@code \x01}, which
	 * some clients leave out. Its messages are published with {@code Action=true}.
	 */
	public static boolean isCtcpAction(String line) {
		if(!line.startsWith(CTCP_DELIMITER + CTCP_ACTION))
			return false;
		String rest = line.substring(1 + CTCP_ACTION.length());
		return rest.isEmpty() || rest.startsWith(" ") || rest.startsWith(CTCP_DELIMITER);
	}

	private static boolean isCtcp(String line) {
		return line.startsWith(CTCP_DELIMITER);
	}

	/**
	 * The longest beginning of the text which has at most the given number of bytes of UTF-8,
	 * cut between two characters. For the topic, which is not split but shortened.
	 */
	public static String truncate(String text, int maxBytes) {
		int bytes = 0;
		for(int i = 0; i < text.length(); ) {
			int codePoint = text.codePointAt(i);
			bytes += utf8Length(codePoint);
			if(bytes > maxBytes)
				return text.substring(0, i);
			i += Character.charCount(codePoint);
		}
		return text;
	}

	private static boolean isControl(char c) {
		return c <= 0x1F || c == 0x7F;
	}
}
