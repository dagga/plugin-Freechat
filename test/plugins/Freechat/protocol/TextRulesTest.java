/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static plugins.Freechat.protocol.ProtocolTestData.U_10D800;
import static plugins.Freechat.protocol.ProtocolTestData.U_2D800;
import static plugins.Freechat.protocol.ProtocolTestData.utf8;
import static plugins.Freechat.protocol.TextRules.MAX_MESSAGE_BYTES;
import static plugins.Freechat.protocol.TextRules.MAX_TOPIC_BYTES;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.Test;

public final class TextRulesTest {

	@Test
	public void testSanitizeRemovesControlCharacters() {
		assertEquals("abc", TextRules.sanitize("a\u0000b\u001fc"));
		assertEquals("ab", TextRules.sanitize("a\tb\r\n"));
		assertEquals("ab", TextRules.sanitize("a\u007fb"));
		StringBuilder all = new StringBuilder();
		for(char c = 0; c <= 0x1f; c++)
			all.append(c);
		all.append('\u007f');
		assertEquals("", TextRules.sanitize(all.toString()));
		// Not control characters for section 4.4: kept.
		assertEquals("a\u0080\u009f\u00a0b", TextRules.sanitize("a\u0080\u009f\u00a0b"));
		assertEquals("=;.# ", TextRules.sanitize("=;.# "));
	}

	@Test
	public void testSanitizeRemovesIrcFormatting() {
		// Bold, italic, underline, strike-through, monospace, reverse, reset.
		assertEquals("bold italic under strike mono rev reset", TextRules.sanitize(
			"\u0002bold\u0002 \u001ditalic\u001d \u001funder\u001f \u001estrike\u001e "
			+ "\u0011mono\u0011 \u0016rev\u0016 \u000freset"));
	}

	@Test
	public void testSanitizeRemovesIrcColoursWithTheirParameters() {
		assertEquals("red", TextRules.sanitize("\u000304red"));
		assertEquals("red on blue", TextRules.sanitize("\u00034,12red on blue\u0003"));
		assertEquals("1 is a digit", TextRules.sanitize("\u000312,031 is a digit"));
		assertEquals("plain", TextRules.sanitize("\u0003plain"));
		// A comma without a background colour is text.
		assertEquals(",text", TextRules.sanitize("\u00035,text"));
		assertEquals(",5 text", TextRules.sanitize("\u0003,5 text"));
		// At most 2 digits of colour.
		assertEquals("3 apples", TextRules.sanitize("\u0003123 apples"));
		// Hexadecimal colours.
		assertEquals("hex", TextRules.sanitize("\u0004FF00aahex"));
		assertEquals("hex", TextRules.sanitize("\u0004FF00aa,000000hex"));
		assertEquals("hex", TextRules.sanitize("\u0004hex"));
	}

	@Test
	public void testSanitizeRemovesUnpairedSurrogates() {
		assertEquals("ab", TextRules.sanitize("a\ud83db"));
		assertEquals("ab", TextRules.sanitize("a\ude00b"));
		assertEquals("a", TextRules.sanitize("a\ud83d"));
		assertEquals("\ud83d\ude00", TextRules.sanitize("\ud83d\ude00"));
		assertEquals("\ud83d\ude00", TextRules.sanitize("\ude00\ud83d\ude00\ud83d"));
	}

	@Test
	public void testUtf8Length() {
		assertEquals(0, TextRules.utf8Length(""));
		assertEquals(1, TextRules.utf8Length("a"));
		assertEquals(2, TextRules.utf8Length("\u00e9"));
		assertEquals(3, TextRules.utf8Length("\u20ac"));
		assertEquals(4, TextRules.utf8Length("\ud83d\ude00"));
		Random random = new Random(2);
		for(int i = 0; i < 100; i++) {
			String text = ProtocolTestData.randomText(random, 500);
			assertEquals(ProtocolTestData.utf8(text).length, TextRules.utf8Length(text));
		}
	}

