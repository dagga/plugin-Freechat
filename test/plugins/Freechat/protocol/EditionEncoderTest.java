/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static plugins.Freechat.protocol.ProtocolTestData.EXAMPLE;
import static plugins.Freechat.protocol.ProtocolTestData.EXAMPLE_TIME;
import static plugins.Freechat.protocol.ProtocolTestData.LONGEST_ROOM;
import static plugins.Freechat.protocol.ProtocolTestData.ROOM;
import static plugins.Freechat.protocol.ProtocolTestData.maximalText;
import static plugins.Freechat.protocol.ProtocolTestData.utf8;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.Test;

import freenet.support.SimpleFieldSet;

public final class EditionEncoderTest {

	private static final long TIME = EXAMPLE_TIME;
	private static final List<Message> EXAMPLE_MESSAGES = Arrays.asList(
		new Message(41, 1797199080L, "hello", false),
		new Message(42, 1797199140L, "anyone running build 1507?", false));

	@Test
	public void testExampleOfTheSpecification() {
		Edition example = new Edition(ROOM, TIME, Presence.HERE, null, EXAMPLE_MESSAGES,
			Collections.<String>emptyList());
		assertEquals(EXAMPLE, utf8(EditionEncoder.encode(example)));

		EncodedEdition encoded = EditionEncoder.encode(
			new EditionCandidate(ROOM, TIME + 59, Presence.HERE).setNewMessages(EXAMPLE_MESSAGES));
		assertEquals(EXAMPLE, utf8(encoded.getBytes()));
		assertEquals(EXAMPLE.length(), encoded.getLength());
		assertEquals(example, encoded.getEdition());
		assertEquals(EXAMPLE_MESSAGES, encoded.getNewMessages());
		assertEquals(Collections.emptyList(), encoded.getRepeatedMessages());

		// Message 41 repeated and 42 new: the same bytes.
		encoded = EditionEncoder.encode(new EditionCandidate(ROOM, TIME, Presence.HERE)
			.setRepeatedMessages(EXAMPLE_MESSAGES.subList(0, 1))
			.setNewMessages(EXAMPLE_MESSAGES.subList(1, 2)));
		assertEquals(EXAMPLE, utf8(encoded.getBytes()));
		assertEquals(EXAMPLE_MESSAGES.subList(1, 2), encoded.getNewMessages());
		assertEquals(EXAMPLE_MESSAGES.subList(0, 1), encoded.getRepeatedMessages());
	}

	/** Every field, written in the order of the table of section 4.2, and read back by fred's
	 *  SimpleFieldSet as the specification says. */
	@Test
	public void testAllFieldsAreReadableBySimpleFieldSet() throws Exception {
		Random random = new Random(6);
		List<String> seen = ProtocolTestData.randomIds(random, 2);
		String topic = "Build 1507 = stable; see #hyphanet.";
		String text = "=starts with '=', ends with a space ";
		EncodedEdition encoded = EditionEncoder.encode(
			new EditionCandidate(ROOM, TIME, Presence.LEAVING)
			.setTopic(new Topic(topic, TIME - 3600))
			.setSeen(seen)
			.setNewMessages(Arrays.asList(new Message(7, TIME - 60, text, true),
				new Message(8, TIME, "", false))));
		String expected = "Version=1\n"
			+ "Room=hyphanet\n"
			+ "Time=" + TIME + "\n"
			+ "Presence=leaving\n"
			+ "Topic=" + topic + "\n"
			+ "TopicTime=" + (TIME - 3600) + "\n"
			+ "Seen.0=" + seen.get(0) + "\n"
			+ "Seen.1=" + seen.get(1) + "\n"
			+ "Message.0.Number=7\n"
			+ "Message.0.Time=" + (TIME - 60) + "\n"
			+ "Message.0.Text=" + text + "\n"
			+ "Message.0.Action=true\n"
			+ "Message.1.Number=8\n"
			+ "Message.1.Time=" + TIME + "\n"
			+ "Message.1.Text=\n"
			+ "End\n";
		assertEquals(expected, utf8(encoded.getBytes()));
		assertEquals(seen, encoded.getSeen());

		SimpleFieldSet fields = SimpleFieldSet.readFrom(
			new ByteArrayInputStream(encoded.getBytes()), false, true);
		assertEquals("1", fields.get("Version"));
		assertEquals("hyphanet", fields.get("Room"));
		assertEquals(Long.toString(TIME), fields.get("Time"));
		assertEquals("leaving", fields.get("Presence"));
		assertEquals(topic, fields.get("Topic"));
		assertEquals(seen.get(1), fields.get("Seen.1"));
		assertEquals(text, fields.get("Message.0.Text"));
		assertEquals("true", fields.get("Message.0.Action"));
		assertEquals("", fields.get("Message.1.Text"));
		assertEquals("End", fields.getEndMarker());
	}

