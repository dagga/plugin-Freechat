/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.ui.CommandLine.Error;
import plugins.Freechat.ui.CommandLine.Kind;

public final class CommandLineTest {

	@Test
	public void testEmptyLinesDoNothing() {
		assertEquals(Kind.NONE, CommandLine.parse(null).getKind());
		assertEquals(Kind.NONE, CommandLine.parse("").getKind());
		assertEquals(Kind.NONE, CommandLine.parse("   \t").getKind());
	}

	@Test
	public void testLinesWithoutSlashAreMessagesAsTyped() {
		assertMessage("hello", CommandLine.parse("hello"));
		assertMessage("  indented ", CommandLine.parse("  indented "));
		assertMessage(" /join #notacommand", CommandLine.parse(" /join #notacommand"));
		assertMessage("a/b", CommandLine.parse("a/b"));
		assertNull(CommandLine.parse("hello").getCommand());
	}

	@Test
	public void testDoubleSlashEscapesTheSlash() {
		assertMessage("/etc/fstab", CommandLine.parse("//etc/fstab"));
		assertMessage("/", CommandLine.parse("//"));
		assertMessage("//", CommandLine.parse("///"));
		assertMessage("/join #x", CommandLine.parse("//join #x"));
	}

	@Test
	public void testMe() {
		CommandLine line = CommandLine.parse("/me waves at  everyone ");
		assertEquals(Kind.ACTION, line.getKind());
		assertEquals("waves at  everyone ", line.getText());
		assertEquals("me", line.getCommand());
		assertEquals(Kind.ACTION, CommandLine.parse("/ME   waves").getKind());
		assertEquals("waves", CommandLine.parse("/ME   waves").getText());
		// An empty action is sent, as the service and IRC allow.
		assertEquals(Kind.ACTION, CommandLine.parse("/me").getKind());
		assertEquals("", CommandLine.parse("/me").getText());
		assertEquals("", CommandLine.parse("/me   ").getText());
	}

	@Test
	public void testJoinAcceptsRoomWithOrWithoutHash() {
		CommandLine line = CommandLine.parse("/join #Hyphanet");
		assertEquals(Kind.JOIN, line.getKind());
		assertEquals(RoomName.parse("hyphanet"), line.getRoom());
		assertEquals(RoomName.parse("hyphanet"), CommandLine.parse("/join hyphanet").getRoom());
		assertEquals(RoomName.parse("a-b_c"), CommandLine.parse("/JOIN   a-b_c  ").getRoom());
	}

	@Test
	public void testJoinRefusesInvalidRooms() {
		assertError(Error.MISSING_ARGUMENT, CommandLine.parse("/join"));
		assertError(Error.MISSING_ARGUMENT, CommandLine.parse("/join  "));
		assertError(Error.TOO_MANY_ARGUMENTS, CommandLine.parse("/join #a #b"));
		CommandLine invalid = CommandLine.parse("/join #café");
		assertError(Error.INVALID_ROOM, invalid);
		assertTrue(invalid.getText(), invalid.getText().contains("a-z"));
		assertError(Error.INVALID_ROOM, CommandLine.parse("/join ##a"));
		assertError(Error.INVALID_ROOM, CommandLine.parse("/join #a,#b"));
		assertError(Error.INVALID_ROOM,
			CommandLine.parse("/join abcdefghijklmnopqrstuvwxyz0123456"));
	}

	@Test
	public void testPart() {
		CommandLine current = CommandLine.parse("/part");
		assertEquals(Kind.PART, current.getKind());
		assertNull(current.getRoom());
		assertEquals(RoomName.parse("lobby"), CommandLine.parse("/part #lobby").getRoom());
		assertEquals(RoomName.parse("lobby"), CommandLine.parse("/part lobby").getRoom());
		// Freechat publishes no leaving message.
		assertError(Error.TOO_MANY_ARGUMENTS, CommandLine.parse("/part #lobby bye all"));
		assertError(Error.INVALID_ROOM, CommandLine.parse("/part #l.o"));
	}

	@Test
	public void testTopicEmptyClears() {
		CommandLine line = CommandLine.parse("/topic Release  0.2 is out");
		assertEquals(Kind.TOPIC, line.getKind());
		assertEquals("Release  0.2 is out", line.getText());
		assertEquals(Kind.TOPIC, CommandLine.parse("/topic").getKind());
		assertEquals("", CommandLine.parse("/topic").getText());
		assertEquals("", CommandLine.parse("/topic   ").getText());
	}

	@Test
	public void testIgnoreTakesTheRestOfTheLine() {
		CommandLine line = CommandLine.parse("/ignore bob|LXR1");
		assertEquals(Kind.IGNORE, line.getKind());
		assertEquals("bob|LXR1", line.getText());
		assertEquals("John Doe|AbCd", CommandLine.parse("/ignore  John Doe|AbCd ").getText());
		assertEquals("LXR1", CommandLine.parse("/ignore LXR1").getText());
		assertError(Error.MISSING_ARGUMENT, CommandLine.parse("/ignore"));

		CommandLine unignore = CommandLine.parse("/unignore bob|LXR1");
		assertEquals(Kind.UNIGNORE, unignore.getKind());
		assertEquals("bob|LXR1", unignore.getText());
		assertError(Error.MISSING_ARGUMENT, CommandLine.parse("/unignore "));
	}

	@Test
	public void testHelp() {
		assertEquals(Kind.HELP, CommandLine.parse("/help").getKind());
		assertEquals(Kind.HELP, CommandLine.parse("/HELP join").getKind());
	}

	@Test
	public void testOtherCommandsAreErrors() {
		CommandLine unknown = CommandLine.parse("/quit now");
		assertError(Error.UNKNOWN_COMMAND, unknown);
		assertEquals("/quit", unknown.getText());
		assertEquals("quit", unknown.getCommand());
		assertError(Error.UNKNOWN_COMMAND, CommandLine.parse("/"));
		assertError(Error.UNKNOWN_COMMAND, CommandLine.parse("/ hello"));
		assertError(Error.UNKNOWN_COMMAND, CommandLine.parse("/joinroom"));
		assertEquals("/<b>", CommandLine.parse("/<b> x").getText());
		CommandLine msg = CommandLine.parse("/msg bob hi");
		assertError(Error.NOT_SUPPORTED, msg);
		assertEquals("/msg", msg.getText());
		assertError(Error.NOT_SUPPORTED, CommandLine.parse("/nick alice"));
	}

	@Test
	public void testTabSeparatesTheCommand() {
		assertEquals(Kind.ACTION, CommandLine.parse("/me\twaves").getKind());
		assertEquals("waves", CommandLine.parse("/me\twaves").getText());
	}

	private static void assertMessage(String text, CommandLine line) {
		assertEquals(Kind.MESSAGE, line.getKind());
		assertEquals(text, line.getText());
		assertNull(line.getRoom());
		assertNull(line.getError());
	}

	private static void assertError(Error error, CommandLine line) {
		assertEquals(line.toString(), Kind.ERROR, line.getKind());
		assertEquals(error, line.getError());
		assertNull(line.getRoom());
	}
}
