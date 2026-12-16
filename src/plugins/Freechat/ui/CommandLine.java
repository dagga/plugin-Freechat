/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import plugins.Freechat.protocol.RoomName;

/**
 * A line which the user typed in the input line of a room, parsed in the spirit of IRC: a
 * message, or a command which starts with {@code /}. Immutable; it only says what the line
 * asks, and does nothing: the user interface carries it out.
 *
 * The commands:
 * <ul>
 * <li>{@code /join #room} or {@code /join room}: join a room, see {@link RoomName#parse(String)};
 *     </li>
 * <li>{@code /part} or {@code /part #room}: leave the current room, or the given one, whose
 *     {@code #} is required: Freechat publishes no leaving message, so {@code /part bye} is an
 *     error rather than a part of the room "bye";</li>
 * <li>{@code /me text}: an action, which may be empty, as in IRC;</li>
 * <li>{@code /topic text}: set the topic of the current room; {@code /topic} alone shows it, as
 *     in IRC, and {@code /topic -delete} or {@code /cleartopic} clears it;</li>
 * <li>{@code /ignore nick|LXR1} or {@code /ignore LXR1}: ignore a member, given by its name as
 *     shown or a prefix of its ID, and {@code /unignore} to stop;</li>
 * <li>{@code /help}: the list of the commands; what follows it is ignored.</li>
 * </ul>
 * A line which does not start with {@code /} is a message, and {@code //} escapes a leading
 * slash: {@code //etc/fstab} sends {@code /etc/fstab}. Any other command is an error. Words are
 * separated by any white space, the no-break space included.
 */
public final class CommandLine {

	/** What the line asks. */
	public enum Kind {
		/** Nothing: the line is empty or blank. */
		NONE,
		/** Send {@link #getText()} as a message. */
		MESSAGE,
		/** Send {@link #getText()}, which may be empty, as an action, IRC {@code /me}. */
		ACTION,
		/** Join {@link #getRoom()}. */
		JOIN,
		/** Leave {@link #getRoom()}, or the current room if it is null. */
		PART,
		/** Set the topic of the current room to {@link #getText()}, which may be empty. */
		TOPIC,
		/** Show the topic of the current room. */
		SHOW_TOPIC,
		/** Ignore the member which {@link #getText()} names. */
		IGNORE,
		/** Stop ignoring the member which {@link #getText()} names. */
		UNIGNORE,
		/** Show the list of the commands. */
		HELP,
		/** The line is not valid: see {@link #getError()}. */
		ERROR
	}

	/** Why a line is not valid. */
	public enum Error {
		/** No such command; {@link #getText()} is the command as typed, with its slash. */
		UNKNOWN_COMMAND,
		/** A command of IRC which Freechat does not have yet, such as {@code /msg}. */
		NOT_SUPPORTED,
		/** The command needs an argument. */
		MISSING_ARGUMENT,
		/** The command has more arguments than it takes. */
		TOO_MANY_ARGUMENTS,
		/** The room name is not valid; {@link #getText()} says why, in English. */
		INVALID_ROOM,
		/**
		 * {@code /part} with a word which is not a room, such as {@code /part bye}: Freechat
		 * publishes no leaving message. {@link #getText()} is the argument.
		 */
		NO_LEAVING_MESSAGE
	}

	/** The argument of {@code /topic} which clears the topic, as in irssi. */
	public static final String DELETE_TOPIC = "-delete";

	/** The commands of IRC which Freechat may have one day, but not yet. */
	private static final String[] NOT_SUPPORTED_COMMANDS = { "msg", "query", "nick" };

	private final Kind kind;
	private final String command;
	private final String text;
	private final RoomName room;
	private final Error error;

	private CommandLine(Kind kind, String command, String text, RoomName room, Error error) {
		this.kind = kind;
		this.command = command;
		this.text = text;
		this.room = room;
		this.error = error;
	}