	@Test
	public void testTimesAreRoundedDown() {
		EncodedEdition encoded = EditionEncoder.encode(
			new EditionCandidate(ROOM, TIME + 59, Presence.HERE)
			.setTopic(new Topic("t", TIME - 1))
			.setNewMessages(Arrays.asList(new Message(0, TIME + 1, "a", false))));
		String text = utf8(encoded.getBytes());
		assertTrue(text, text.contains("\nTime=" + TIME + "\n"));
		assertTrue(text, text.contains("\nTopicTime=" + (TIME - 60) + "\n"));
		assertTrue(text, text.contains("\nMessage.0.Time=" + TIME + "\n"));
	}

	/**
	 * With a topic of 200 bytes, a message of 400 bytes leaves no room for another one: the
	 * filling order keeps the topic, the first new message, then as many Seen entries as fit.
	 */
	@Test
	public void testFillingOrderWithATopic() throws Exception {
		Random random = new Random(7);
		EditionCandidate candidate = new EditionCandidate(ROOM, TIME, Presence.HERE)
			.setTopic(new Topic(TextRulesTest.repeat('t', TextRules.MAX_TOPIC_BYTES), TIME))
			.setRepeatedMessages(maximalMessages(40, 2))
			.setNewMessages(maximalMessages(42, 3))
			.setSeen(ProtocolTestData.randomIds(random, 10));
		EncodedEdition encoded = EditionEncoder.encode(candidate);
		assertEquals(candidate.getNewMessages().subList(0, 1), encoded.getNewMessages());
		assertEquals(Collections.emptyList(), encoded.getRepeatedMessages());
		// 58 bytes of fixed fields, 228 of topic, 462 of message: 276 left, 5 Seen of 51 bytes.
		assertEquals(candidate.getSeen().subList(0, 5), encoded.getSeen());
		assertEquals(58 + 228 + 462 + 5 * 51, encoded.getLength());
		assertDecodesTo(encoded);
	}

	@Test
	public void testFillingOrderWithoutTopic() throws Exception {
		Random random = new Random(8);
		EditionCandidate candidate = new EditionCandidate(ROOM, TIME, Presence.HERE)
			.setRepeatedMessages(maximalMessages(40, 2))
			.setNewMessages(maximalMessages(42, 3))
			.setSeen(ProtocolTestData.randomIds(random, 10));
		EncodedEdition encoded = EditionEncoder.encode(candidate);
		// 58 + 2 * 462 = 982 bytes: no room for a third message nor for a Seen entry.
		assertEquals(candidate.getNewMessages().subList(0, 2), encoded.getNewMessages());
		assertEquals(Collections.emptyList(), encoded.getRepeatedMessages());
		assertEquals(Collections.emptyList(), encoded.getSeen());
		assertEquals(982, encoded.getLength());
		assertDecodesTo(encoded);
	}

	/** Section 4.4: without a topic, an edition has room for one new and one repeated message
	 *  of 400 bytes. The most recent repeated message is the one kept. */
	@Test
	public void testRepeatedMessagesKeepTheMostRecent() throws Exception {
		EditionCandidate candidate = new EditionCandidate(ROOM, TIME, Presence.HERE)
			.setRepeatedMessages(maximalMessages(40, 2))
			.setNewMessages(maximalMessages(42, 1));
		EncodedEdition encoded = EditionEncoder.encode(candidate);
		assertEquals(candidate.getNewMessages(), encoded.getNewMessages());
		assertEquals(candidate.getRepeatedMessages().subList(1, 2),
			encoded.getRepeatedMessages());
		assertEquals(Arrays.asList(41L, 42L), numbers(encoded.getEdition().getMessages()));
		assertDecodesTo(encoded);

		// Short messages: both repeated ones fit.
		candidate.setRepeatedMessages(Arrays.asList(new Message(40, TIME, "a", false),
			new Message(41, TIME, "b", false)));
		encoded = EditionEncoder.encode(candidate);
		assertEquals(candidate.getRepeatedMessages(), encoded.getRepeatedMessages());
		assertEquals(Arrays.asList(40L, 41L, 42L), numbers(encoded.getEdition().getMessages()));
		assertDecodesTo(encoded);
	}

