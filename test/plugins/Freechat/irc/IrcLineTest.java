/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import plugins.Freechat.protocol.TextRules;

public final class IrcLineTest {

	@Test public void parsesCommandAndParameters() {
		IrcLine line = IrcLine.parse("privmsg #lobby :hello world");
		assertEquals("PRIVMSG", line.getCommand());
		assertEquals(Arrays.asList("#lobby", "hello world"), line.getParams());
		assertNull(line.getPrefix());
		assertEquals(2, line.size());
		assertEquals("#lobby", line.get(0));
		assertNull(line.get(2));
	}

	@Test public void parsesWithoutTrailingParameter() {
		IrcLine line = IrcLine.parse("USER guest 0 * :Real Name");
		assertEquals(Arrays.asList("guest", "0", "*", "Real Name"), line.getParams());
		assertEquals(Arrays.asList("#a,#b"), IrcLine.parse("JOIN #a,#b").getParams());
		assertEquals(0, IrcLine.parse("QUIT").size());
	}

	@Test public void keepsAnEmptyOrColonTrailingParameter() {
		assertEquals(Arrays.asList("#lobby", ""), IrcLine.parse("TOPIC #lobby :").getParams());
		assertEquals(Arrays.asList("#lobby", ":)"),
			IrcLine.parse("PRIVMSG #lobby ::)").getParams());
		assertEquals(Arrays.asList("#lobby", " two  spaces "),
			IrcLine.parse("PRIVMSG #lobby : two  spaces ").getParams());
	}

	@Test public void skipsRepeatedSpaces() {
		IrcLine line = IrcLine.parse("  NICK   alice   ");
		assertEquals("NICK", line.getCommand());
		assertEquals(Arrays.asList("alice"), line.getParams());
	}

	@Test public void skipsTagsAndKeepsPrefix() {
		IrcLine line = IrcLine.parse("@time=2026-01-01T00:00:00Z :me!u@h PING :token");
		assertEquals("me!u@h", line.getPrefix());
		assertEquals("PING", line.getCommand());
		assertEquals(Arrays.asList("token"), line.getParams());
	}

	@Test public void returnsNullWithoutCommand() {
		assertNull(IrcLine.parse(""));
		assertNull(IrcLine.parse("   "));
		assertNull(IrcLine.parse(":prefix"));
		assertNull(IrcLine.parse("@tags"));
		assertNull(IrcLine.parse("@tags :prefix "));
	}

	@Test public void upperCasesOnlyAscii() {
		// The Turkish dotless i must not become an I: the locale does not matter.
		assertEquals("PR\u0131VMSG", IrcLine.parse("pr\u0131vmsg").getCommand());
		assertEquals("PRIVMSG", IrcLine.toUpperCase("PrivMsg"));
	}

	@Test public void formatsWithTrailingParameterOnlyWhenNeeded() {
		assertEquals(":server 001 alice :Welcome to Freechat",
			IrcLine.format("server", "001", "alice", "Welcome to Freechat"));
		assertEquals("PING token", IrcLine.format(null, "PING", "token"));
		assertEquals(":a!u@h TOPIC #lobby :", IrcLine.format("a!u@h", "TOPIC", "#lobby", ""));
		assertEquals(":a PRIVMSG #lobby ::-)", IrcLine.format("a", "PRIVMSG", "#lobby", ":-)"));
		assertEquals("QUIT", IrcLine.format(null, "QUIT"));
	}

	@Test public void neverLetsALineBreakOrNulThrough() {
		String hostile = "a\r\nQUIT :x\0y\rz\n";
		String line = IrcLine.format("p\r\n", "PRIVMSG", "#lo\nbby", hostile);
		assertEquals(":p PRIVMSG #lobby :aQUIT :xyz", line);
		for(String formatted : IrcLine.formatText("p\n", "PRIVMSG", "#a\r", hostile, true))
			assertNoBreak(formatted);
	}

	@Test public void removesEveryControlCharacter() {
		// A CTCP inside a text, a colour, bold and DEL: none of them may reach a client.
		String hostile = "\u0001DCC SEND x\u0001 \u000304red\u0002 \u007f\t!";
		assertEquals(":p NOTICE #a :DCC SEND x 04red !",
			IrcLine.format("p", "NOTICE", "#a", hostile));
		assertEquals("CMD a_b c", IrcLine.format(null, "CMD", "a\u0001_b", "c\u0007"));
		assertEquals(Arrays.asList(":p PRIVMSG #a :DCC SEND x 04red !"),
			IrcLine.formatText("p", "PRIVMSG", "#a", hostile, false));
		// An action keeps its own delimiters, and only them.
		assertEquals(Arrays.asList(":p PRIVMSG #a :\u0001ACTION DCC SEND x 04red !\u0001"),
			IrcLine.formatText("p", "PRIVMSG", "#a", hostile, true));
	}

