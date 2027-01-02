/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.Presence;

/** The timing rules of doc/protocol.md section 5 and 7.1. */
public final class PublisherTimingTest extends PublisherTestBase {

	@Test
	public void joinsAtStartAfterTheShortestDelay() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		assertEquals(1, insertCount());
		Insert join = inserter.last();
		assertEquals(ALICE.getInsertURI(), join.insertURI);
		assertEquals("hyphanet", join.room);
		assertEquals(0, join.edition);
		assertTrue(join.presenceEdition);
		Edition edition = join.decode();
		assertEquals(Presence.HERE, edition.getPresence());
		assertEquals(START_SECONDS, edition.getTime());
		assertTrue(edition.getMessages().isEmpty());
		assertEquals(Arrays.asList("hyphanet WAITING"), events);
		succeed(join);
		assertEquals(Arrays.asList("hyphanet WAITING", "hyphanet PRESENT"), events);
	}

	@Test
	public void startupDelayLastsUpToFiveMinutesForAllRooms() throws IOException {
		random.fraction = 1;
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		knownRoom(ALICE, OTHER_ROOM);
		start(ALICE);
		executor.advance(5 * MINUTE - 1);
		assertEquals(0, insertCount());
		executor.advance(1);
		assertEquals(2, insertCount());
		assertTrue(inserter.inserts.get(0).presenceEdition);
		assertTrue(inserter.inserts.get(1).presenceEdition);
	}

	@Test
	public void messagesSentDuringTheStartupDelayWaitForItsEnd() throws IOException {
		random.fraction = 1;
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		executor.advance(MINUTE + 30 * SECOND);
		assertEquals(1, send(ROOM, "early").size());
		executor.advance(3 * MINUTE);
		assertEquals(0, insertCount());
		executor.advance(30 * SECOND);
		assertEquals(1, insertCount());
		Insert join = inserter.last();
		assertFalse(join.presenceEdition);
		assertEquals(Presence.HERE, join.decode().getPresence());
		assertEquals(Arrays.asList("0:early"), messages(join));
		// The time when it was sent, rounded down to the minute.
		assertEquals(START_SECONDS + 60, join.decode().getMessages().get(0).getTime());
		assertEquals(START_SECONDS + 300, join.decode().getTime());
	}

	@Test
	public void joinDuringTheStartupDelayWaitsForItsEnd() throws IOException {
		random.fraction = 1;
		useIdentity(ALICE);
		start(ALICE);
		executor.advance(MINUTE);
		assertTrue(join(ROOM));
		// The counters are checked at once: it is a request, which publishes nothing.
		lookup.last().callback.onNoneFound();
		executor.runReady();
		assertEquals(0, insertCount());
		executor.advance(4 * MINUTE);
		assertEquals(1, insertCount());
		assertEquals(0, inserter.last().edition);
	}

	@Test
	public void messageIsInsertedTwoSecondsLaterAtTheEarliest() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		assertEquals(2, insertCount());
		Insert insert = inserter.last();
		assertEquals(1, insert.edition);
		assertFalse(insert.presenceEdition);
		assertEquals(Arrays.asList("0:hello"), messages(insert));
	}

	@Test
	public void messageIsInsertedEightSecondsLaterAtTheLatest() throws IOException {
		startPresent();
		random.fraction = 1;
		send(ROOM, "hello");
		executor.advance(8 * SECOND - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		assertEquals(2, insertCount());
	}

	@Test
	public void messagesSentDuringTheDelayAreBatched() throws IOException {
		startPresent();
		send(ROOM, "one");
		executor.advance(SECOND);
		send(ROOM, "two");
		executor.advance(SECOND);
		assertEquals(2, insertCount());
		Insert batch = inserter.last();
		assertEquals(Arrays.asList("0:one", "1:two"), messages(batch));
		// A message sent while the insert is in flight only waits for its own delay.
		send(ROOM, "three");
		executor.advance(2 * SECOND - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
		assertEquals(Arrays.asList("0:one", "1:two", "2:three"), messages(inserter.last()));
		assertEquals(2, inserter.last().edition);
	}

	@Test
	public void longTextIsSplitAndWhatDoesNotFitGoesIntoTheNextEdition() throws IOException {
		startPresent();
		char[] text = new char[1000];
		Arrays.fill(text, 'a');
		List<OutgoingMessage> sent = send(ROOM, new String(text));
		assertEquals(3, sent.size());
		executor.advance(2 * SECOND);
		// The next edition does not wait for the end of this insert.
		assertEquals(3, insertCount());
		assertEquals(2, inserter.inserts.get(1).decode().getMessages().size());
		List<String> next = messages(inserter.last());
		assertTrue(next.get(next.size() - 1).startsWith("2:aaaa"));
	}

	@Test
	public void followUpRepeatsTheLastMessagesTwentySecondsLater() throws IOException {
		startPresent();
		send(ROOM, "one");
		send(ROOM, "two");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		executor.advance(20 * SECOND - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
		Insert followUp = inserter.last();
		assertFalse(followUp.presenceEdition);
		assertEquals(Arrays.asList("0:one", "1:two"), messages(followUp));
		// No other follow-up: the next one is the presence edition.
		succeed(followUp);
		executor.advance(9 * MINUTE - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertTrue(inserter.last().presenceEdition);
	}

	@Test
	public void followUpComesThirtySecondsLaterAtTheLatest() throws IOException {
		startPresent();
		random.fraction = 1;
		send(ROOM, "one");
		executor.advance(8 * SECOND);
		succeed(inserter.last());
		executor.advance(30 * SECOND - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
	}

	@Test
	public void followUpOnlyAfterTheLastEdition() throws IOException {
		startPresent();
		send(ROOM, "one");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		executor.advance(10 * SECOND);
		send(ROOM, "two");
		executor.advance(2 * SECOND);
		assertEquals(3, insertCount());
		succeed(inserter.last());
		// 20 s after the first edition, it is not followed up: another edition followed it.
		executor.advance(20 * SECOND - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertEquals(Arrays.asList("0:one", "1:two"), messages(inserter.last()));
	}

	/** The edition of a message comes 2 to 8 s after it, even if another edition was due. */
	@Test
	public void messageSentJustBeforeAFollowUpOrAPresenceEditionKeepsItsDelay()
			throws IOException {
		startPresent();
		send(ROOM, "one");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		executor.advance(20 * SECOND - 1);
		send(ROOM, "two");
		executor.advance(2 * SECOND - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
		assertEquals(Arrays.asList("0:one", "1:two"), messages(inserter.last()));
		succeed(inserter.last());
		executor.advance(20 * SECOND);
		succeed(inserter.last());
		executor.advance(9 * MINUTE - 1);
		assertEquals(4, insertCount());
		send(ROOM, "three");
		executor.advance(2 * SECOND - 1);
		assertEquals(4, insertCount());
		executor.advance(1);
		assertEquals(5, insertCount());
		assertFalse(inserter.last().presenceEdition);
	}

	@Test
	public void presenceEditionEveryNineToElevenMinutes() throws IOException {
		startPresent();
		for(int i = 0; i < 3; i++) {
			executor.advance(9 * MINUTE - 1);
			assertEquals(1 + i, insertCount());
			executor.advance(1);
			assertEquals(2 + i, insertCount());
			Insert presence = inserter.last();
			assertTrue(presence.presenceEdition);
			assertEquals(Presence.HERE, presence.decode().getPresence());
			succeed(presence);
		}
		random.fraction = 1;
		executor.advance(9 * MINUTE);
		succeed(inserter.last());
		executor.advance(11 * MINUTE - 1);
		assertEquals(5, insertCount());
		executor.advance(1);
		assertEquals(6, insertCount());
	}

	@Test
	public void presenceCountsFromTheSuccessOfTheLastInsert() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		executor.advance(MINUTE);
		succeed(inserter.last());
		executor.advance(9 * MINUTE - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		assertEquals(2, insertCount());
	}

	@Test
	public void timesAreRoundedDownToTheMinute() throws IOException {
		startPresent();
		executor.advance(MINUTE + 50 * SECOND);
		send(ROOM, "hello");
		executor.advance(8 * SECOND);
		Edition edition = inserter.last().decode();
		assertEquals(START_SECONDS + 60, edition.getMessages().get(0).getTime());
		assertEquals(START_SECONDS + 60, edition.getTime());
	}

	@Test
	public void firstEditionInARoomIsInsertedAlone() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		send(ROOM, "hello");
		executor.advance(MINUTE);
		assertEquals(1, insertCount());
		assertTrue(store.isInsertInFlight(ALICE.getID(), "hyphanet"));
		succeed(inserter.last());
		assertEquals(2, insertCount());
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
	}

	@Test
	public void publishedMessagesAreRecordedAndReported() throws IOException {
		startPresent();
		List<OutgoingMessage> sent = send(ROOM, "hello");
		assertEquals("hello", sent.get(0).getText());
		assertEquals(ALICE.getID(), sent.get(0).getIdentity());
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		assertEquals(Arrays.asList("queued hello", "published hello #0"), events);
		assertEquals(1, store.getLastMessages(ALICE.getID(), "hyphanet").size());
		assertEquals(2, store.getNextEdition(ALICE.getID(), "hyphanet"));
		assertEquals(1, store.getNextMessageNumber(ALICE.getID(), "hyphanet"));
	}

	@Test
	public void actionAndSanitizedText() throws IOException {
		startPresent();
		List<OutgoingMessage> sent = call(() -> publisher.sendMessage(ROOM, "", true));
		assertEquals(1, sent.size());
		assertTrue(sent.get(0).isAction());
		assertEquals(Collections.emptyList(), send(ROOM, "\u0002\u0003"));
		send(ROOM, "\u0002bold");
		executor.advance(2 * SECOND);
		Edition edition = inserter.last().decode();
		assertTrue(edition.getMessages().get(0).isAction());
		assertEquals("bold", edition.getMessages().get(1).getText());
	}

	@Test
	public void sendingNeedsAJoinedRoom() throws IOException {
		startPresent();
		assertNull(send(OTHER_ROOM, "hello"));
	}
}
