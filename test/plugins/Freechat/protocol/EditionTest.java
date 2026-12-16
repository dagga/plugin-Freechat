/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static plugins.Freechat.protocol.ProtocolTestData.ROOM;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.Test;

/** The rules of {@link Message}, {@link Topic} and {@link Edition} which do not depend on the
 *  encoding. */
public final class EditionTest {

	private static final List<Message> NO_MESSAGES = Collections.emptyList();
	private static final List<String> NO_SEEN = Collections.emptyList();

	@Test
	public void testRoundDownToMinute() {
		assertEquals(0, Edition.roundDownToMinute(0));
		assertEquals(0, Edition.roundDownToMinute(59));
		assertEquals(60, Edition.roundDownToMinute(60));
		assertEquals(1797199200L, Edition.roundDownToMinute(1797199259L));
		assertEquals(-60, Edition.roundDownToMinute(-1));
	}

	@Test
	public void testTimesAreRoundedDown() {
		assertEquals(1797199140L, new Message(0, 1797199199L, "a", false).getTime());
		assertEquals(1797199140L, new Topic("t", 1797199141L).getTime());
		Edition edition = new Edition(ROOM, 1797199259L, Presence.HERE, null, NO_MESSAGES,
			NO_SEEN);
		assertEquals(1797199200L, edition.getTime());
	}

	@Test
	public void testMessage() {
		Message message = new Message(42, 1797199140L, "waves", true);
		assertEquals(42, message.getNumber());
		assertEquals("waves", message.getText());
		assertEquals(true, message.isAction());
		assertEquals(new Message(42, 1797199159L, "waves", true), message);
		assertEquals(new Message(42, 1797199159L, "waves", true).hashCode(), message.hashCode());
		assertNotEquals(new Message(42, 1797199140L, "waves", false), message);
		assertNotEquals(new Message(43, 1797199140L, "waves", true), message);
		assertNotEquals(new Message(42, 1797199200L, "waves", true), message);
		assertNotEquals(new Message(42, 1797199140L, "wave", true), message);
		new Message(0, 0, "", false);
		new Message(Long.MAX_VALUE, 0, ProtocolTestData.maximalText('x'), false);
	}

	@Test
	public void testMessageRefusesInvalidValues() {
		assertMessageInvalid(-1, 0, "text");
		assertMessageInvalid(0, -1, "text");
		assertMessageInvalid(0, 0, null);
		assertMessageInvalid(0, 0, "a\nb");
		assertMessageInvalid(0, 0, "\u000304red");
		assertMessageInvalid(0, 0, ProtocolTestData.maximalText('x') + "x");
		// 101 characters of 4 bytes, which a length counted on chars would accept.
		new Message(0, 0, ProtocolTestData.repeat(ProtocolTestData.U_2D800, 100), false);
		assertMessageInvalid(0, 0, ProtocolTestData.repeat(ProtocolTestData.U_2D800, 101));
		assertMessageInvalid(0, 0, ProtocolTestData.repeat(ProtocolTestData.U_10D800, 101));
	}

	@Test
	public void testTopic() {
		assertEquals("", new Topic("", 0).getText());
		new Topic(TextRulesTest.repeat('\u00e9', 100), 0);
		try {
			new Topic(TextRulesTest.repeat('a', 201), 0);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			new Topic("a\u0002b", 0);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		new Topic(ProtocolTestData.repeat(ProtocolTestData.U_10D800, 50), 0);
		try {
			new Topic(ProtocolTestData.repeat(ProtocolTestData.U_10D800, 51), 0);
			fail();
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}

	@Test
	public void testEdition() {
		Random random = new Random(4);
		List<Message> messages = Arrays.asList(new Message(3, 60, "a", false),
			new Message(7, 120, "b", true));
		List<String> seen = ProtocolTestData.randomIds(random, Edition.MAX_SEEN);
		Topic topic = new Topic("topic", 0);
		Edition edition = new Edition(ROOM, 180, Presence.LEAVING, topic, messages, seen);
		assertEquals(Edition.VERSION, edition.getVersion());
		assertEquals(ROOM, edition.getRoom());
		assertEquals(Presence.LEAVING, edition.getPresence());
		assertEquals(topic, edition.getTopic());
		assertEquals(messages, edition.getMessages());
		assertEquals(seen, edition.getSeen());
		assertEquals(new Edition(ROOM, 180, Presence.LEAVING, topic, messages, seen), edition);
		assertEquals(new Edition(ROOM, 180, Presence.LEAVING, topic, messages, seen).hashCode(),
			edition.hashCode());
		assertNotEquals(new Edition(ROOM, 180, Presence.LEAVING, null, messages, seen), edition);
		assertNull(new Edition(ROOM, 180, Presence.HERE, null, NO_MESSAGES, NO_SEEN).getTopic());
	}

	@Test
	public void testEditionRefusesInvalidContent() {
		Random random = new Random(5);
		List<Message> sameNumber = Arrays.asList(new Message(3, 0, "a", false),
			new Message(3, 0, "b", false));
		List<Message> decreasing = Arrays.asList(new Message(3, 0, "a", false),
			new Message(2, 0, "b", false));
		String id = ProtocolTestData.randomId(random);
		assertEditionInvalid(sameNumber, NO_SEEN);
		assertEditionInvalid(decreasing, NO_SEEN);
		assertEditionInvalid(NO_MESSAGES, ProtocolTestData.randomIds(random, Edition.MAX_SEEN + 1));
		assertEditionInvalid(NO_MESSAGES, Arrays.asList(id, id));
		assertEditionInvalid(NO_MESSAGES, Arrays.asList(id.substring(1)));
	}

	@Test
	public void testPresenceValues() {
		assertEquals("here", Presence.HERE.getValue());
		assertEquals("leaving", Presence.LEAVING.getValue());
		assertEquals(Presence.HERE, Presence.fromValue("here"));
		assertEquals(Presence.LEAVING, Presence.fromValue("leaving"));
		assertNull(Presence.fromValue("Here"));
		assertNull(Presence.fromValue("away"));
	}

	private static void assertMessageInvalid(long number, long time, String text) {
		try {
			new Message(number, time, text, false);
			fail("Accepted " + number + ", " + time + ", " + text);
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}

	private static void assertEditionInvalid(List<Message> messages, List<String> seen) {
		try {
			new Edition(ROOM, 0, Presence.HERE, null, messages, seen);
			fail("Accepted " + messages + ", " + seen);
		} catch(IllegalArgumentException e) {
			// Expected.
		}
	}
}
