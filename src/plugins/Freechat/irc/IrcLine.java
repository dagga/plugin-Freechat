/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import plugins.Freechat.protocol.TextRules;

/**
 * One line of the IRC protocol, RFC 1459 and 2812: an optional prefix, a command and its
 * parameters. It parses what a client sends, and formats what the server sends so that it is
 * always safe on the wire.
 *
 * A formatted line never contains CR, LF or NUL, whatever its parameters contain, and has at
 * most {@link #MAX_BYTES} bytes of UTF-8 without its CR LF: a longer line is cut between two
 * characters. The IRCv3 tags, which the server adds before the prefix, are not counted, as the
 * IRCv3 specification says.
 */
public final class IrcLine {

	/** The longest line, CR LF included, in bytes, as RFC 1459 and 2812 say. */
	public static final int MAX_LINE_BYTES = 512;

	/** The longest line without its CR LF, in bytes. */
	public static final int MAX_BYTES = MAX_LINE_BYTES - 2;

	private static final String CTCP_DELIMITER = "\u0001";
	private static final String CTCP_ACTION = CTCP_DELIMITER + "ACTION ";

	private final String prefix;
	private final String command;
	private final List<String> params;

	private IrcLine(String prefix, String command, List<String> params) {
		this.prefix = prefix;
		this.command = command;
		this.params = Collections.unmodifiableList(params);
	}

	/**
	 * Parses a line which a client sent, without its CR LF. The IRCv3 tags and the prefix are
	 * accepted and ignored but for {@link #getPrefix()}: a client has no say in who it is. The
	 * command is returned in upper case. Spaces between the parameters may be repeated.
	 *
	 * @return The line, or null if it has no command, for example if it is empty.
	 */
	public static IrcLine parse(String line) {
		int position = 0;
		int length = line.length();
		if(position < length && line.charAt(position) == '@')
			position = skipWord(line, position);
		position = skipSpaces(line, position);
		String prefix = null;
		if(position < length && line.charAt(position) == ':') {
			int end = skipWord(line, position);
			prefix = line.substring(position + 1, end);
			position = skipSpaces(line, end);
		}
		if(position >= length)
			return null;
		int end = skipWord(line, position);
		String command = toUpperCase(line.substring(position, end));
		position = skipSpaces(line, end);
		List<String> params = new ArrayList<String>();
		while(position < length) {
			if(line.charAt(position) == ':') {
				params.add(line.substring(position + 1));
				break;
			}
			end = skipWord(line, position);
			params.add(line.substring(position, end));
			position = skipSpaces(line, end);
		}
		return new IrcLine(prefix, command, params);
	}

	private static int skipWord(String line, int position) {
		while(position < line.length() && line.charAt(position) != ' ')
			position++;
		return position;
	}

	private static int skipSpaces(String line, int position) {
		while(position < line.length() && line.charAt(position) == ' ')
			position++;
		return position;
	}

	/** Upper case of ASCII letters only: commands are ASCII, and the locale must not matter. */
	static String toUpperCase(String s) {
		StringBuilder result = new StringBuilder(s.length());
		for(int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			result.append(c >= 'a' && c <= 'z' ? (char)(c - 'a' + 'A') : c);
		}
		return result.toString();
	}

	/** @return The prefix without its colon, or null if the client sent none. */
	public String getPrefix() {
		return prefix;
	}

	/** @return The command in upper case, for example {@code PRIVMSG} or {@code 001}. */
	public String getCommand() {
		return command;
	}

	/** @return The parameters, the trailing one included, without its colon. */
	public List<String> getParams() {
		return params;
	}

	/** @return The number of parameters. */
	public int size() {
		return params.size();
	}

	/** @return The parameter at the index, or null if there are fewer. */
	public String get(int index) {
		return index < params.size() ? params.get(index) : null;
	}