	/** A new message which does not fit stops the new messages, even if a later, shorter one
	 *  would fit: it would leave a gap in the numbers. The space left still takes a short
	 *  repeated message. */
	@Test
	public void testNewMessagesAreKeptWithoutGap() throws Exception {
		List<Message> newMessages = new ArrayList<Message>(maximalMessages(42, 2));
		newMessages.add(new Message(44, TIME, "short", false));
		EditionCandidate candidate = new EditionCandidate(ROOM, TIME, Presence.HERE)
			.setTopic(new Topic(TextRulesTest.repeat('t', TextRules.MAX_TOPIC_BYTES), TIME))
			.setRepeatedMessages(Arrays.asList(new Message(41, TIME, "old", false)))
			.setNewMessages(newMessages);
		EncodedEdition encoded = EditionEncoder.encode(candidate);
		assertEquals(newMessages.subList(0, 1), encoded.getNewMessages());
		assertEquals(candidate.getRepeatedMessages(), encoded.getRepeatedMessages());
		assertDecodesTo(encoded);
	}

	@Test
	public void testAtMostEightSeen() throws Exception {
		Random random = new Random(9);
		EditionCandidate candidate = new EditionCandidate(LONGEST_ROOM, TIME, Presence.HERE)
			.setSeen(ProtocolTestData.randomIds(random, 12));
		EncodedEdition encoded = EditionEncoder.encode(candidate);
		assertEquals(candidate.getSeen().subList(0, Edition.MAX_SEEN), encoded.getSeen());
		assertDecodesTo(encoded);
	}

	/** Many short messages: the indices reach 2 digits, which the size accounts for. */
	@Test
	public void testManyShortMessages() throws Exception {
		List<Message> messages = new ArrayList<Message>();
		for(int i = 0; i < 40; i++)
			messages.add(new Message(1000 + i, TIME, "message " + i, i % 3 == 0));
		EditionCandidate candidate = new EditionCandidate(ROOM, TIME, Presence.HERE)
			.setNewMessages(messages);
		EncodedEdition encoded = EditionEncoder.encode(candidate);
		int included = encoded.getNewMessages().size();
		assertTrue(included > 10 && included < messages.size());
		assertEquals(messages.subList(0, included), encoded.getNewMessages());
		assertTrue(encoded.getLength() <= Edition.MAX_BYTES);
		assertTooLarge(new Edition(ROOM, TIME, Presence.HERE, null,
			messages.subList(0, included + 1), Collections.<String>emptyList()));
		assertDecodesTo(encoded);
	}

	/** Section 4.4: an edition always has room for one new message. Here with the longest
	 *  values of every field. */
	@Test
	public void testOneNewMessageAlwaysFits() throws Exception {
		long farTime = 99999999999L * 60;
		Message message = new Message(Long.MAX_VALUE, farTime, maximalText('m'), true);
		Topic topic = new Topic(TextRulesTest.repeat('\u20ac', 66) + "tt", farTime);
		assertEquals(TextRules.MAX_TOPIC_BYTES, TextRules.utf8Length(topic.getText()));
		EncodedEdition encoded = EditionEncoder.encode(
			new EditionCandidate(LONGEST_ROOM, farTime, Presence.LEAVING)
			.setTopic(topic)
			.setRepeatedMessages(Arrays.asList(new Message(Long.MAX_VALUE - 1, farTime,
				maximalText('r'), true)))
			.setNewMessages(Arrays.asList(message)));
		assertEquals(Arrays.asList(message), encoded.getNewMessages());
		assertEquals(Collections.emptyList(), encoded.getRepeatedMessages());
		assertEquals(topic, encoded.getEdition().getTopic());
		Edition decoded = EditionDecoder.decode(encoded.getBytes(), LONGEST_ROOM, farTime);
		assertEquals(encoded.getEdition(), decoded);
	}