	/** Code points above U+FFFF whose low 16 bits look like a surrogate take 4 bytes too. */
	@Test
	public void testCharactersOf4BytesInTheRangeOfSurrogates() {
		for(String c : new String[] { U_2D800, U_10D800, new String(Character.toChars(0x1D800)),
				new String(Character.toChars(0x2DFFF)) }) {
			assertEquals(4, utf8(c).length);
			assertEquals(4, TextRules.utf8Length(c));
			assertEquals(c, TextRules.sanitize(c));
		}
		String max = ProtocolTestData.repeat(U_2D800, 100);
		assertEquals(400, utf8(max).length);
		assertEquals(400, TextRules.utf8Length(max));
		assertTrue(TextRules.isValid(max, MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid(max + U_10D800, MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid(max + "a", MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid(ProtocolTestData.repeat(U_10D800, 51), MAX_TOPIC_BYTES));

		assertEquals(Arrays.asList(max, U_2D800),
			TextRules.split(max + U_2D800, MAX_MESSAGE_BYTES));
		List<String> texts = TextRules.toMessageTexts(ProtocolTestData.repeat(U_10D800, 250));
		assertEquals(3, texts.size());
		for(String text : texts)
			assertTrue(utf8(text).length <= MAX_MESSAGE_BYTES);
		assertEquals(ProtocolTestData.repeat(U_10D800, 100), texts.get(0));

		assertEquals(ProtocolTestData.repeat(U_10D800, 50),
			TextRules.truncate(ProtocolTestData.repeat(U_10D800, 51), MAX_TOPIC_BYTES));
		assertEquals("abc" + ProtocolTestData.repeat(U_2D800, 49),
			TextRules.truncate("abc" + ProtocolTestData.repeat(U_2D800, 50), MAX_TOPIC_BYTES));
	}

	/** utf8Length, isValid, split and truncate agree with Java's encoder on random texts of
	 *  any code point. */
	@Test
	public void testLengthsAgreeWithTheEncoder() {
		Random random = new Random(15);
		for(int i = 0; i < 500; i++) {
			StringBuilder text = new StringBuilder();
			for(int j = random.nextInt(300); j > 0; j--) {
				int codePoint;
				do {
					codePoint = random.nextInt(Character.MAX_CODE_POINT + 1);
				} while(Character.getType(codePoint) == Character.SURROGATE
					|| codePoint <= 0x1f || codePoint == 0x7f);
				text.appendCodePoint(codePoint);
			}
			String value = text.toString();
			assertEquals(utf8(value).length, TextRules.utf8Length(value));
			assertEquals(utf8(value).length <= MAX_MESSAGE_BYTES,
				TextRules.isValid(value, MAX_MESSAGE_BYTES));
			for(String part : TextRules.split(value, MAX_MESSAGE_BYTES))
				assertTrue(utf8(part).length <= MAX_MESSAGE_BYTES);
			String start = TextRules.truncate(value, MAX_TOPIC_BYTES);
			assertTrue(utf8(start).length <= MAX_TOPIC_BYTES);
			assertTrue(value.startsWith(start));
		}
	}

	@Test
	public void testIsValid() {
		assertTrue(TextRules.isValid("", MAX_MESSAGE_BYTES));
		assertTrue(TextRules.isValid("hello = world; #room", MAX_MESSAGE_BYTES));
		assertTrue(TextRules.isValid(ProtocolTestData.maximalText('x'), MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid(ProtocolTestData.maximalText('x') + "x",
			MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid(null, MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid("a\tb", MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid("a\u0003" + "4b", MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid("a\u007f", MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid("\u0001ACTION waves\u0001", MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid("a\ud83d", MAX_MESSAGE_BYTES));
		assertFalse(TextRules.isValid("\ude00a", MAX_MESSAGE_BYTES));
		assertTrue(TextRules.isValid("\ud83d\ude00", 4));
		assertFalse(TextRules.isValid("\ud83d\ude00", 3));
	}

	@Test
	public void testSplitAscii() {
		assertEquals(Collections.emptyList(), TextRules.split("", MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList("short"), TextRules.split("short", MAX_MESSAGE_BYTES));
		String text = repeat('a', 1000);
		List<String> parts = TextRules.split(text, MAX_MESSAGE_BYTES);
		assertEquals(Arrays.asList(repeat('a', 400), repeat('a', 400), repeat('a', 200)), parts);
		assertEquals(Arrays.asList(repeat('a', 400)),
			TextRules.split(repeat('a', 400), MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList(repeat('a', 400), "a"),
			TextRules.split(repeat('a', 401), MAX_MESSAGE_BYTES));
	}

	/** A character whose UTF-8 sequence would cross the limit goes whole into the next text. */
	@Test
	public void testSplitNeverCutsAUtf8Sequence() {
		assertEquals(Arrays.asList(repeat('a', 399), "\u00e9"),
			TextRules.split(repeat('a', 399) + "\u00e9", MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList(repeat('a', 398), "\u20ac"),
			TextRules.split(repeat('a', 398) + "\u20ac", MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList(repeat('a', 397), "\ud83d\ude00b"),
			TextRules.split(repeat('a', 397) + "\ud83d\ude00b", MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList(repeat('a', 396) + "\ud83d\ude00", "b"),
			TextRules.split(repeat('a', 396) + "\ud83d\ude00b", MAX_MESSAGE_BYTES));
		// 134 characters of 3 bytes: 133 fit in 399 bytes.
		List<String> parts = TextRules.split(repeat('\u4e2d', 134), MAX_MESSAGE_BYTES);
		assertEquals(Arrays.asList(repeat('\u4e2d', 133), "\u4e2d"), parts);
	}

	@Test
	public void testSplitRandomTexts() {
		Random random = new Random(3);
		for(int i = 0; i < 200; i++) {
			StringBuilder text = new StringBuilder();
			int pieces = random.nextInt(8);
			for(int j = 0; j < pieces; j++)
				text.append(ProtocolTestData.randomText(random, 500));
			List<String> parts = TextRules.split(text.toString(), MAX_MESSAGE_BYTES);
			StringBuilder joined = new StringBuilder();
			for(int j = 0; j < parts.size(); j++) {
				String part = parts.get(j);
				assertTrue(TextRules.isValid(part, MAX_MESSAGE_BYTES));
				assertFalse(part.isEmpty());
				// Every part but the last is full: the next character did not fit.
				if(j < parts.size() - 1) {
					String next = parts.get(j + 1);
					int nextLength = TextRules.utf8Length(
						next.substring(0, Character.charCount(next.codePointAt(0))));
					assertTrue(TextRules.utf8Length(part) + nextLength > MAX_MESSAGE_BYTES);
				}
				joined.append(part);
			}
			assertEquals(text.toString(), joined.toString());
		}
	}

	@Test(expected = IllegalArgumentException.class)
	public void testSplitNeedsRoomForOneCharacter() {
		TextRules.split("abc", 3);
	}

	@Test
	public void testToMessageTexts() {
		assertEquals(Collections.emptyList(), TextRules.toMessageTexts("\u0002\u000304\u000f"));
		assertEquals(Arrays.asList("red text"), TextRules.toMessageTexts("\u000304red\u0003 text"));
		List<String> texts = TextRules.toMessageTexts("\u0002" + repeat('\u00e9', 201));
		assertEquals(Arrays.asList(repeat('\u00e9', 200), "\u00e9"), texts);
	}

	/** Section 4.4: a CTCP ACTION is published with the action flag, any other CTCP never. */
	@Test
	public void testCtcp() {
		assertEquals(Collections.emptyList(), TextRules.toMessageTexts("\u0001VERSION\u0001"));
		assertEquals(Collections.emptyList(), TextRules.toMessageTexts("\u0001PING 123\u0001"));
		assertEquals(Collections.emptyList(), TextRules.toMessageTexts("\u0001ACTIONS\u0001"));
		assertEquals(Collections.emptyList(), TextRules.toMessageTexts("\u0001"));
		assertFalse(TextRules.isCtcpAction("\u0001VERSION\u0001"));
		assertFalse(TextRules.isCtcpAction("\u0001ACTIONS waves\u0001"));

		assertTrue(TextRules.isCtcpAction("\u0001ACTION waves\u0001"));
		assertEquals(Arrays.asList("waves"),
			TextRules.toMessageTexts("\u0001ACTION waves\u0001"));
		// Some clients leave out the closing delimiter.
		assertTrue(TextRules.isCtcpAction("\u0001ACTION waves"));
		assertEquals(Arrays.asList("waves"), TextRules.toMessageTexts("\u0001ACTION waves"));
		assertEquals(Arrays.asList(" two"),
			TextRules.toMessageTexts("\u0001ACTION  two\u0001"));
		assertEquals(Arrays.asList("red"),
			TextRules.toMessageTexts("\u0001ACTION \u000304red\u0001"));
		// An action without text is one empty text (section 4.4).
		for(String empty : new String[] { "\u0001ACTION\u0001", "\u0001ACTION \u0001",
				"\u0001ACTION", "\u0001ACTION \u0002\u0001" }) {
			assertTrue(TextRules.isCtcpAction(empty));
			assertEquals(Arrays.asList(""), TextRules.toMessageTexts(empty));
		}
		assertEquals(Arrays.asList(repeat('a', 400), "a"),
			TextRules.toMessageTexts("\u0001ACTION " + repeat('a', 401) + "\u0001"));

		// Not a CTCP: an ordinary line.
		assertFalse(TextRules.isCtcpAction("ACTION waves"));
		assertEquals(Arrays.asList("ACTION waves"), TextRules.toMessageTexts("ACTION waves"));
		assertFalse(TextRules.isCtcpAction("hello"));
	}

	@Test
	public void testTruncate() {
		assertEquals("", TextRules.truncate("", 200));
		assertEquals("abc", TextRules.truncate("abc", 200));
		assertEquals(repeat('a', 200), TextRules.truncate(repeat('a', 250), 200));
		assertEquals(repeat('a', 199), TextRules.truncate(repeat('a', 199) + "\u00e9", 200));
		assertEquals(repeat('a', 197), TextRules.truncate(repeat('a', 197) + "\ud83d\ude00", 200));
		assertEquals(repeat('a', 196) + "\ud83d\ude00",
			TextRules.truncate(repeat('a', 196) + "\ud83d\ude00", 200));
	}

	static String repeat(char c, int count) {
		char[] chars = new char[count];
		Arrays.fill(chars, c);
		return new String(chars);
	}
}
