/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import plugins.Freechat.chat.ChatMember;

public final class IrcNicksTest {

	private static final String ID = "LXR1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";

	private static String nick(String nickname) {
		return IrcNicks.nickname(new ChatMember(ID, nickname));
	}

	@Test public void validatesNicknames() {
		assertTrue(IrcNicks.isValid("alice"));
		assertTrue(IrcNicks.isValid("bob|LXR1"));
		assertTrue(IrcNicks.isValid("[x]\\`_^{|}-9"));
		assertTrue(IrcNicks.isValid("_9"));
		assertFalse(IrcNicks.isValid(null));
		assertFalse(IrcNicks.isValid(""));
		assertFalse(IrcNicks.isValid("9lives"));
		assertFalse(IrcNicks.isValid("-x"));
		assertFalse(IrcNicks.isValid("a b"));
		assertFalse(IrcNicks.isValid("a!b"));
		assertFalse(IrcNicks.isValid("a@b"));
		assertFalse(IrcNicks.isValid("#chan"));
		assertFalse(IrcNicks.isValid(":x"));
		assertFalse(IrcNicks.isValid("café"));
		assertFalse(IrcNicks.isValid("a~b"));
		assertTrue(IrcNicks.isValid(repeat('a', IrcNicks.MAX_LENGTH)));
		assertFalse(IrcNicks.isValid(repeat('a', IrcNicks.MAX_LENGTH + 1)));
	}

	@Test public void foldsOnlyAsciiLetters() {
		assertEquals("bob|lxr1[]\\~", IrcNicks.fold("BoB|LXR1[]\\~"));
		assertEquals("É", IrcNicks.fold("É"));
	}

	@Test public void keepsAValidDisplayName() {
		assertEquals("bob|LXR1", nick("bob"));
		assertEquals("Bob_the-2nd|LXR1", nick("Bob_the-2nd"));
	}

	@Test public void showsAnUnknownNicknameAsUnderscore() {
		assertEquals("_|LXR1", nick(null));
		assertEquals("_|LXR1", nick(""));
	}

	@Test public void replacesInvalidCharacters() {
		assertEquals("a_b_c_|LXR1", nick("a b!c@"));
		assertEquals("x_y|LXR1", nick("x|y"));
		assertEquals("_____|LXR1", nick("\r\n\0\u0001:"));
		assertEquals("___|LXR1", nick("ЖЖЖ")); // Cyrillic
		assertEquals("_|LXR1", nick("😀")); // One code point, one replacement
	}

	@Test public void removesAccents() {
		assertEquals("Zoe|LXR1", nick("Zoë"));
		assertEquals("cafe|LXR1", nick("café")); // Already decomposed
		assertEquals("_|LXR1", nick("́")); // A lone accent
	}

	@Test public void fixesALeadingDigitOrHyphen() {
		assertEquals("_42|LXR1", nick("42"));
		assertEquals("_-x|LXR1", nick("-x"));
	}

	@Test public void cutsALongNickname() {
		String result = nick(repeat('n', 100));
		assertEquals(repeat('n', IrcNicks.MAX_NICKNAME_PART) + "|LXR1", result);
		assertTrue(IrcNicks.isValid(result));
	}

	@Test public void makesTheSuffixValid() {
		assertEquals("bob|^bc-", IrcNicks.nickname(
			new ChatMember("~bc-bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA", "bob")));
		assertEquals("^bc-", IrcNicks.suffixPart("~bc-"));
		assertEquals("a_b", IrcNicks.suffixPart("a b"));
		assertEquals("a_", IrcNicks.suffixPart("a|"));
		assertEquals("_", IrcNicks.suffixPart(""));
		assertEquals(repeat('x', IrcNicks.MAX_SUFFIX_PART),
			IrcNicks.suffixPart(repeat('x', 40)));
	}

	@Test public void usesTheLastSeparatorOfTheDisplayName() {
		assertEquals("a_b|LXR1", nick("a|b"));
		assertEquals("_", IrcNicks.nicknamePart("?"));
	}

	@Test public void alwaysGivesAValidNickname() {
		String[] hostile = {null, "", " ", "|", "||", "9", "-", "\u0000", "\ud800", "á",
			repeat('é', 200), "x\r\nQUIT", "#lobby", ":x", "@op", "+v", "~", "&"};
		for(String nickname : hostile) {
			String result = nick(nickname);
			assertTrue(nickname + " -> " + result, IrcNicks.isValid(result));
			assertTrue(result.endsWith("|LXR1"));
		}
	}

	static String repeat(char c, int count) {
		StringBuilder result = new StringBuilder(count);
		for(int i = 0; i < count; i++)
			result.append(c);
		return result.toString();
	}
}