	@Test public void boundsThePrefix() {
		String prefix = repeat('p', 1000);
		String line = IrcLine.format(prefix, "PRIVMSG", "#lobby", "text");
		assertEquals(":" + repeat('p', IrcLine.MAX_PREFIX_BYTES) + " PRIVMSG #lobby text", line);
		List<String> lines = IrcLine.formatText(prefix, "PRIVMSG", "#lobby", repeat('t', 400),
			true);
		for(String l : lines) {
			assertTrue(l.contains(" PRIVMSG #lobby :\u0001ACTION "));
			assertTrue(l.endsWith("\u0001"));
			assertTrue(TextRules.utf8Length(l) <= IrcLine.MAX_BYTES);
		}
	}

	@Test public void escapesTagValues() {
		assertEquals("2026-01-01T00:00:00.000Z",
			IrcLine.escapeTagValue("2026-01-01T00:00:00.000Z"));
		assertEquals("a\\:b\\sc\\\\d\\re\\nf", IrcLine.escapeTagValue("a;b c\\d\re\nf\0"));
	}

	@Test public void makesMiddleParametersSafe() {
		assertEquals("CMD a_b * _x last", IrcLine.format(null, "CMD", "a b", "", ":x", "last"));
		assertEquals("CMD * :", IrcLine.format(null, "CMD", null, null));
	}

	@Test public void cutsALongLineBetweenCharacters() {
		StringBuilder text = new StringBuilder();
		for(int i = 0; i < 300; i++)
			text.append('\u00e9'); // 2 bytes each
		String line = IrcLine.format("server", "NOTICE", "alice", text.toString());
		assertTrue(TextRules.utf8Length(line) <= IrcLine.MAX_BYTES);
		assertTrue(TextRules.utf8Length(line) >= IrcLine.MAX_BYTES - 1);
		assertTrue(line.endsWith("\u00e9"));
	}

	@Test public void formatTextKeepsAShortTextOnOneLine() {
		assertEquals(Arrays.asList(":bob PRIVMSG #lobby :hello world"),
			IrcLine.formatText("bob", "PRIVMSG", "#lobby", "hello world", false));
		assertEquals(Arrays.asList(":bob PRIVMSG #lobby :\u0001ACTION waves\u0001"),
			IrcLine.formatText("bob", "PRIVMSG", "#lobby", "waves", true));
		assertEquals(Arrays.asList(":bob PRIVMSG #lobby :"),
			IrcLine.formatText("bob", "PRIVMSG", "#lobby", "", false));
		assertEquals(Arrays.asList(":bob PRIVMSG #lobby :\u0001ACTION \u0001"),
			IrcLine.formatText("bob", "PRIVMSG", "#lobby", "", true));
	}

	@Test public void formatTextSplitsALongTextWithoutLosingAnything() {
		String prefix = longPrefix();
		StringBuilder text = new StringBuilder();
		for(int i = 0; i < 133; i++)
			text.append("\u20ac"); // 3 bytes each: 399 bytes
		text.append("x"); // 400 bytes, the longest message
		for(boolean action : new boolean[] {false, true}) {
			List<String> lines = IrcLine.formatText(prefix, "PRIVMSG", "#" + repeat('r', 32),
				text.toString(), action);
			assertEquals(2, lines.size());
			StringBuilder joined = new StringBuilder();
			for(String line : lines) {
				assertTrue(line, TextRules.utf8Length(line) <= IrcLine.MAX_BYTES);
				IrcLine parsed = IrcLine.parse(line);
				String part = parsed.get(1);
				if(action) {
					assertTrue(part.startsWith("\u0001ACTION ") && part.endsWith("\u0001"));
					part = part.substring(8, part.length() - 1);
				}
				joined.append(part);
			}
			assertEquals(text.toString(), joined.toString());
		}
	}

	@Test public void formatTextUsesTheWholeLine() {
		String prefix = longPrefix();
		String text = repeat('a', 600);
		List<String> lines = IrcLine.formatText(prefix, "PRIVMSG", "#lobby", text, false);
		assertEquals(2, lines.size());
		assertEquals(IrcLine.MAX_BYTES, TextRules.utf8Length(lines.get(0)));
		lines = IrcLine.formatText(prefix, "PRIVMSG", "#lobby", text, true);
		assertEquals(IrcLine.MAX_BYTES, TextRules.utf8Length(lines.get(0)));
	}

	@Test public void parsesWhatItFormats() {
		String line = IrcLine.format("bob|LXR1!member@id", "PRIVMSG", "#lobby", "a :b c");
		IrcLine parsed = IrcLine.parse(line);
		assertEquals("bob|LXR1!member@id", parsed.getPrefix());
		assertEquals(Arrays.asList("#lobby", "a :b c"), parsed.getParams());
		assertFalse(parsed.toString().isEmpty());
	}

	private static String longPrefix() {
		return repeat('n', IrcNicks.MAX_LENGTH) + "!member@" + repeat('I', 43);
	}

	private static String repeat(char c, int count) {
		StringBuilder result = new StringBuilder(count);
		for(int i = 0; i < count; i++)
			result.append(c);
		return result.toString();
	}

	private static void assertNoBreak(String line) {
		assertFalse(line, line.contains("\r") || line.contains("\n") || line.contains("\0"));
	}
}