	/**
	 * Section 4.4 says that without a topic there is always room for one repeated message, but
	 * two maximal actions in a room of 32 characters take 1053 bytes: the encoder then leaves
	 * the repeated message out.
	 */
	@Test
	public void testTwoMaximalActionsDoNotAlwaysFit() throws Exception {
		EditionCandidate candidate = new EditionCandidate(LONGEST_ROOM, TIME, Presence.LEAVING)
			.setRepeatedMessages(Arrays.asList(new Message(41, TIME, maximalText('r'), true)))
			.setNewMessages(Arrays.asList(new Message(42, TIME, maximalText('n'), true)));
		EncodedEdition encoded = EditionEncoder.encode(candidate);
		assertEquals(candidate.getNewMessages(), encoded.getNewMessages());
		assertEquals(Collections.emptyList(), encoded.getRepeatedMessages());
		assertTooLarge(new Edition(LONGEST_ROOM, TIME, Presence.LEAVING, null,
			Arrays.asList(candidate.getRepeatedMessages().get(0),
				candidate.getNewMessages().get(0)),
			Collections.<String>emptyList()));
	}

	/**
	 * A long line of characters of 4 bytes, split and queued as new messages with the longest
	 * topic: every edition takes at least the oldest one, so the queue never blocks.
	 */
	@Test
	public void testSplitLinesNeverBlockTheNewMessages() throws Exception {
		List<String> texts = TextRules.toMessageTexts(
			ProtocolTestData.repeat(ProtocolTestData.U_2D800, 1000)
			+ ProtocolTestData.repeat(ProtocolTestData.U_10D800, 1000));
		assertEquals(20, texts.size());
		List<Message> queue = new ArrayList<Message>();
		for(int i = 0; i < texts.size(); i++) {
			assertEquals(TextRules.MAX_MESSAGE_BYTES, utf8(texts.get(i)).length);
			queue.add(new Message(Long.MAX_VALUE - texts.size() + i, TIME, texts.get(i), true));
		}
		Topic topic = new Topic(ProtocolTestData.repeat(ProtocolTestData.U_10D800, 50), TIME);
		int editions = 0;
		while(!queue.isEmpty()) {
			EncodedEdition encoded = EditionEncoder.encode(
				new EditionCandidate(LONGEST_ROOM, TIME, Presence.LEAVING).setTopic(topic)
				.setNewMessages(queue));
			assertTrue(encoded.getLength() <= Edition.MAX_BYTES);
			assertEquals(queue.subList(0, 1), encoded.getNewMessages());
			assertDecodesTo(encoded);
			queue = queue.subList(1, queue.size());
			editions++;
		}
		assertEquals(texts.size(), editions);
	}

	/**
	 * Random candidates, many of them too large: the result is never larger than 1024 bytes,
	 * decodes to what the encoder says it holds, follows the filling order, and is full: the
	 * next element in the filling order would not have fit.
	 */
	@Test
	public void testRandomCandidates() throws Exception {
		Random random = new Random(10);
		for(int round = 0; round < 500; round++) {
			EditionCandidate candidate = randomCandidate(random);
			EncodedEdition encoded = EditionEncoder.encode(candidate);
			assertTrue(encoded.getLength() <= Edition.MAX_BYTES);
			assertDecodesTo(encoded);

			List<Message> newMessages = candidate.getNewMessages();
			List<Message> repeated = candidate.getRepeatedMessages();
			List<String> seen = candidate.getSeen();
			int newCount = encoded.getNewMessages().size();
			int repeatedCount = encoded.getRepeatedMessages().size();
			int seenCount = encoded.getSeen().size();
			assertEquals(newMessages.subList(0, newCount), encoded.getNewMessages());
			assertEquals(repeated.subList(repeated.size() - repeatedCount, repeated.size()),
				encoded.getRepeatedMessages());
			assertEquals(seen.subList(0, seenCount), encoded.getSeen());
			assertTrue(seenCount <= Edition.MAX_SEEN);

			Topic topic = candidate.getTopic();
			assertEquals(topic, encoded.getEdition().getTopic());
			List<String> noSeen = Collections.emptyList();
			if(newCount < newMessages.size()) {
				assertTooLarge(new Edition(candidate.getRoom(), candidate.getTime(),
					candidate.getPresence(), topic, newMessages.subList(0, newCount + 1), noSeen));
			}
			List<Message> messages = new ArrayList<Message>(encoded.getRepeatedMessages());
			messages.addAll(encoded.getNewMessages());
			if(repeatedCount < repeated.size()) {
				List<Message> more = new ArrayList<Message>(messages);
				more.add(0, repeated.get(repeated.size() - repeatedCount - 1));
				assertTooLarge(new Edition(candidate.getRoom(), candidate.getTime(),
					candidate.getPresence(), topic, more, noSeen));
			}
			if(seenCount < Math.min(seen.size(), Edition.MAX_SEEN)) {
				assertTooLarge(new Edition(candidate.getRoom(), candidate.getTime(),
					candidate.getPresence(), topic, messages, seen.subList(0, seenCount + 1)));
			}
		}
	}

