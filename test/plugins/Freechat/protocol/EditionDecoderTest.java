/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static plugins.Freechat.protocol.ProtocolTestData.EXAMPLE;
import static plugins.Freechat.protocol.ProtocolTestData.EXAMPLE_TIME;
import static plugins.Freechat.protocol.ProtocolTestData.ROOM;
import static plugins.Freechat.protocol.ProtocolTestData.utf8;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.Test;

import freenet.support.Logger;
import freenet.support.Logger.LogLevel;
import freenet.support.LoggerHook;
import freenet.support.SimpleFieldSet;
import plugins.Freechat.protocol.InvalidEditionException.Reason;

/** The decoding and the validation of section 6 of doc/protocol.md. */
public final class EditionDecoderTest {

	private static final long TIME = EXAMPLE_TIME;

	/** Received 10 s after its time. */
	private static final long RECEPTION = TIME + 10;

	/** The fields which are always there, before the messages. */
	private static final String HEADER =
		"Version=1\nRoom=hyphanet\nTime=" + TIME + "\nPresence=here\n";

	@Test
	public void testExampleOfTheSpecification() throws Exception {
		Edition edition = decode(EXAMPLE);
		assertEquals(1, edition.getVersion());
		assertEquals(ROOM, edition.getRoom());
		assertEquals(1797199200L, edition.getTime());
		assertEquals(Presence.HERE, edition.getPresence());
		assertNull(edition.getTopic());
		assertEquals(Collections.emptyList(), edition.getSeen());
		assertEquals(Arrays.asList(
			new Message(41, 1797199080L, "hello", false),
			new Message(42, 1797199140L, "anyone running build 1507?", false)),
			edition.getMessages());
	}

	@Test
	public void testLastLineFeedIsOptional() throws Exception {
		assertEquals(decode(EXAMPLE), decode(EXAMPLE.substring(0, EXAMPLE.length() - 1)));
	}

	/** The lines may come in any order, for example as SimpleFieldSet writes them. */
	@Test
	public void testEditionWrittenBySimpleFieldSet() throws Exception {
		SimpleFieldSet fields = new SimpleFieldSet(true);
		fields.putSingle("Version", "1");
		fields.putSingle("Room", "hyphanet");
		fields.put("Time", TIME);
		fields.putSingle("Presence", "leaving");
		fields.putSingle("Topic", "a topic");
		fields.put("TopicTime", TIME - 120);
		for(int i = 0; i < 12; i++) {
			fields.put("Message." + i + ".Number", 100 + i);
			fields.put("Message." + i + ".Time", TIME - 60);
			fields.putSingle("Message." + i + ".Text", "text " + i);
		}
		fields.putSingle("Message.3.Action", "true");
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		fields.writeTo(out);
		Edition edition = decode(out.toByteArray());
		assertEquals(Presence.LEAVING, edition.getPresence());
		assertEquals(new Topic("a topic", TIME - 120), edition.getTopic());
		assertEquals(12, edition.getMessages().size());
		assertEquals(new Message(103, TIME - 60, "text 3", true), edition.getMessages().get(3));
		assertEquals(new Message(111, TIME - 60, "text 11", false),
			edition.getMessages().get(11));
	}

	@Test
	public void testSize() throws Exception {
		String start = HEADER + "Padding=";
		String end = "\nEnd\n";
		String exact = start + TextRulesTest.repeat('p', Edition.MAX_BYTES - start.length()
			- end.length()) + end;
		assertEquals(Edition.MAX_BYTES, utf8(exact).length);
		decode(exact);
		String larger = start + TextRulesTest.repeat('p', Edition.MAX_BYTES - start.length()
			- end.length() + 1) + end;
		assertInvalid(Reason.TOO_LARGE, larger);
		assertInvalid(Reason.TOO_LARGE, new byte[100000]);
	}

