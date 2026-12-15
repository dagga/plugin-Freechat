/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static plugins.Freechat.protocol.TextRules.MAX_MESSAGE_BYTES;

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
		assertEquals("a\u0080\u009f b", TextRules.sanitize("a\u0080\u009f b"));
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
		assertEquals("😀", TextRules.sanitize("😀"));
		assertEquals("😀", TextRules.sanitize("\ude00😀\ud83d"));
	}

	@Test
	public void testUtf8Length() {
		assertEquals(0, TextRules.utf8Length(""));
		assertEquals(1, TextRules.utf8Length("a"));
		assertEquals(2, TextRules.utf8Length("é"));
		assertEquals(3, TextRules.utf8Length("€"));
		assertEquals(4, TextRules.utf8Length("😀"));
		Random random = new Random(2);
		for(int i = 0; i < 100; i++) {
			String text = ProtocolTestData.randomText(random, 500);
			assertEquals(ProtocolTestData.utf8(text).length, TextRules.utf8Length(text));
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
		assertTrue(TextRules.isValid("😀", 4));
		assertFalse(TextRules.isValid("😀", 3));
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
		assertEquals(Arrays.asList(repeat('a', 399), "é"),
			TextRules.split(repeat('a', 399) + "é", MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList(repeat('a', 398), "€"),
			TextRules.split(repeat('a', 398) + "€", MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList(repeat('a', 397), "😀b"),
			TextRules.split(repeat('a', 397) + "😀b", MAX_MESSAGE_BYTES));
		assertEquals(Arrays.asList(repeat('a', 396) + "😀", "b"),
			TextRules.split(repeat('a', 396) + "😀b", MAX_MESSAGE_BYTES));
		// 134 characters of 3 bytes: 133 fit in 399 bytes.
		List<String> parts = TextRules.split(repeat('中', 134), MAX_MESSAGE_BYTES);
		assertEquals(Arrays.asList(repeat('中', 133), "中"), parts);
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
		List<String> texts = TextRules.toMessageTexts("\u0002" + repeat('é', 201));
		assertEquals(Arrays.asList(repeat('é', 200), "é"), texts);
	}

	@Test
	public void testTruncate() {
		assertEquals("", TextRules.truncate("", 200));
		assertEquals("abc", TextRules.truncate("abc", 200));
		assertEquals(repeat('a', 200), TextRules.truncate(repeat('a', 250), 200));
		assertEquals(repeat('a', 199), TextRules.truncate(repeat('a', 199) + "é", 200));
		assertEquals(repeat('a', 197), TextRules.truncate(repeat('a', 197) + "😀", 200));
		assertEquals(repeat('a', 196) + "😀",
			TextRules.truncate(repeat('a', 196) + "😀", 200));
	}

	static String repeat(char c, int count) {
		char[] chars = new char[count];
		Arrays.fill(chars, c);
		return new String(chars);
	}
}