	@Test
	public void testRepeatedMessagesMustBeOlderThanNewOnes() {
		EditionCandidate candidate = new EditionCandidate(ROOM, TIME, Presence.HERE)
			.setRepeatedMessages(Arrays.asList(new Message(42, TIME, "a", false)))
			.setNewMessages(Arrays.asList(new Message(42, TIME, "b", false)));
		try {
			EditionEncoder.encode(candidate);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}

	@Test
	public void testCandidateRefusesInvalidContent() {
		Random random = new Random(11);
		EditionCandidate candidate = new EditionCandidate(ROOM, TIME, Presence.HERE);
		String id = ProtocolTestData.randomId(random);
		List<Message> decreasing = Arrays.asList(new Message(2, TIME, "a", false),
			new Message(1, TIME, "b", false));
		try {
			candidate.setSeen(Arrays.asList(id, id));
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			candidate.setSeen(Arrays.asList(id.replace(id.charAt(0), '+')));
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			candidate.setNewMessages(decreasing);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			candidate.setRepeatedMessages(decreasing);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}

	@Test
	public void testEncodingAnEditionTooLargeFails() {
		assertTooLarge(new Edition(ROOM, TIME, Presence.HERE, null, maximalMessages(0, 3),
			Collections.<String>emptyList()));
	}

	@Test
	public void testBytesAreACopy() {
		EncodedEdition encoded = EditionEncoder.encode(
			new EditionCandidate(ROOM, TIME, Presence.HERE));
		encoded.getBytes()[0] = 'X';
		assertEquals('V', encoded.getBytes()[0]);
	}

	private static EditionCandidate randomCandidate(Random random) {
		long time = Edition.roundDownToMinute(1700000000L + random.nextInt(1000000000));
		EditionCandidate candidate = new EditionCandidate(
			random.nextBoolean() ? ROOM : LONGEST_ROOM, time,
			random.nextBoolean() ? Presence.HERE : Presence.LEAVING);
		if(random.nextBoolean()) {
			candidate.setTopic(new Topic(ProtocolTestData.randomText(random,
				TextRules.MAX_TOPIC_BYTES), time - random.nextInt(100000)));
		}
		long number = random.nextBoolean() ? random.nextInt(100) : Long.MAX_VALUE / 2;
		List<Message> repeated = new ArrayList<Message>();
		for(int i = random.nextInt(3); i > 0; i--)
			repeated.add(randomMessage(random, number++, time));
		List<Message> newMessages = new ArrayList<Message>();
		for(int i = random.nextInt(7); i > 0; i--)
			newMessages.add(randomMessage(random, number++, time));
		return candidate.setRepeatedMessages(repeated).setNewMessages(newMessages)
			.setSeen(ProtocolTestData.randomIds(random, random.nextInt(12)));
	}

	private static Message randomMessage(Random random, long number, long time) {
		String text = random.nextInt(4) == 0 ? maximalText('x')
			: ProtocolTestData.randomText(random, TextRules.MAX_MESSAGE_BYTES);
		return new Message(number, time - random.nextInt(1000), text, random.nextBoolean());
	}

	/** Messages of 400 bytes with consecutive numbers. */
	private static List<Message> maximalMessages(long firstNumber, int count) {
		List<Message> messages = new ArrayList<Message>();
		for(int i = 0; i < count; i++)
			messages.add(new Message(firstNumber + i, TIME, maximalText((char)('a' + i)), false));
		return messages;
	}

	private static List<Long> numbers(List<Message> messages) {
		List<Long> numbers = new ArrayList<Long>();
		for(Message message : messages)
			numbers.add(message.getNumber());
		return numbers;
	}

	private static void assertDecodesTo(EncodedEdition encoded) throws Exception {
		Edition edition = encoded.getEdition();
		assertEquals(edition, EditionDecoder.decode(encoded.getBytes(), edition.getRoom(),
			edition.getTime()));
		assertEquals(utf8(encoded.getBytes()), utf8(EditionEncoder.encode(edition)));
	}

	private static void assertTooLarge(Edition edition) {
		try {
			EditionEncoder.encode(edition);
			fail("Fits in " + Edition.MAX_BYTES + " bytes: " + edition);
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}
}