	/**
	 * Formats a line for the wire, without its CR LF.
	 *
	 * The last parameter is written as a trailing one, after a colon, when it must be: if it is
	 * empty, contains a space or starts with a colon. The other parameters cannot hold a
	 * space: one is replaced with {@code _}, as is a leading colon, and an empty one becomes
	 * {@code *}. CR, LF and NUL are removed everywhere, and the line is cut to
	 * {@link #MAX_BYTES}.
	 *
	 * @param prefix The prefix without its colon, or null for none.
	 */
	public static String format(String prefix, String command, String... params) {
		return format(false, prefix, command, params);
	}

	/**
	 * Formats a line as {@link #format} does, but always writes the last parameter after a
	 * colon, even when it is one word: for the parameters which are a text, as clients expect.
	 */
	public static String formatTrailing(String prefix, String command, String... params) {
		return format(true, prefix, command, params);
	}

	/** @param colon Whether the last parameter always gets its colon. */
	private static String format(boolean colon, String prefix, String command,
			String... params) {
		StringBuilder line = new StringBuilder();
		if(prefix != null)
			line.append(':').append(middle(prefix)).append(' ');
		line.append(middle(command));
		for(int i = 0; i < params.length; i++) {
			line.append(' ');
			String param = params[i] != null ? params[i] : "";
			if(i == params.length - 1)
				line.append(colon ? ":" + removeLineBreaks(param) : trailing(param));
			else
				line.append(middle(param));
		}
		return TextRules.truncate(line.toString(), MAX_BYTES);
	}

	/**
	 * Formats a PRIVMSG or a NOTICE whose text may not fit in one line: the text is split
	 * between two characters into as many lines as needed, none longer than
	 * {@link #MAX_BYTES}. Nothing of the text is lost, unlike {@link #format}. The text is
	 * always written after a colon, as clients expect.
	 *
	 * @param action Whether the text is a CTCP ACTION, IRC's {@code /me}: each line is then
	 *     wrapped in its {@code \x01} delimiters.
	 * @return At least one line, which has an empty text if the text is empty.
	 */
	public static List<String> formatText(String prefix, String command, String target,
			String text, boolean action) {
		String clean = removeLineBreaks(text);
		// What the line holds besides the text, counted with the colon of a trailing parameter:
		// a space stands for the text, and an action adds its opening and closing.
		int overhead = action
			? TextRules.utf8Length(format(true, prefix, command, target, CTCP_ACTION)) + 1
			: TextRules.utf8Length(format(true, prefix, command, target, ""));
		int room = Math.max(4, MAX_BYTES - overhead);
		List<String> parts = TextRules.split(clean, room);
		if(parts.isEmpty())
			parts = Collections.singletonList("");
		List<String> lines = new ArrayList<String>(parts.size());
		for(String part : parts) {
			String wrapped = action ? CTCP_ACTION + part + CTCP_DELIMITER : part;
			lines.add(format(true, prefix, command, target, wrapped));
		}
		return lines;
	}

	/** A middle parameter: no space, no line break or NUL, not empty, no leading colon. */
	private static String middle(String param) {
		String clean = removeLineBreaks(param).replace(' ', '_');
		if(clean.isEmpty())
			return "*";
		return clean.charAt(0) == ':' ? "_" + clean.substring(1) : clean;
	}

	private static String trailing(String param) {
		String clean = removeLineBreaks(param);
		if(clean.isEmpty() || clean.indexOf(' ') >= 0 || clean.charAt(0) == ':')
			return ":" + clean;
		return clean;
	}

	/** Removes CR, LF and NUL, which would end the line on the wire or cut it in a client. */
	static String removeLineBreaks(String s) {
		if(s.indexOf('\r') < 0 && s.indexOf('\n') < 0 && s.indexOf('\0') < 0)
			return s;
		StringBuilder result = new StringBuilder(s.length());
		for(int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if(c != '\r' && c != '\n' && c != '\0')
				result.append(c);
		}
		return result.toString();
	}

	@Override public String toString() {
		StringBuilder result = new StringBuilder();
		if(prefix != null)
			result.append(':').append(prefix).append(' ');
		result.append(command);
		for(String param : params)
			result.append(" [").append(param).append(']');
		return result.toString();
	}
}