	@Test
	public void testInvalidUtf8() {
		byte[][] sequences = {
			{ (byte)0xc3, (byte)0x28 }, // Second byte not a continuation.
			{ (byte)0xc0, (byte)0xaf }, // Overlong "/".
			{ (byte)0xe0, (byte)0x80, (byte)0xaf }, // Overlong "/" on 3 bytes.
			{ (byte)0xed, (byte)0xa0, (byte)0x80 }, // A surrogate.
			{ (byte)0xf4, (byte)0x90, (byte)0x80, (byte)0x80 }, // Above U+10FFFF.
			{ (byte)0xff },
			{ (byte)0x80 },
			{ (byte)0xe2, (byte)0x82 }, // Truncated.
		};
		for(byte[] sequence : sequences) {
			byte[] start = utf8(HEADER + "Message.0.Number=0\nMessage.0.Time=0\nMessage.0.Text=a");
			byte[] end = utf8("\nEnd\n");
			byte[] data = new byte[start.length + sequence.length + end.length];
			System.arraycopy(start, 0, data, 0, start.length);
			System.arraycopy(sequence, 0, data, start.length, sequence.length);
			System.arraycopy(end, 0, data, start.length + sequence.length, end.length);
			assertInvalid(Reason.INVALID_ENCODING, data);
		}
	}

