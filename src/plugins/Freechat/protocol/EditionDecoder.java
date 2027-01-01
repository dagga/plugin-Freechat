/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static plugins.Freechat.protocol.EditionFields.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import freenet.support.Logger;
import freenet.support.SimpleFieldSet;
import plugins.Freechat.protocol.InvalidEditionException.Reason;

/**
 * Reads an edition fetched from the network and applies the validation of section 6 of
 * doc/protocol.md. Everything it reads comes from other members, so it is checked strictly:
 * an edition which breaks a rule is refused as a whole with an
 * {@link InvalidEditionException}, except an invalid {@code Seen} entry, which is only ignored.
 *
 * fred's {@link SimpleFieldSet} is lenient: it decodes malformed UTF-8 as U+FFFD, keeps the
 * first of two equal keys, splits lines on carriage returns, trims keys, skips empty lines and
 * comments, and accepts a missing end marker. So the text is checked first, then given to
 * SimpleFieldSet, which then reads exactly the lines that were checked.
 */
public final class EditionDecoder {

	/**
	 * How far in the future a time may be, in seconds: a later one is replaced by the time of
	 * reception (section 6), so that a wrong clock cannot put messages after all the others.
	 */
	public static final long MAX_FUTURE_SECONDS = 10 * 60;

	/** At most this many bytes of a value from the network go into an exception or the log. */
	private static final int MAX_QUOTED_LENGTH = 50;

	private EditionDecoder() {}

	/**
	 * @param data The edition, decompressed.
	 * @param expectedRoom The room of the USK which the edition was fetched from.
	 * @param receptionTime When the edition was received, in seconds since 1970-01-01 UTC.
	 * @return The edition, with every time rounded down to the minute, and a time more than
	 *     {@link #MAX_FUTURE_SECONDS} in the future replaced by the reception time.
	 * @throws InvalidEditionException If the node must drop the edition. Its message is meant
	 *     for the log.
	 */
	public static Edition decode(byte[] data, RoomName expectedRoom, long receptionTime)
			throws InvalidEditionException {
		if(receptionTime < 0)
			throw new IllegalArgumentException("Negative reception time: " + receptionTime);
		if(data.length > Edition.MAX_BYTES) {
			throw new InvalidEditionException(Reason.TOO_LARGE, data.length + " bytes, more than "
				+ Edition.MAX_BYTES);
		}
		String[] lines = checkLines(decodeUtf8(data));
		SimpleFieldSet fields;
		try {
			fields = new SimpleFieldSet(lines, false, true, false);
		} catch(IOException e) {
			throw new InvalidEditionException(Reason.INVALID_ENCODING, e.toString());
		}

		// The version first: another version may have other fields. Like every number, it may
		// have leading zeros (section 4.1).
		String version = required(fields, VERSION);
		if(!isDigits(version) || !version.replaceFirst("^0+", "").equals(
				Integer.toString(Edition.VERSION))) {
			throw new InvalidEditionException(Reason.UNSUPPORTED_VERSION, "Version "
				+ quote(version));
		}
		String room = required(fields, ROOM);
		if(!room.equals(expectedRoom.toString())) {
			throw new InvalidEditionException(Reason.WRONG_ROOM, "Room " + quote(room)
				+ " in the key of room " + expectedRoom);
		}
		long time = parseTime(TIME, required(fields, TIME), receptionTime);
		String presenceValue = required(fields, PRESENCE);
		Presence presence = Presence.fromValue(presenceValue);
		if(presence == null) {
			throw new InvalidEditionException(Reason.INVALID_ENCODING, "Presence "
				+ quote(presenceValue));
		}
		Topic topic = readTopic(fields, receptionTime);
		List<Message> messages = readMessages(fields, receptionTime);
		List<String> seen = readSeen(fields, expectedRoom);
		return new Edition(expectedRoom, time, presence, topic, messages, seen);
	}

