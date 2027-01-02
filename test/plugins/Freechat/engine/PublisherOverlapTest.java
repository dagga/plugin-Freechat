/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.transport.TransportFailure.Kind;

/** Several inserts in flight in a room, doc/protocol.md section 5. */
public final class PublisherOverlapTest extends PublisherTestBase {

	/** Sends a message and lets its edition start: the shortest delay is 2 s. */
	private Insert sendAndInsert(String text) {
		int count = insertCount();
		send(ROOM, text);
		executor.advance(2 * SECOND);
		assertEquals("The edition of " + text, count + 1, insertCount());
		return inserter.last();
	}

	/** The same after a collision, whose check may delay the edition. */
	private Insert sendAndInsertAfter(String text, long delay) {
		send(ROOM, text);
		executor.advance(delay);
		return inserter.last();
	}

	/** Fails an edition, and every unchanged retry of it, until it is composed again. */
	private Insert failUntilComposedAgain(Insert first) {
		fail(first, Kind.TRANSIENT);
		while(true) {
			int count = insertCount();
			while(insertCount() == count)
				executor.advance(SECOND);
			Insert retry = inserter.last();
			assertEquals(first.edition, retry.edition);
			if(!Arrays.equals(first.data, retry.data))
				return retry;
			fail(retry, Kind.TRANSIENT);
		}
	}

	private static byte[] foreignEdition(long... numbers) {
		List<Message> messages = new ArrayList<Message>();
		for(long number : numbers)
			messages.add(new Message(number, START_SECONDS, "old", false));
		return EditionEncoder.encode(new Edition(ROOM, START_SECONDS, Presence.HERE, null,
			messages, Collections.<String>emptyList()));
	}

	private int count(String event) {
		return Collections.frequency(events, event);
	}