	@Test
	public void testLineStructure() {
		assertInvalid(Reason.INVALID_ENCODING, "");
		assertInvalid(Reason.INVALID_ENCODING, "\n");
		assertInvalid(Reason.INVALID_ENCODING, "End\n");
		// No End, End not last, empty lines.
		assertInvalid(Reason.INVALID_ENCODING, HEADER);
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "End\nFoo=bar\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "End\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "End\n\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Finish\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "end\n");
		// Carriage returns.
		assertInvalid(Reason.INVALID_ENCODING, HEADER.replace("\n", "\r\n") + "End\r\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "End\r\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Foo=a\rb\nEnd\n");
		// A line which is not key=value, or a comment.
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Foo\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "# comment\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "#Foo=bar\nEnd\n");
		// A byte order mark.
		assertInvalid(Reason.INVALID_ENCODING, "\ufeff" + HEADER + "End\n");
	}

	@Test
	public void testKeys() throws Exception {
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "=value\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + " Foo=value\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Foo =value\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "F\u00f6o=value\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Foo\u0001=value\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + ".Foo=value\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Foo.=value\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Foo..Bar=value\nEnd\n");
		// No key twice, not even with the same value.
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Foo=a\nFoo=b\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Time=" + TIME + "\nEnd\n");
		// Allowed, and unknown.
		decode(HEADER + "Foo.Bar_2-x~=value\nEnd\n");
	}

	@Test
	public void testUnknownKeysAreIgnored() throws Exception {
		Edition edition = decode(HEADER
			+ "Future=1\n"
			+ "Future.Field=x=y\n"
			+ "Time.Zone=UTC\n"
			+ "Message.Count=1\n"
			+ "Message.0.Number=5\n"
			+ "Message.0.Time=" + TIME + "\n"
			+ "Message.0.Text=hi\n"
			+ "Message.0.Reply=4\n"
			+ "Message.0.Text.Language=en\n"
			+ "Seen.0.Extra=1\n"
			+ "End\n");
		assertEquals(Arrays.asList(new Message(5, TIME, "hi", false)), edition.getMessages());
		assertEquals(Collections.emptyList(), edition.getSeen());
	}

	@Test
	public void testRequiredFields() {
		String[] lines = { "Version=1\n", "Room=hyphanet\n", "Time=" + TIME + "\n",
			"Presence=here\n" };
		for(int missing = 0; missing < lines.length; missing++) {
			StringBuilder text = new StringBuilder();
			for(int i = 0; i < lines.length; i++) {
				if(i != missing)
					text.append(lines[i]);
			}
			assertInvalid(Reason.INVALID_ENCODING, text + "End\n");
		}
	}

	@Test
	public void testVersion() throws Exception {
		assertInvalid(Reason.UNSUPPORTED_VERSION, HEADER.replace("Version=1", "Version=2")
			+ "End\n");
		assertInvalid(Reason.UNSUPPORTED_VERSION, HEADER.replace("Version=1", "Version=0")
			+ "End\n");
		assertInvalid(Reason.UNSUPPORTED_VERSION, HEADER.replace("Version=1", "Version=10")
			+ "End\n");
		assertInvalid(Reason.UNSUPPORTED_VERSION, HEADER.replace("Version=1", "Version=1.0")
			+ "End\n");
		assertInvalid(Reason.UNSUPPORTED_VERSION, HEADER.replace("Version=1", "Version=+1")
			+ "End\n");
		assertInvalid(Reason.UNSUPPORTED_VERSION, HEADER.replace("Version=1", "Version=1 ")
			+ "End\n");
		assertInvalid(Reason.UNSUPPORTED_VERSION, HEADER.replace("Version=1", "Version=")
			+ "End\n");
		// The version is checked first: another version may have other fields.
		assertInvalid(Reason.UNSUPPORTED_VERSION, "Version=2\nEnd\n");
		// A number may have leading zeros (section 4.1).
		assertEquals(1, decode(HEADER.replace("Version=1", "Version=01") + "End\n")
			.getVersion());
		decode(HEADER.replace("Version=1", "Version=0001") + "End\n");
	}

	@Test
	public void testRoom() throws Exception {
		assertInvalid(Reason.WRONG_ROOM, HEADER.replace("hyphanet", "freenet") + "End\n");
		assertInvalid(Reason.WRONG_ROOM, HEADER.replace("hyphanet", "Hyphanet") + "End\n");
		assertInvalid(Reason.WRONG_ROOM, HEADER.replace("hyphanet", "#hyphanet") + "End\n");
		assertInvalid(Reason.WRONG_ROOM, HEADER.replace("hyphanet", "hyphanet ") + "End\n");
		assertInvalid(Reason.WRONG_ROOM, HEADER.replace("hyphanet", "") + "End\n");
		Edition edition = EditionDecoder.decode(utf8(HEADER.replace("hyphanet", "freenet")
			+ "End\n"), RoomName.parse("freenet"), RECEPTION);
		assertEquals(RoomName.parse("freenet"), edition.getRoom());
	}

	@Test
	public void testPresence() throws Exception {
		assertEquals(Presence.LEAVING,
			decode(HEADER.replace("here", "leaving") + "End\n").getPresence());
		assertInvalid(Reason.INVALID_ENCODING, HEADER.replace("here", "Here") + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER.replace("here", "away") + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER.replace("here", "") + "End\n");
	}

	@Test
	public void testMalformedNumbers() {
		String[] values = { "", "-60", "+60", " 60", "60 ", "6e1", "0x3c", "1.5", "\u0660",
			"99999999999999999999" };
		for(String value : values) {
			assertInvalid(Reason.INVALID_ENCODING,
				HEADER.replace("Time=" + TIME, "Time=" + value) + "End\n");
			assertInvalid(Reason.INVALID_ENCODING, HEADER + message(0, value, "5", "a")
				+ "End\n");
			assertInvalid(Reason.INVALID_ENCODING, HEADER + message(0, "5", value, "a")
				+ "End\n");
			assertInvalid(Reason.INVALID_ENCODING, HEADER + "Topic=t\nTopicTime=" + value
				+ "\nEnd\n");
		}
	}

	@Test
	public void testLargestNumbers() throws Exception {
		Edition edition = decode(HEADER + message(0, "9223372036854775807", "0", "a")
			+ "End\n");
		assertEquals(Long.MAX_VALUE, edition.getMessages().get(0).getNumber());
		assertEquals(0, edition.getMessages().get(0).getTime());
		assertInvalid(Reason.INVALID_ENCODING, HEADER + message(0, "9223372036854775808", "0",
			"a") + "End\n");
		// Leading zeros are only a longer way to write a number.
		assertEquals(7, decode(HEADER + message(0, "007", "0", "a") + "End\n").getMessages()
			.get(0).getNumber());
	}

	@Test
	public void testMessageTexts() throws Exception {
		String maximal = ProtocolTestData.maximalText('x');
		assertEquals(maximal, decodeText(maximal));
		assertEquals("", decodeText(""));
		assertEquals("=a=b", decodeText("=a=b"));
		assertEquals("==", decodeText("=="));
		assertEquals(" spaces ", decodeText(" spaces "));
		assertEquals("\u0080\u00a0", decodeText("\u0080\u00a0"));
		assertInvalidText(maximal + "x");
		assertInvalidText(TextRulesTest.repeat('\u00e9', 201));
		assertInvalidText("a\tb");
		assertInvalidText("\u000304red");
		assertInvalidText("\u0001ACTION waves\u0001");
		assertInvalidText("a\u0000");
		assertInvalidText("a\u007f");
		assertInvalidText("\u001f");
		// Characters of 4 bytes whose low 16 bits look like a surrogate.
		String astral = ProtocolTestData.repeat(ProtocolTestData.U_2D800, 100);
		assertEquals(astral, decodeText(astral));
		assertInvalidText(astral + ProtocolTestData.U_2D800);
		assertInvalidText(ProtocolTestData.repeat(ProtocolTestData.U_10D800, 101));
	}

	@Test
	public void testAction() throws Exception {
		assertTrue(decode(HEADER + message(0, "1", "0", "a") + "Message.0.Action=true\nEnd\n")
			.getMessages().get(0).isAction());
		assertFalse(decode(HEADER + message(0, "1", "0", "a") + "Message.0.Action=false\nEnd\n")
			.getMessages().get(0).isAction());
		assertFalse(decode(HEADER + message(0, "1", "0", "a") + "End\n").getMessages().get(0)
			.isAction());
		for(String value : new String[] { "", "True", "yes", "1", "true " }) {
			assertInvalid(Reason.INVALID_ENCODING, HEADER + message(0, "1", "0", "a")
				+ "Message.0.Action=" + value + "\nEnd\n");
		}
	}

	@Test
	public void testMessageFields() {
		String number = "Message.0.Number=1\n";
		String time = "Message.0.Time=" + TIME + "\n";
		String text = "Message.0.Text=a\n";
		assertInvalid(Reason.INVALID_ENCODING, HEADER + time + text + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + number + text + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + number + time + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Message.0.Action=true\nEnd\n");
	}

	/** {@code <i>} counts the messages from 0, section 4.2. */
	@Test
	public void testMessageIndices() throws Exception {
		assertInvalid(Reason.INVALID_ENCODING, HEADER + message(1, "1", "0", "a") + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + message(0, "1", "0", "a")
			+ message(2, "2", "0", "b") + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + message(0, "1", "0", "a")
			+ message(0, "2", "0", "b").replace("Message.0.", "Message.00.") + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER
			+ message(0, "1", "0", "a").replace("Message.0.", "Message.01.") + "End\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER
			+ message(0, "1", "0", "a").replace("Message.0.", "Message.9999999999.") + "End\n");
		// In any order in the text.
		Edition edition = decode(HEADER + message(1, "2", "0", "b") + message(0, "1", "0", "a")
			+ "End\n");
		assertEquals(1, edition.getMessages().get(0).getNumber());
		assertEquals(2, edition.getMessages().get(1).getNumber());
	}

	/** A name under Message which is not made of digits is an unknown key (section 4.1): a
	 *  later minor change may add one. It neither counts as a message nor breaks the
	 *  indices. */
	@Test
	public void testNonNumericNamesUnderMessageAreIgnored() throws Exception {
		Edition edition = decode(HEADER
			+ "Message.Foo.Bar=1\n"
			+ message(0, "1", "0", "a").replace("Message.0.", "Message.x.")
			+ message(0, "1", "0", "a").replace("Message.0.", "Message.-0.")
			+ message(0, "1", "0", "a").replace("Message.0.", "Message.1e1.")
			+ message(0, "5", "0", "kept")
			+ "End\n");
		assertEquals(Arrays.asList(new Message(5, 0, "kept", false)), edition.getMessages());
		assertEquals(Collections.emptyList(),
			decode(HEADER + "Message.Foo.Bar=1\nEnd\n").getMessages());
	}

	@Test
	public void testMessageNumbersIncrease() throws Exception {
		assertInvalid(Reason.NUMBERS_NOT_INCREASING, HEADER + message(0, "5", "0", "a")
			+ message(1, "5", "0", "b") + "End\n");
		assertInvalid(Reason.NUMBERS_NOT_INCREASING, HEADER + message(0, "5", "0", "a")
			+ message(1, "4", "0", "b") + "End\n");
		assertInvalid(Reason.NUMBERS_NOT_INCREASING, HEADER + message(0, "1", "0", "a")
			+ message(1, "3", "0", "b") + message(2, "2", "0", "c") + "End\n");
		// A gap is allowed: the repeated messages are older than the new ones.
		Edition edition = decode(HEADER + message(0, "5", "0", "a") + message(1, "9", "0", "b")
			+ "End\n");
		assertEquals(2, edition.getMessages().size());
	}

	@Test
	public void testTopic() throws Exception {
		Edition edition = decode(HEADER + "Topic=Welcome = hi\nTopicTime=" + (TIME - 60)
			+ "\nEnd\n");
		assertEquals(new Topic("Welcome = hi", TIME - 60), edition.getTopic());
		assertEquals("", decode(HEADER + "Topic=\nTopicTime=0\nEnd\n").getTopic().getText());
		String maximal = TextRulesTest.repeat('\u00e9', 100);
		assertEquals(maximal, decode(HEADER + "Topic=" + maximal + "\nTopicTime=0\nEnd\n")
			.getTopic().getText());
		assertInvalid(Reason.INVALID_TEXT, HEADER + "Topic=" + maximal + "x\nTopicTime=0\nEnd\n");
		assertInvalid(Reason.INVALID_TEXT, HEADER + "Topic=a\u0002b\nTopicTime=0\nEnd\n");
		assertInvalid(Reason.INVALID_TEXT, HEADER + "Topic="
			+ ProtocolTestData.repeat(ProtocolTestData.U_10D800, 51) + "\nTopicTime=0\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "Topic=a\nEnd\n");
		assertInvalid(Reason.INVALID_ENCODING, HEADER + "TopicTime=0\nEnd\n");
	}

	@Test
	public void testTimesAreRoundedDown() throws Exception {
		Edition edition = decode(HEADER.replace("Time=" + TIME, "Time=" + (TIME + 9))
			+ "Topic=t\nTopicTime=" + (TIME - 1) + "\n" + message(0, "1", "" + (TIME - 61), "a")
			+ "End\n");
		assertEquals(TIME, edition.getTime());
		assertEquals(TIME - 60, edition.getTopic().getTime());
		assertEquals(TIME - 120, edition.getMessages().get(0).getTime());
	}

	/** A time more than 10 min in the future is the time of reception, then rounded down. */
	@Test
	public void testTimesInTheFuture() throws Exception {
		long reception = TIME + 30;
		long limit = reception + EditionDecoder.MAX_FUTURE_SECONDS;
		Edition edition = decode(timesEdition(limit), reception);
		assertEquals(Edition.roundDownToMinute(limit), edition.getTime());
		assertEquals(Edition.roundDownToMinute(limit), edition.getTopic().getTime());
		assertEquals(Edition.roundDownToMinute(limit), edition.getMessages().get(0).getTime());

		for(long future : new long[] { limit + 1, limit + 3600, Long.MAX_VALUE }) {
			edition = decode(timesEdition(future), reception);
			assertEquals(TIME, edition.getTime());
			assertEquals(TIME, edition.getTopic().getTime());
			assertEquals(TIME, edition.getMessages().get(0).getTime());
		}
	}

	@Test
	public void testSeen() throws Exception {
		Random random = new Random(12);
		List<String> ids = ProtocolTestData.randomIds(random, 3);
		// In the order of <j>, not of the lines; gaps in <j> are allowed.
		Edition edition = decode(HEADER + "Seen.10=" + ids.get(2) + "\nSeen.0=" + ids.get(0)
			+ "\nSeen.2=" + ids.get(1) + "\nEnd\n");
		assertEquals(ids, edition.getSeen());
	}

	/** Only the invalid entries are ignored, not the edition. */
	@Test
	public void testInvalidSeenEntriesAreIgnored() throws Exception {
		Random random = new Random(13);
		List<String> ids = ProtocolTestData.randomIds(random, 3);
		String valid = ids.get(0);
		// The last character of a valid ID has its 2 low bits at zero: the next one has not.
		String nonCanonical = valid.substring(0, 42) + (char)(valid.charAt(42) + 1);
		Edition edition = decode(HEADER
			+ "Seen.0=" + valid + "\n"
			+ "Seen.1=" + valid.substring(1) + "\n"
			+ "Seen.2=" + valid + "A\n"
			+ "Seen.3=" + valid.replace(valid.charAt(5), '+') + "\n"
			+ "Seen.4=" + nonCanonical + "\n"
			+ "Seen.5=\n"
			+ "Seen.6=" + valid + "\n" // Twice.
			+ "Seen.7= " + ids.get(1) + "\n"
			+ "Seen.x=" + ids.get(1) + "\n"
			+ "Seen.01=" + ids.get(1) + "\n"
			+ "Seen.-1=" + ids.get(1) + "\n"
			+ "Seen.99999999999=" + ids.get(1) + "\n"
			+ "Seen.8=" + ids.get(2) + "\n"
			+ message(0, "1", "0", "a")
			+ "End\n");
		assertEquals(Arrays.asList(valid, ids.get(2)), edition.getSeen());
		assertEquals(1, edition.getMessages().size());
	}

	/** One hostile edition must not flood the log: one line at level MINOR for all its
	 *  ignored Seen entries. */
	@Test
	public void testIgnoredSeenEntriesAreLoggedOnce() throws Exception {
		StringBuilder text = new StringBuilder(HEADER);
		for(int j = 0; j < 80; j++)
			text.append("Seen.").append(j).append("=x\n");
		final List<String> lines = new ArrayList<String>();
		final List<LogLevel> levels = new ArrayList<LogLevel>();
		LoggerHook hook = new LoggerHook(LogLevel.MINIMAL) {
			@Override
			public void log(Object o, Class<?> source, String message, Throwable e,
					LogLevel priority) {
				if(source == EditionDecoder.class) {
					lines.add(message);
					levels.add(priority);
				}
			}
		};
		LogLevel threshold = Logger.globalGetThresholdNew();
		Logger.globalAddHook(hook);
		Logger.globalSetThreshold(LogLevel.MINIMAL);
		try {
			assertEquals(Collections.emptyList(), decode(text + "End\n").getSeen());
			decode(EXAMPLE);
		} finally {
			Logger.globalSetThreshold(threshold);
			Logger.globalRemoveHook(hook);
			Logger.destroyChainIfEmpty();
		}
		assertEquals(1, lines.size());
		assertEquals(LogLevel.MINOR, levels.get(0));
		assertTrue(lines.get(0), lines.get(0).startsWith("Ignored 80 Seen entries"));
	}

	@Test
	public void testAtMostEightSeenAreKept() throws Exception {
		Random random = new Random(14);
		List<String> ids = ProtocolTestData.randomIds(random, 10);
		StringBuilder text = new StringBuilder(HEADER);
		text.append("Seen.0=invalid\n");
		for(int j = 0; j < ids.size(); j++)
			text.append("Seen.").append(j + 1).append('=').append(ids.get(j)).append('\n');
		Edition edition = decode(text + "End\n");
		assertEquals(ids.subList(0, Edition.MAX_SEEN), edition.getSeen());
	}

	@Test
	public void testExceptionMessageIsForTheLog() {
		try {
			decode(HEADER + message(0, "1", "0", "a\u0007" + TextRulesTest.repeat('b', 400))
				+ "End\n");
			fail();
		} catch(InvalidEditionException e) {
			assertEquals(Reason.INVALID_TEXT, e.getReason());
			assertTrue(e.getMessage(), e.getMessage().startsWith("INVALID_TEXT: Message.0.Text"));
			// One line, without the control character, shortened.
			assertFalse(e.getMessage().contains("\u0007"));
			assertTrue(e.getMessage().length() < 200);
		}
	}

	private static String timesEdition(long time) {
		return HEADER.replace("Time=" + TIME, "Time=" + time) + "Topic=t\nTopicTime=" + time
			+ "\n" + message(0, "1", Long.toString(time), "a") + "End\n";
	}

	private static String message(int index, String number, String time, String text) {
		String prefix = "Message." + index + ".";
		return prefix + "Number=" + number + "\n" + prefix + "Time=" + time + "\n" + prefix
			+ "Text=" + text + "\n";
	}

	private static String decodeText(String text) throws Exception {
		return decode(HEADER + message(0, "1", "0", text) + "End\n").getMessages().get(0)
			.getText();
	}

	private static void assertInvalidText(String text) {
		assertInvalid(Reason.INVALID_TEXT, HEADER + message(0, "1", "0", text) + "End\n");
	}

	private static Edition decode(String text) throws InvalidEditionException {
		return decode(text, RECEPTION);
	}

	private static Edition decode(String text, long reception) throws InvalidEditionException {
		return EditionDecoder.decode(utf8(text), ROOM, reception);
	}

	private static Edition decode(byte[] data) throws InvalidEditionException {
		return EditionDecoder.decode(data, ROOM, RECEPTION);
	}

	private static void assertInvalid(Reason reason, String text) {
		assertInvalid(reason, utf8(text));
	}

	private static void assertInvalid(Reason reason, byte[] data) {
		try {
			Edition edition = decode(data);
			fail("Accepted " + edition + ": " + utf8(data));
		} catch(InvalidEditionException e) {
			assertEquals(e.getMessage(), reason, e.getReason());
		}
	}
}