	/**
	 * Parses a line as the user typed it.
	 *
	 * @param line The line, or null, which gives {@link Kind#NONE}.
	 */
	public static CommandLine parse(String line) {
		if(line == null || strip(line).isEmpty())
			return new CommandLine(Kind.NONE, null, "", null, null);
		if(!line.startsWith("/"))
			return new CommandLine(Kind.MESSAGE, null, line, null, null);
		if(line.startsWith("//"))
			return new CommandLine(Kind.MESSAGE, null, line.substring(1), null, null);

		int space = indexOfSeparator(line);
		String typed = space < 0 ? line : line.substring(0, space);
		String command = typed.substring(1).toLowerCase(Locale.ROOT);
		String argument = space < 0 ? "" : stripLeading(line.substring(space));

		switch(command) {
			case "me":
				return new CommandLine(Kind.ACTION, command, argument, null, null);
			case "topic":
				if(strip(argument).isEmpty())
					return new CommandLine(Kind.SHOW_TOPIC, command, "", null, null);
				if(strip(argument).equals(DELETE_TOPIC))
					return new CommandLine(Kind.TOPIC, command, "", null, null);
				return new CommandLine(Kind.TOPIC, command, argument, null, null);
			case "cleartopic":
				if(!strip(argument).isEmpty())
					return error(command, Error.TOO_MANY_ARGUMENTS, "");
				return new CommandLine(Kind.TOPIC, command, "", null, null);
			case "join":
				return parseRoomCommand(Kind.JOIN, command, argument);
			case "part":
				return parsePart(command, argument);
			case "ignore":
				return parseMemberCommand(Kind.IGNORE, command, argument);
			case "unignore":
				return parseMemberCommand(Kind.UNIGNORE, command, argument);
			case "help":
				// "/help join" shows the whole list too: it is short.
				return new CommandLine(Kind.HELP, command, "", null, null);
			default:
				for(String notSupported : NOT_SUPPORTED_COMMANDS) {
					if(notSupported.equals(command))
						return error(command, Error.NOT_SUPPORTED, typed);
				}
				return error(command, Error.UNKNOWN_COMMAND, typed);
		}
	}

	private static CommandLine parseRoomCommand(Kind kind, String command, String argument) {
		String[] words = words(argument);
		if(words.length == 0)
			return error(command, Error.MISSING_ARGUMENT, "");
		if(words.length > 1)
			return error(command, Error.TOO_MANY_ARGUMENTS, "");
		return room(kind, command, words[0]);
	}

	/** {@code /part}, or {@code /part #room}: the {@code #} tells a room from a message. */
	private static CommandLine parsePart(String command, String argument) {
		String[] words = words(argument);
		if(words.length == 0)
			return new CommandLine(Kind.PART, command, "", null, null);
		if(words.length > 1 || !words[0].startsWith("#"))
			return error(command, Error.NO_LEAVING_MESSAGE, strip(argument));
		return room(Kind.PART, command, words[0]);
	}

	private static CommandLine room(Kind kind, String command, String name) {
		try {
			return new CommandLine(kind, command, "", RoomName.parse(name), null);
		} catch(IllegalArgumentException e) {
			return error(command, Error.INVALID_ROOM, e.getMessage());
		}
	}

	/** The member is named by the rest of the line: a nickname may contain spaces. */
	private static CommandLine parseMemberCommand(Kind kind, String command, String argument) {
		String target = strip(argument);
		if(target.isEmpty())
			return error(command, Error.MISSING_ARGUMENT, "");
		return new CommandLine(kind, command, target, null, null);
	}

	private static CommandLine error(String command, Error error, String text) {
		return new CommandLine(Kind.ERROR, command, text, null, error);
	}

	/** @return Whether the character separates words: any white space, no-break included. */
	static boolean isSeparator(char c) {
		return Character.isWhitespace(c) || Character.isSpaceChar(c);
	}

	private static int indexOfSeparator(String s) {
		for(int i = 0; i < s.length(); i++) {
			if(isSeparator(s.charAt(i)))
				return i;
		}
		return -1;
	}

	private static String stripLeading(String s) {
		int start = 0;
		while(start < s.length() && isSeparator(s.charAt(start)))
			start++;
		return s.substring(start);
	}

	/** @return The text without the separators at its start and its end. */
	static String strip(String s) {
		String leading = stripLeading(s);
		int end = leading.length();
		while(end > 0 && isSeparator(leading.charAt(end - 1)))
			end--;
		return leading.substring(0, end);
	}

	private static String[] words(String s) {
		String stripped = strip(s);
		if(stripped.isEmpty())
			return new String[0];
		List<String> words = new ArrayList<String>();
		int start = 0;
		for(int i = 0; i <= stripped.length(); i++) {
			if(i == stripped.length() || isSeparator(stripped.charAt(i))) {
				if(i > start)
					words.add(stripped.substring(start, i));
				start = i + 1;
			}
		}
		return words.toArray(new String[words.size()]);
	}

	public Kind getKind() {
		return kind;
	}

	/**
	 * @return The name of the command in lower case, without its slash, for example "join";
	 *     null for {@link Kind#NONE} and {@link Kind#MESSAGE}.
	 */
	public String getCommand() {
		return command;
	}

	/**
	 * @return The text of a message, an action or a topic; the member named by
	 *     {@link Kind#IGNORE} and {@link Kind#UNIGNORE}; the detail of an error, see
	 *     {@link Error}. Never null, may be empty.
	 */
	public String getText() {
		return text;
	}

	/** @return The room of {@link Kind#JOIN} and {@link Kind#PART}, or null. */
	public RoomName getRoom() {
		return room;
	}

	/** @return Why the line is not valid, for {@link Kind#ERROR}, or null. */
	public Error getError() {
		return error;
	}

	@Override public String toString() {
		return kind + (command != null ? " /" + command : "") + (room != null ? " #" + room : "")
			+ (error != null ? " " + error : "") + (text.isEmpty() ? "" : ": " + text);
	}
}
