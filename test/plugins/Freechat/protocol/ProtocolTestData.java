/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import freenet.support.Base64;

/** Data shared by the tests of the protocol. */
final class ProtocolTestData {

	static final RoomName ROOM = RoomName.parse("hyphanet");

	/** The example edition of section 4.2 of doc/protocol.md. */
	static final String EXAMPLE =
		"Version=1\n"
		+ "Room=hyphanet\n"
		+ "Time=1797199200\n"
		+ "Presence=here\n"
		+ "Message.0.Number=41\n"
		+ "Message.0.Time=1797199080\n"
		+ "Message.0.Text=hello\n"
		+ "Message.1.Number=42\n"
		+ "Message.1.Time=1797199140\n"
		+ "Message.1.Text=anyone running build 1507?\n"
		+ "End\n";

	/** The time of the example edition. */
	static final long EXAMPLE_TIME = 1797199200L;

	/**
	 * Characters of 4 bytes in UTF-8 whose code point has low 16 bits in the range of the
	 * surrogates, U+D800 to U+DFFF: a length computed on a char instead of the code point
	 * would count them as unpaired surrogates.
	 */
	static final String U_2D800 = new String(Character.toChars(0x2D800));
	static final String U_10D800 = new String(Character.toChars(0x10D800));

	/** A room name of the maximal length. */
	static final RoomName LONGEST_ROOM = RoomName.parse("abcdefghijklmnopqrstuvwxyz-_0123");

	private ProtocolTestData() {}

	/** A valid identity ID, made from a random routing key. */
	static String randomId(Random random) {
		byte[] routingKey = new byte[IdentityIds.ROUTING_KEY_LENGTH];
		random.nextBytes(routingKey);
		return Base64.encode(routingKey);
	}

	static List<String> randomIds(Random random, int count) {
		List<String> ids = new ArrayList<String>();
		for(int i = 0; i < count; i++)
			ids.add(randomId(random));
		return ids;
	}

	/** A text of exactly {@link TextRules#MAX_MESSAGE_BYTES} bytes mixing 1, 2, 3 and 4 bytes
	 *  sequences. */
	static String maximalText(char filler) {
		StringBuilder text = new StringBuilder("\u00e9\u20ac\ud83d\ude00"); // 2 + 3 + 4 bytes
		while(TextRules.utf8Length(text.toString()) < TextRules.MAX_MESSAGE_BYTES)
			text.append(filler);
		return text.toString();
	}

	/** A random text which follows section 4.4, of at most maxBytes, with characters of every
	 *  size, '=' and spaces. */
	static String randomText(Random random, int maxBytes) {
		String[] pieces = { "a", "Z", "=", " ", "\u00e9", "\u20ac", "\ud83d\ude00", "\u4e2d",
			";", ".", "#", "~", U_2D800, U_10D800 };
		StringBuilder text = new StringBuilder();
		int target = random.nextInt(maxBytes + 1);
		while(true) {
			String piece = pieces[random.nextInt(pieces.length)];
			if(TextRules.utf8Length(text.toString()) + TextRules.utf8Length(piece) > target)
				return text.toString();
			text.append(piece);
		}
	}

	static String repeat(String text, int count) {
		StringBuilder result = new StringBuilder();
		for(int i = 0; i < count; i++)
			result.append(text);
		return result.toString();
	}

	static byte[] utf8(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	static String utf8(byte[] bytes) {
		return new String(bytes, StandardCharsets.UTF_8);
	}
}