	private static String decodeUtf8(byte[] data) throws InvalidEditionException {
		try {
			// Strict: String's constructor would replace a malformed sequence silently.
			return StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(data)).toString();
		} catch(CharacterCodingException e) {
			throw new InvalidEditionException(Reason.INVALID_ENCODING, "Not valid UTF-8: " + e);
		}
	}

	/**
	 * Checks the lines of section 4.1 and returns them, the last one being {@code End}:
	 * separated by line feeds, the last one optionally followed by a line feed, every line
	 * before {@code End} a {@code key=value} with a key of printable ASCII, no key twice, no
	 * carriage return, nothing after {@code End}.
	 */
	private static String[] checkLines(String text) throws InvalidEditionException {
		if(text.indexOf('\r') >= 0)
			throw new InvalidEditionException(Reason.INVALID_ENCODING, "Carriage return");
		String body = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
		String[] lines = body.split("\n", -1);
		if(!lines[lines.length - 1].equals(END)) {
			throw new InvalidEditionException(Reason.INVALID_ENCODING, "The last line is not "
				+ END + ": " + quote(lines[lines.length - 1]));
		}
		Set<String> keys = new HashSet<String>();
		for(int i = 0; i < lines.length - 1; i++) {
			String line = lines[i];
			int separator = line.indexOf(SimpleFieldSet.KEYVALUE_SEPARATOR_CHAR);
			if(separator < 0) {
				throw new InvalidEditionException(Reason.INVALID_ENCODING, "Line " + (i + 1)
					+ " has no '=': " + quote(line));
			}
			String key = line.substring(0, separator);
			if(!isValidKey(key)) {
				throw new InvalidEditionException(Reason.INVALID_ENCODING, "Invalid key on line "
					+ (i + 1) + ": " + quote(key));
			}
			if(!keys.add(key))
				throw new InvalidEditionException(Reason.INVALID_ENCODING, "Key twice: " + key);
		}
		return lines;
	}

	/**
	 * A key of printable ASCII without spaces, made of non-empty parts separated by dots, which
	 * does not start with {@code #}: SimpleFieldSet would read such a line as a comment.
	 */
	private static boolean isValidKey(String key) {
		if(key.isEmpty() || key.charAt(0) == '#')
			return false;
		char previous = SimpleFieldSet.MULTI_LEVEL_CHAR;
		for(int i = 0; i < key.length(); i++) {
			char c = key.charAt(i);
			if(c < 0x21 || c > 0x7E)
				return false;
			if(c == SimpleFieldSet.MULTI_LEVEL_CHAR && previous == SimpleFieldSet.MULTI_LEVEL_CHAR)
				return false;
			previous = c;
		}
		return previous != SimpleFieldSet.MULTI_LEVEL_CHAR;
	}

	private static String required(SimpleFieldSet fields, String key)
			throws InvalidEditionException {
		String value = fields.get(key);
		if(value == null)
			throw new InvalidEditionException(Reason.INVALID_ENCODING, "No " + key);
		return value;
	}

	private static Topic readTopic(SimpleFieldSet fields, long receptionTime)
			throws InvalidEditionException {
		String text = fields.get(TOPIC);
		String time = fields.get(TOPIC_TIME);
		if(text == null && time == null)
			return null;
		if(text == null || time == null) {
			throw new InvalidEditionException(Reason.INVALID_ENCODING, TOPIC + " and "
				+ TOPIC_TIME + " go together");
		}
		if(!TextRules.isValid(text, TextRules.MAX_TOPIC_BYTES)) {
			throw new InvalidEditionException(Reason.INVALID_TEXT, "Topic of "
				+ TextRules.utf8Length(text) + " bytes or with a control character: "
				+ quote(text));
		}
		return new Topic(text, parseTime(TOPIC_TIME, time, receptionTime),
			parseNumber(TOPIC_TIME, time));
	}

	/**
	 * The messages {@code Message.<i>.*}, whose indices must be 0 to n - 1. A name under
	 * {@code Message} which is not made of digits, such as {@code Message.Foo.Bar}, is an
	 * unknown key, ignored so that a later minor change can add one (section 4.1). A name of
	 * digits with a leading zero or out of range is an invalid index.
	 */
	private static List<Message> readMessages(SimpleFieldSet fields, long receptionTime)
			throws InvalidEditionException {
		List<Message> messages = new ArrayList<Message>();
		SimpleFieldSet messageFields = fields.subset(MESSAGE);
		if(messageFields == null)
			return messages;
		// The direct values, such as Message.Foo=bar, are unknown keys too.
		List<String> names = new ArrayList<String>();
		for(String name : messageFields.namesOfDirectSubsets()) {
			if(isDigits(name))
				names.add(name);
		}
		SimpleFieldSet[] byIndex = new SimpleFieldSet[names.size()];
		for(String name : names) {
			int index = parseIndex(name);
			if(index < 0 || index >= byIndex.length) {
				throw new InvalidEditionException(Reason.INVALID_ENCODING, "The indices of the "
					+ names.size() + " messages are not 0 to " + (names.size() - 1) + ": "
					+ MESSAGE + "." + quote(name));
			}
			byIndex[index] = messageFields.subset(name);
		}
		for(int i = 0; i < byIndex.length; i++) {
			SimpleFieldSet message = byIndex[i];
			String prefix = MESSAGE + "." + i + ".";
			long number = parseNumber(prefix + MESSAGE_NUMBER,
				required(message, MESSAGE_NUMBER, prefix));
			long time = parseTime(prefix + MESSAGE_TIME, required(message, MESSAGE_TIME, prefix),
				receptionTime);
			String text = required(message, MESSAGE_TEXT, prefix);
			if(!TextRules.isValid(text, TextRules.MAX_MESSAGE_BYTES)) {
				throw new InvalidEditionException(Reason.INVALID_TEXT, prefix + MESSAGE_TEXT
					+ " of " + TextRules.utf8Length(text)
					+ " bytes or with a control character: " + quote(text));
			}
			boolean action = parseAction(prefix + MESSAGE_ACTION, message.get(MESSAGE_ACTION));
			if(!messages.isEmpty() && number <= messages.get(messages.size() - 1).getNumber()) {
				throw new InvalidEditionException(Reason.NUMBERS_NOT_INCREASING, prefix
					+ MESSAGE_NUMBER + " " + number + " after "
					+ messages.get(messages.size() - 1).getNumber());
			}
			messages.add(new Message(number, time, text, action));
		}
		return messages;
	}

	private static String required(SimpleFieldSet message, String key, String prefix)
			throws InvalidEditionException {
		String value = message.get(key);
		if(value == null)
			throw new InvalidEditionException(Reason.INVALID_ENCODING, "No " + prefix + key);
		return value;
	}

	private static boolean parseAction(String key, String value) throws InvalidEditionException {
		if(value == null || value.equals("false"))
			return false;
		if(value.equals("true"))
			return true;
		throw new InvalidEditionException(Reason.INVALID_ENCODING, key + " " + quote(value));
	}

	/**
	 * The {@code Seen.<j>} entries in increasing {@code <j>}. An invalid entry is only ignored
	 * (section 6): an entry with an invalid index or ID, an ID listed twice, and the entries
	 * after the first {@link Edition#MAX_SEEN} valid ones. A name which is not made of digits
	 * is an unknown key.
	 *
	 * The ignored entries are logged in a single line per edition, at level MINOR: an edition
	 * may hold a hundred of them and arrives every 20 to 30 s, which must not flood the log.
	 */
	private static List<String> readSeen(SimpleFieldSet fields, RoomName room) {
		List<String> seen = new ArrayList<String>();
		SimpleFieldSet seenFields = fields.subset(SEEN);
		if(seenFields == null)
			return seen;
		int ignored = 0;
		String firstIgnored = null;
		TreeMap<Integer, String> byIndex = new TreeMap<Integer, String>();
		for(Map.Entry<String, String> entry : seenFields.directKeyValues().entrySet()) {
			if(!isDigits(entry.getKey()))
				continue;
			int index = parseIndex(entry.getKey());
			if(index < 0) {
				if(ignored++ == 0)
					firstIgnored = SEEN + "." + quote(entry.getKey()) + ": invalid index";
			} else
				byIndex.put(index, entry.getValue());
		}
		for(Map.Entry<Integer, String> entry : byIndex.entrySet()) {
			String id = entry.getValue();
			String why = null;
			if(!IdentityIds.isValid(id))
				why = "invalid identity ID " + quote(id);
			else if(seen.contains(id))
				why = "identity ID listed twice";
			else if(seen.size() == Edition.MAX_SEEN)
				why = "more than " + Edition.MAX_SEEN + " entries";
			else
				seen.add(id);
			if(why != null && ignored++ == 0)
				firstIgnored = SEEN + "." + entry.getKey() + ": " + why;
		}
		if(ignored > 0) {
			Logger.minor(EditionDecoder.class, "Ignored " + ignored + " Seen entries of an"
				+ " edition in #" + room + ", the first one " + firstIgnored);
		}
		return seen;
	}

	private static boolean isDigits(String value) {
		if(value.isEmpty())
			return false;
		for(int i = 0; i < value.length(); i++) {
			if(value.charAt(i) < '0' || value.charAt(i) > '9')
				return false;
		}
		return true;
	}

	/** The index {@code <i>} or {@code <j>} in its only form, without leading zero, or -1. */
	private static int parseIndex(String value) {
		if(!isDigits(value) || value.length() > 9 || (value.length() > 1 && value.charAt(0) == '0'))
			return -1;
		return Integer.parseInt(value);
	}

	/** A decimal number of 0 or more: digits only, no sign, leading zeros allowed. */
	private static long parseNumber(String key, String value) throws InvalidEditionException {
		if(isDigits(value)) {
			try {
				return Long.parseLong(value);
			} catch(NumberFormatException e) {
				// Too large: same error as below.
			}
		}
		throw new InvalidEditionException(Reason.INVALID_ENCODING, key + " is not a number: "
			+ quote(value));
	}

	/** A time as section 6 reads it: in the future by at most {@link #MAX_FUTURE_SECONDS},
	 *  else the reception time, then rounded down to the minute. */
	private static long parseTime(String key, String value, long receptionTime)
			throws InvalidEditionException {
		long time = parseNumber(key, value);
		if(time > receptionTime + MAX_FUTURE_SECONDS)
			time = receptionTime;
		return Edition.roundDownToMinute(time);
	}

	/** A value from the network as it may go into a log: one line, short, in quotes. */
	private static String quote(String value) {
		String clean = TextRules.sanitize(value);
		String start = TextRules.truncate(clean, MAX_QUOTED_LENGTH);
		return "\"" + start + (start.length() < clean.length() ? "...\"" : "\"");
	}
}