	@Test
	public void editionsDoNotWaitForTheOnesBefore() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		Insert three = sendAndInsert("three");
		assertEquals(3, inserter.running().size());
		assertEquals(1, one.edition);
		assertEquals(2, two.edition);
		assertEquals(3, three.edition);
		assertEquals(Arrays.asList("0:one"), messages(one));
		assertEquals(Arrays.asList("0:one", "1:two"), messages(two));
		// The last 2 messages are repeated, although none is published yet.
		assertEquals(Arrays.asList("0:one", "1:two", "2:three"), messages(three));
		Insert four = sendAndInsert("four");
		assertEquals(Arrays.asList("1:two", "2:three", "3:four"), messages(four));
	}

	@Test
	public void insertsMayEndInAnyOrder() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		Insert three = sendAndInsert("three");
		succeed(three);
		succeed(one);
		assertTrue(store.isInsertInFlight(ALICE.getID(), ROOM.toString()));
		succeed(two);
		assertFalse(store.isInsertInFlight(ALICE.getID(), ROOM.toString()));
		assertEquals(4, store.getNextEdition(ALICE.getID(), ROOM.toString()));
		assertEquals("two", store.getLastMessages(ALICE.getID(), ROOM.toString()).get(0)
			.getText());
		assertEquals("three", store.getLastMessages(ALICE.getID(), ROOM.toString()).get(1)
			.getText());
		for(String text : Arrays.asList("one #0", "two #1", "three #2"))
			assertEquals(1, count("published " + text));
		assertEquals(4, sendAndInsert("four").edition);
	}

	@Test
	public void atMostSoManyInsertsInFlight() throws IOException {
		startPresent();
		Insert first = sendAndInsert("m0");
		for(int i = 1; i < Publisher.MAX_INSERTS_IN_FLIGHT; i++)
			sendAndInsert("m" + i);
		assertEquals(Publisher.MAX_INSERTS_IN_FLIGHT, inserter.running().size());
		int count = insertCount();
		send(ROOM, "waits");
		send(ROOM, "too");
		executor.advance(MINUTE);
		assertEquals(count, insertCount());
		succeed(first);
		assertEquals(count + 1, insertCount());
		List<String> held = messages(inserter.last());
		assertTrue(held.toString(), held.containsAll(Arrays.asList("5:waits", "6:too")));
		assertEquals(Publisher.MAX_INSERTS_IN_FLIGHT, inserter.running().size());
	}

	@Test
	public void roomsOverlapIndependently() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		knownRoom(ALICE, OTHER_ROOM);
		start(ALICE);
		for(Insert join : inserter.running())
			succeed(join);
		for(int i = 0; i < Publisher.MAX_INSERTS_IN_FLIGHT; i++)
			sendAndInsert("m" + i);
		send(OTHER_ROOM, "elsewhere");
		executor.advance(2 * SECOND);
		assertEquals(OTHER_ROOM.toString(), inserter.last().room);
		assertEquals(1, inserter.last().edition);
	}

	@Test
	public void followUpCountsFromTheStartOfTheLastInsert() throws IOException {
		startPresent();
		sendAndInsert("one");
		executor.advance(10 * SECOND);
		sendAndInsert("two");
		// 20 s after the first one, nothing: another edition followed it.
		executor.advance(20 * SECOND - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertEquals(3, inserter.running().size());
		assertEquals(Arrays.asList("0:one", "1:two"), messages(inserter.last()));
		assertFalse(inserter.last().presenceEdition);
		// One follow-up only.
		executor.advance(5 * MINUTE);
		assertEquals(4, insertCount());
	}

	@Test
	public void noPresenceEditionWhileAnInsertIsInFlight() throws IOException {
		startPresent();
		executor.advance(8 * MINUTE);
		Insert message = sendAndInsert("slow");
		executor.advance(20 * SECOND);
		succeed(inserter.last()); // The follow-up.
		int count = insertCount();
		executor.advance(15 * MINUTE);
		assertEquals(count, insertCount());
		succeed(message);
		executor.advance(9 * MINUTE - 1);
		assertEquals(count, insertCount());
		executor.advance(1);
		assertEquals(count + 1, insertCount());
		assertTrue(inserter.last().presenceEdition);
	}

	@Test
	public void leavingWaitsForEveryInsert() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		send(ROOM, "bye");
		assertTrue(part(ROOM));
		executor.advance(MINUTE);
		assertEquals(3, insertCount());
		succeed(two);
		executor.advance(MINUTE);
		assertEquals(3, insertCount());
		succeed(one);
		assertEquals(4, insertCount());
		Insert leaving = inserter.last();
		assertEquals(3, leaving.edition);
		assertEquals(Presence.LEAVING, leaving.decode().getPresence());
		assertEquals(Arrays.asList("0:one", "1:two", "2:bye"), messages(leaving));
		succeed(leaving);
		executor.advance(20 * MINUTE);
		assertEquals(4, insertCount());
		assertTrue(events.contains("hyphanet ABSENT"));
	}

	@Test
	public void joiningAgainBeforeTheLeavingEditionGoesOnOverlapping() throws IOException {
		startPresent();
		sendAndInsert("one");
		assertTrue(part(ROOM));
		assertTrue(join(ROOM));
		Insert two = sendAndInsert("two");
		assertEquals(Presence.HERE, two.decode().getPresence());
		assertEquals(2, inserter.running().size());
	}

	@Test
	public void failedEditionsAreSettledInOrderBeforeAnyNewOne() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		Insert three = sendAndInsert("three");
		fail(two, Kind.TRANSIENT);
		send(ROOM, "new");
		// Nothing starts while the others are in flight, whatever the delay of the retry.
		executor.advance(5 * shortestRetry(1));
		assertEquals(4, insertCount());
		fail(one, Kind.TRANSIENT);
		executor.advance(5 * shortestRetry(2));
		assertEquals(4, insertCount());
		succeed(three);
		executor.runReady();
		assertEquals(5, insertCount());
		Insert retriedOne = inserter.last();
		assertEquals(1, retriedOne.edition);
		assertArrayEquals(one.data, retriedOne.data);
		executor.advance(MINUTE);
		assertEquals("One at a time", 5, insertCount());
		succeed(retriedOne);
		assertEquals(6, insertCount());
		Insert retriedTwo = inserter.last();
		assertEquals(2, retriedTwo.edition);
		assertArrayEquals(two.data, retriedTwo.data);
		succeed(retriedTwo);
		assertEquals(7, insertCount());
		assertEquals(4, inserter.last().edition);
		assertEquals(Arrays.asList("1:two", "2:three", "3:new"), messages(inserter.last()));
		for(String text : Arrays.asList("one #0", "two #1", "three #2"))
			assertEquals(1, count("published " + text));
		// They overlap again.
		assertEquals(5, sendAndInsert("again").edition);
	}

	@Test
	public void successOfALaterEditionDoesNotShortenTheRetryDelay() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(one, Kind.TRANSIENT);
		executor.advance(SECOND);
		succeed(two);
		executor.advance(shortestRetry(1) - SECOND - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertEquals(1, inserter.last().edition);
	}

	/** One outage makes every insert in flight fail: it counts once. */
	@Test
	public void insertsWhichFailTogetherDelayTheRetryOnce() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		Insert three = sendAndInsert("three");
		fail(three, Kind.TRANSIENT);
		fail(one, Kind.TRANSIENT);
		fail(two, Kind.TRANSIENT);
		executor.advance(shortestRetry(1) - 1);
		assertEquals(4, insertCount());
		executor.advance(1);
		assertEquals(5, insertCount());
		// The retry started after that failure: its own is the second one.
		fail(inserter.last(), Kind.TRANSIENT);
		executor.advance(shortestRetry(2) - 1);
		assertEquals(5, insertCount());
		executor.advance(1);
		assertEquals(6, insertCount());
		assertEquals(1, inserter.last().edition);
	}

	@Test
	public void failureBesideACollisionStillDelaysTheRetry() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(two, Kind.COLLISION);
		fail(one, Kind.TRANSIENT);
		executor.advance(shortestRetry(1) - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertEquals(1, inserter.last().edition);
	}

	/** The message before the dropped one still gets its follow-up, and only one. */
	@Test
	public void fatalFailureOfTheLastEditionKeepsTheFollowUpOfTheOneBefore()
			throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		succeed(one);
		fail(two, Kind.FATAL);
		executor.advance(18 * SECOND - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertEquals(Arrays.asList("0:one"), messages(inserter.last()));
		// A follow-up which fails so is not tried again.
		fail(inserter.last(), Kind.FATAL);
		executor.advance(8 * MINUTE);
		assertEquals(4, insertCount());
	}

	@Test
	public void fatalFailureInTheMiddleLeavesItsNumberUnused() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		Insert three = sendAndInsert("three");
		fail(two, Kind.FATAL);
		succeed(three);
		succeed(one);
		// The edition after it repeats its message.
		assertEquals(Arrays.asList("0:one", "1:two", "2:three"), messages(three));
		assertEquals(1, count("published two #1"));
		for(String event : events)
			assertFalse(event, event.startsWith("failed"));
		assertEquals(4, sendAndInsert("four").edition);
	}

	@Test
	public void collisionInTheMiddleIsCheckedOnceTheOthersEnded() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(one, Kind.COLLISION);
		executor.advance(MINUTE);
		assertTrue(lookup.lookups.isEmpty());
		assertEquals(3, insertCount());
		succeed(two);
		assertEquals(1, lookup.last().fromEdition);
		// The latest edition is the one of this node which followed.
		lookup.last().callback.onFound(2);
		executor.runReady();
		assertEquals(1, fetcher.fetches.size());
		assertEquals(2, fetcher.last().edition);
		fetcher.last().callback.onFetched(2, two.data);
		executor.runReady();
		// Another program used the number, but the later edition repeats the message.
		assertEquals(1, count("published one #0"));
		assertEquals(1, count("published two #1"));
		// The follow-up, which was due, then the next message: "one" gets no other number.
		assertEquals(4, insertCount());
		assertEquals(3, inserter.last().edition);
		assertEquals(Arrays.asList("0:one", "1:two"), messages(inserter.last()));
		succeed(inserter.last());
		Insert three = sendAndInsertAfter("three", 2 * SECOND);
		assertEquals(4, three.edition);
		assertEquals(Arrays.asList("0:one", "1:two", "2:three"), messages(three));
	}

	@Test
	public void twoCollisionsAreCheckedOneAfterTheOther() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(two, Kind.COLLISION);
		fail(one, Kind.COLLISION);
		assertEquals(1, lookup.lookups.size());
		assertEquals(1, lookup.last().fromEdition);
		lookup.last().callback.onFound(2);
		executor.runReady();
		fetcher.last().callback.onFetched(2, foreignEdition(5, 6));
		executor.runReady();
		assertEquals("No new edition yet", 3, insertCount());
		assertEquals(2, lookup.lookups.size());
		assertEquals(2, lookup.last().fromEdition);
		lookup.last().callback.onFound(2);
		executor.runReady();
		fetcher.last().callback.onFetched(2, foreignEdition(5, 6));
		executor.advance(Publisher.MAX_RETRY_DELAY);
		Insert next = inserter.inserts.get(3);
		assertEquals(3, next.edition);
		assertEquals("In the order in which they were sent",
			Arrays.asList("7:one", "8:two"), messages(next));
		succeed(next);
		assertEquals(1, count("published one #7"));
		assertEquals(1, count("published two #8"));
	}

	/** The first attempt reached the network although it was reported as failed, and a later
	 *  edition was inserted meanwhile. */
	@Test
	public void earlierAttemptIsRecognizedBeforeALaterEdition() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		succeed(two);
		Insert composedAgain = failUntilComposedAgain(one);
		fail(composedAgain, Kind.COLLISION);
		assertEquals(1, lookup.last().fromEdition);
		lookup.last().callback.onFound(2);
		executor.runReady();
		assertEquals(1, fetcher.last().edition);
		fetcher.last().callback.onFetched(1, one.data);
		int count = insertCount();
		executor.runReady();
		assertEquals(1, fetcher.fetches.size());
		assertEquals(1, count("published one #0"));
		// Only the follow-up of the later edition, which waited until now: the message is not
		// published twice.
		assertEquals(count + 1, insertCount());
		assertEquals(3, inserter.last().edition);
		assertEquals(Arrays.asList("0:one", "1:two"), messages(inserter.last()));
		Insert next = sendAndInsert("three");
		assertEquals(4, next.edition);
		assertEquals(Arrays.asList("0:one", "1:two", "2:three"), messages(next));
	}

	/** The same, but the edition found at that number is not the earlier attempt. */
	@Test
	public void foreignEditionBeforeALaterOneIsNotTakenForAnEarlierAttempt()
			throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		succeed(two);
		fail(failUntilComposedAgain(one), Kind.COLLISION);
		lookup.last().callback.onFound(2);
		executor.runReady();
		assertEquals(1, fetcher.last().edition);
		fetcher.last().callback.onFetched(1, foreignEdition(0));
		executor.runReady();
		assertEquals(2, fetcher.last().edition);
		fetcher.last().callback.onFetched(2, two.data);
		executor.advance(Publisher.MAX_RETRY_DELAY);
		// It is settled: the room goes on after the latest edition, which repeats the message.
		assertEquals(1, count("published one #0"));
		Insert next = inserter.running().get(0);
		assertEquals(3, next.edition);
		assertEquals(Arrays.asList("0:one", "1:two"), messages(next));
	}

	/** Two editions composed again after a longer topic each leave a message out: the messages
	 *  left out stay in the order of their numbers. */
	@Test
	public void messagesLeftOutOfTwoEditionsKeepTheirOrder() throws IOException {
		startPresent();
		char[] filling = new char[330];
		Arrays.fill(filling, 'x');
		String text = new String(filling);
		for(int i = 0; i < 2; i++) {
			send(ROOM, text);
			send(ROOM, text);
			executor.advance(2 * SECOND);
		}
		Insert one = inserter.inserts.get(1);
		Insert two = inserter.inserts.get(2);
		assertEquals(2, two.decode().getMessages().size());
		assertTrue(call(() -> publisher.setTopic(ROOM, text.substring(0, 200))));
		fail(one, Kind.TRANSIENT);
		executor.advance(6 * MINUTE);
		fail(two, Kind.TRANSIENT);
		executor.advance(MINUTE);
		send(ROOM, "last");
		for(int i = 0; i < 10; i++) {
			for(Insert insert : inserter.running())
				succeed(insert);
			executor.advance(MINUTE);
		}
		List<String> published = new ArrayList<String>();
		for(String event : events)
			if(event.startsWith("published"))
				published.add(event.substring(event.indexOf('#')));
		Collections.sort(published);
		assertEquals(Arrays.asList("#0", "#1", "#2", "#3", "#4"), published);
		assertEquals(1, count("published last #4"));
	}

	/** An edition composed beside another one gets its number only when its insert is recorded:
	 *  never the number of the other one, which failed meanwhile. */
	@Test
	public void editionWhichTheStoreRefusedComesAfterTheFailedOnes() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		executor.advance(20 * SECOND - 1);
		setStoreWritable(false);
		executor.advance(1);
		assertEquals("The follow-up is not recorded", 2, insertCount());
		setStoreWritable(true);
		fail(one, Kind.TRANSIENT);
		executor.advance(Publisher.MAX_RETRY_DELAY);
		assertEquals(3, insertCount());
		assertEquals(1, inserter.last().edition);
		assertArrayEquals(one.data, inserter.last().data);
		succeed(inserter.last());
		assertEquals(4, insertCount());
		assertEquals(2, inserter.last().edition);
		assertEquals(Arrays.asList("0:one"), messages(inserter.last()));
	}

	@Test
	public void switchOfIdentityWaitsForEveryInsert() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		assertNotNull(call(() -> publisher.switchIdentity(BOB)));
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		succeed(two);
		executor.advance(Publisher.MAX_SWITCH_WAIT + MINUTE);
		assertNull(store.getPublishingIdentity());
		fail(one, Kind.TRANSIENT);
		// The edition which succeeded repeats the message of the other one.
		assertFalse(events.contains("failed one PUBLICATION_UNCERTAIN"));
		assertEquals(1, count("published one #0"));
		assertTrue(events.contains("published two #1"));
		executor.advance(StateStore.MEMBER_EXPIRY - 1);
		assertEquals(3, insertCount());
		executor.advance(1 + Publisher.SWITCH_CHECK_INTERVAL);
		assertEquals(4, insertCount());
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	@Test
	public void switchingBackTakesOverEveryInsert() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		assertNotNull(call(() -> publisher.switchIdentity(BOB)));
		assertNull(call(() -> publisher.switchIdentity(ALICE)));
		send(ROOM, "three");
		executor.advance(MINUTE);
		assertEquals(3, insertCount());
		fail(one, Kind.TRANSIENT);
		succeed(two);
		executor.advance(shortestRetry(1));
		assertEquals(4, insertCount());
		assertEquals(1, inserter.last().edition);
		assertArrayEquals(one.data, inserter.last().data);
		succeed(inserter.last());
		assertEquals(3, inserter.last().edition);
		assertEquals(Arrays.asList("0:one", "1:two", "2:three"), messages(inserter.last()));
	}

	@Test
	public void terminateCancelsEveryInsertAndTheNextStartGoesOn() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		Insert three = sendAndInsert("three");
		succeed(two);
		restart(ALICE);
		assertTrue(one.cancelled);
		assertTrue(three.cancelled);
		assertFalse(two.cancelled);
		Insert join = inserter.last();
		assertEquals(3, join.edition);
		assertEquals(Presence.HERE, join.decode().getPresence());
		// Edition 3 had reached the network: the check finds it, and it makes the member present.
		fail(join, Kind.COLLISION);
		lookup.last().callback.onFound(3);
		executor.runReady();
		fetcher.last().callback.onFetched(3, three.data);
		executor.runReady();
		assertTrue(events.contains("hyphanet PRESENT"));
		Insert next = sendAndInsert("four");
		assertEquals(4, next.edition);
		assertTrue(messages(next).toString(), messages(next).contains("3:four"));
	}

	/** The node crashed: nothing was recorded for the inserts in flight. */
	@Test
	public void storeOpenedAfterACrashHasNoInsertInFlight() throws IOException {
		startPresent();
		sendAndInsert("one");
		sendAndInsert("two");
		StateStore reloaded = new StateStore(storeDirectory);
		assertFalse(reloaded.isInsertInFlight(ALICE.getID(), ROOM.toString()));
		assertEquals(1, reloaded.getNextEdition(ALICE.getID(), ROOM.toString()));
		assertEquals(2, reloaded.getNextMessageNumber(ALICE.getID(), ROOM.toString()));
	}

	/** Answers the request of the last edition asked for. */
	private void answerFetch(long edition, byte[] data) {
		assertEquals(edition, fetcher.last().edition);
		if(data == null)
			fetcher.last().callback.onNotFound(edition);
		else
			fetcher.last().callback.onFetched(edition, data);
		executor.runReady();
	}

	/** Edition 1 was lost at the stop, but 2 reached the network: the readers are past 1. */
	@Test
	public void startAfterAStopLooksForALaterEdition() throws IOException {
		startPresent();
		sendAndInsert("one");
		Insert two = sendAndInsert("two");
		int inserts = insertCount();
		int fetches = fetcher.fetches.size();
		restart(ALICE);
		executor.advance(Publisher.LATER_EDITION_DELAY - 1);
		assertEquals("It may be on its way", fetches, fetcher.fetches.size());
		executor.advance(1);
		answerFetch(1, null);
		assertEquals("Nothing before the answer", inserts, insertCount());
		answerFetch(2, two.data);
		assertEquals(3, inserter.last().edition);
		assertEquals(Presence.HERE, inserter.last().decode().getPresence());
		assertEquals(inserts + 1, insertCount());
	}

	/** The readers do not go past two missing editions: the room must not either. */
	@Test
	public void startAfterAStopDoesNotGoPastTwoLostEditions() throws IOException {
		startPresent();
		for(int i = 0; i < 4; i++)
			sendAndInsert("m" + i);
		int inserts = insertCount();
		restart(ALICE);
		executor.advance(Publisher.LATER_EDITION_DELAY);
		answerFetch(1, inserter.inserts.get(1).data);
		answerFetch(2, null);
		answerFetch(3, null);
		assertEquals("4 is not requested", inserts + 1, insertCount());
		assertEquals(2, inserter.last().edition);
	}

	@Test
	public void startAfterAStopGoesOnIfNoLaterEditionExists() throws IOException {
		startPresent();
		sendAndInsert("one");
		sendAndInsert("two");
		int inserts = insertCount();
		restart(ALICE);
		executor.advance(Publisher.LATER_EDITION_DELAY);
		// A request which fails otherwise than by "not found" says nothing.
		fetcher.last().callback.onFailed(1, new TransportFailure(Kind.TRANSIENT, "test"));
		executor.runReady();
		assertEquals(inserts, insertCount());
		executor.advance(shortestRetry(1));
		answerFetch(1, null);
		answerFetch(2, null);
		assertEquals(inserts + 1, insertCount());
		assertEquals(1, inserter.last().edition);
		assertEquals(Presence.HERE, inserter.last().decode().getPresence());
	}

	/** Long after the stop, only the delay at startup is left to wait for. */
	@Test
	public void startLongAfterAStopLooksAtTheEndOfTheStartupDelay() throws IOException {
		startPresent();
		sendAndInsert("one");
		sendAndInsert("two");
		terminate();
		int fetches = fetcher.fetches.size();
		executor.advance(60 * MINUTE);
		restart(ALICE);
		executor.runReady();
		assertEquals(fetches + 1, fetcher.fetches.size());
	}

	/** An edition which failed beside a collision holds a number of the foreign edition. */
	@Test
	public void failedEditionGetsNumbersAboveTheForeignOnes() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(one, Kind.COLLISION);
		fail(two, Kind.TRANSIENT);
		lookup.last().callback.onFound(1);
		executor.runReady();
		fetcher.last().callback.onFetched(1, foreignEdition(0, 1));
		executor.advance(MINUTE);
		Insert next = inserter.inserts.get(3);
		assertEquals(2, next.edition);
		assertEquals(Arrays.asList("2:one", "3:two"), messages(next));
		succeed(next);
		assertEquals(1, count("published one #2"));
		assertEquals(1, count("published two #3"));
	}

	/** The same when the edition which collided held no message, only a topic. */
	@Test
	public void failedEditionDoesNotKeepANumberOfAForeignOne() throws IOException {
		startPresent();
		assertTrue(call(() -> publisher.setTopic(ROOM, "topic")));
		executor.advance(2 * SECOND);
		Insert topic = inserter.last();
		Insert one = sendAndInsert("one");
		assertEquals(Arrays.asList("0:one"), messages(one));
		fail(one, Kind.TRANSIENT);
		fail(topic, Kind.COLLISION);
		lookup.last().callback.onFound(1);
		executor.runReady();
		fetcher.last().callback.onFetched(1, foreignEdition(0));
		executor.advance(MINUTE);
		assertEquals(2, inserter.last().edition);
		assertEquals(Arrays.asList("1:one"), messages(inserter.last()));
	}

	/** Once composed again, the failed edition no longer repeats the message sent before. */
	@Test
	public void failedEditionDoesNotOvertakeAMessageWhichCollided() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(two, Kind.TRANSIENT);
		fail(one, Kind.COLLISION);
		lookup.last().callback.onFound(1);
		executor.runReady();
		fetcher.last().callback.onFetched(1, foreignEdition());
		executor.advance(MINUTE);
		Insert retry = inserter.last();
		int count = insertCount();
		while(insertCount() == count || Arrays.equals(two.data, inserter.last().data)) {
			if(!inserter.running().isEmpty())
				fail(inserter.last(), Kind.TRANSIENT);
			executor.advance(MINUTE);
		}
		assertEquals(2, retry.edition);
		assertEquals(2, inserter.last().edition);
		assertEquals(Arrays.asList("2:one", "3:two"), messages(inserter.last()));
	}

	@Test
	public void oneOutageAfterSwitchingBackCountsOnce() throws IOException {
		startPresent();
		for(int i = 0; i < 5; i++)
			sendAndInsert("m" + i);
		assertNotNull(call(() -> publisher.switchIdentity(BOB)));
		assertNull(call(() -> publisher.switchIdentity(ALICE)));
		for(Insert insert : inserter.running())
			fail(insert, Kind.TRANSIENT);
		int count = insertCount();
		executor.advance(shortestRetry(1) - 1);
		assertEquals(count, insertCount());
		executor.advance(1);
		assertEquals(count + 1, insertCount());
	}

	/** The number of a dropped edition is used again: the new one is the latest. */
	@Test
	public void followUpAfterTwoFatalFailures() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		executor.advance(20 * SECOND);
		Insert followUp = inserter.last();
		assertEquals(2, followUp.edition);
		fail(followUp, Kind.FATAL);
		fail(one, Kind.FATAL);
		executor.advance(MINUTE);
		Insert two = sendAndInsert("two");
		assertEquals(1, two.edition);
		int count = insertCount();
		succeed(two);
		executor.advance(30 * SECOND);
		assertEquals(count + 1, insertCount());
		assertEquals(messages(two), messages(inserter.last()));
	}

	/** The room is joined again once the leaving edition is known to be inserted. */
	@Test
	public void joinDuringTheCheckOfTheLeavingEdition() throws IOException {
		startPresent();
		part(ROOM);
		Insert leaving = inserter.last();
		fail(failUntilComposedAgain(leaving), Kind.COLLISION);
		assertTrue(join(ROOM));
		lookup.last().callback.onFound(1);
		executor.runReady();
		fetcher.last().callback.onFetched(1, leaving.data);
		executor.runReady();
		assertEquals(2, inserter.last().edition);
		assertEquals(Presence.HERE, inserter.last().decode().getPresence());
	}

	/** The store refuses a time before 2020: the outcome is written once the clock is right. */
	@Test
	public void outcomeWhileTheClockIsWrongIsWrittenLater() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		long twentyYears = 20L * 365 * 24 * 60 * MINUTE;
		executor.moveClock(-twentyYears);
		fail(one, Kind.TRANSIENT);
		assertTrue(store.isInsertInFlight(ALICE.getID(), ROOM.toString()));
		executor.moveClock(twentyYears);
		executor.advance(MINUTE);
		assertEquals(3, insertCount());
		assertArrayEquals(one.data, inserter.last().data);
		succeed(inserter.last());
		assertEquals(1, count("published one #0"));
	}

	/** Foreign data is at edition 1, but 2 and 3 published its message by repeating it. */
	@Test
	public void messageRepeatedByALaterEditionIsNotPublishedAgainAfterACollision()
			throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		succeed(two);
		assertEquals(1, count("published one #0"));
		assertEquals(1, count("published two #1"));
		assertEquals(2, store.getLastMessages(ALICE.getID(), ROOM.toString()).size());
		fail(one, Kind.COLLISION);
		lookup.last().callback.onFound(2);
		executor.runReady();
		fetcher.last().callback.onFetched(2, two.data);
		executor.runReady();
		Insert three = sendAndInsertAfter("three", MINUTE);
		assertEquals(3, three.edition);
		assertEquals(Arrays.asList("0:one", "1:two", "2:three"), messages(three));
		succeed(three);
		assertEquals(1, count("published three #2"));
		assertEquals(1, count("published one #0"));
	}

	/** The edition which repeats the message succeeds after the collision was settled. */
	@Test
	public void messageRepeatedByARetryLeavesTheQueue() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(two, Kind.TRANSIENT);
		fail(one, Kind.COLLISION);
		lookup.last().callback.onFound(1);
		executor.runReady();
		fetcher.last().callback.onFetched(1, foreignEdition());
		executor.advance(MINUTE);
		Insert retry = inserter.last();
		assertEquals(2, retry.edition);
		assertArrayEquals(two.data, retry.data);
		succeed(retry);
		assertEquals(1, count("published one #0"));
		assertEquals(1, count("published two #1"));
		executor.advance(MINUTE);
		// Only the follow-up: the message did not get another number.
		assertEquals(3, inserter.last().edition);
		assertEquals(Arrays.asList("0:one", "1:two"), messages(inserter.last()));
	}

	/** A follow-up has no new message, but an edition of another program is not taken for it: the
	 *  message which it repeats would be lost. */
	@Test
	public void foreignEditionIsNotTakenForAFollowUp() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		executor.advance(28 * SECOND);
		Insert followUp = inserter.last();
		assertEquals(2, followUp.edition);
		fail(one, Kind.COLLISION);
		fail(followUp, Kind.COLLISION);
		for(int i = 0; i < 2; i++) {
			lookup.last().callback.onFound(2);
			executor.runReady();
			fetcher.last().callback.onFetched(2, foreignEdition(0));
			executor.runReady();
		}
		assertEquals(0, count("published one #0"));
		executor.advance(Publisher.MAX_RETRY_DELAY);
		assertEquals(3, inserter.last().edition);
		assertEquals(Arrays.asList("1:one"), messages(inserter.last()));
	}

	/** A message is not reported failed while an edition which repeats it may publish it. */
	@Test
	public void messageOfADroppedEditionWaitsForTheOneWhichRepeatsIt() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(one, Kind.FATAL);
		assertFalse(events.contains("failed one INSERT_FAILED"));
		fail(two, Kind.TRANSIENT);
		assertFalse(events.contains("failed one INSERT_FAILED"));
		executor.advance(shortestRetry(1));
		assertArrayEquals(two.data, inserter.last().data);
		succeed(inserter.last());
		assertEquals(1, count("published one #0"));
		assertFalse(events.contains("failed one INSERT_FAILED"));
	}

	@Test
	public void messageFailsOnceEveryEditionWhichHoldsItWasDropped() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		Insert two = sendAndInsert("two");
		fail(one, Kind.FATAL);
		fail(two, Kind.FATAL);
		assertEquals(1, count("failed one INSERT_FAILED"));
		assertEquals(1, count("failed two INSERT_FAILED"));
	}

	/** A message which a later edition published did not fail. */
	@Test
	public void messageRepeatedByALaterEditionDoesNotFail() throws IOException {
		startPresent();
		Insert one = sendAndInsert("one");
		succeed(sendAndInsert("two"));
		fail(one, Kind.FATAL);
		assertEquals(1, count("published one #0"));
		for(String event : events)
			assertFalse(event, event.startsWith("failed"));
	}

	/** One insert in flight alone leaves no doubt: its number is used again. */
	@Test
	public void startAfterAStopWithOneInsertNeedsNoLookup() throws IOException {
		startPresent();
		sendAndInsert("one");
		int lookups = lookup.lookups.size();
		restart(ALICE);
		assertEquals(lookups, lookup.lookups.size());
		assertEquals(1, inserter.last().edition);
	}
}
