/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.engine.FakeLatestEditionLookup.Lookup;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.TransportFailure.Kind;

/** Recovery from failures of the store, stale retries, collisions and slow lookups. */
public final class PublisherRecoveryTest extends PublisherTestBase {

	@Test
	public void outcomeWhichTheStoreFailedToWriteIsWrittenBeforeTheNextInsert()
			throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert inserted = inserter.last();
		setStoreWritable(false);
		succeed(inserted);
		assertTrue(events.contains("published hello #0"));
		assertTrue(store.isInsertInFlight(ALICE.getID(), "hyphanet"));
		// The follow-up waits for the write, with growing delays.
		executor.advance(20 * SECOND);
		assertEquals(2, insertCount());
		executor.advance(shortestRetry(1));
		assertEquals(2, insertCount());
		setStoreWritable(true);
		executor.advance(shortestRetry(2) - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
		// Edition 1 is recorded: the follow-up is edition 2.
		assertEquals(2, inserter.last().edition);
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
	}

	@Test
	public void failedOutcomeWhichTheStoreFailedToWriteIsWrittenAgain() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		setStoreWritable(false);
		fail(inserter.last(), Kind.TRANSIENT);
		setStoreWritable(true);
		executor.advance(shortestRetry(1));
		assertEquals(3, insertCount());
		assertEquals(1, inserter.last().edition);
	}

	@Test
	public void numberingWhichTheStoreFailedToWriteIsRetried() throws IOException {
		startPresent();
		setStoreWritable(false);
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		assertEquals(1, insertCount());
		executor.advance(shortestRetry(1));
		assertEquals(1, insertCount());
		setStoreWritable(true);
		executor.advance(shortestRetry(2));
		assertEquals(2, insertCount());
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
	}

	@Test
	public void switchWaitsForTheOutcomeWhichTheStoreFailedToWrite() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert inFlight = inserter.last();
		call(() -> publisher.switchIdentity(BOB));
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		setStoreWritable(false);
		succeed(inFlight);
		executor.advance(StateStore.MEMBER_EXPIRY + 5 * MINUTE);
		assertNull(store.getPublishingIdentity());
		assertEquals(2, insertCount());
		setStoreWritable(true);
		executor.advance(Publisher.MAX_RETRY_DELAY * 2);
		assertEquals(BOB.getID(), store.getPublishingIdentity());
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	@Test
	public void staleRetryIsComposedAgainWithAFreshTime() throws IOException {
		startPresent();
		// A presence edition: one with a message is composed again earlier, see below.
		executor.advance(9 * MINUTE);
		Insert first = inserter.last();
		long composed = executor.currentTimeMillis();
		fail(first, Kind.TRANSIENT);
		while(true) {
			Insert retry = nextInsert();
			if(executor.currentTimeMillis() - composed < Publisher.MAX_UNCHANGED_RETRY_AGE) {
				assertArrayEquals(first.data, retry.data);
				fail(retry, Kind.TRANSIENT);
				continue;
			}
			assertEquals(first.edition, retry.edition);
			Edition edition = retry.decode();
			assertEquals(executor.currentTimeMillis() / 60000 * 60, edition.getTime());
			break;
		}
	}

	@Test
	public void messageDelayedMoreThanFiveMinutesGetsTheTimeOfItsEdition()
			throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert first = inserter.last();
		fail(first, Kind.TRANSIENT);
		Insert retry;
		while(true) {
			retry = nextInsert();
			if(executor.currentTimeMillis() - ManualExecutor.START > Publisher.MAX_MESSAGE_DELAY)
				break;
			assertArrayEquals(first.data, retry.data);
			fail(retry, Kind.TRANSIENT);
		}
		Edition edition = retry.decode();
		long editionTime = edition.getTime();
		assertTrue(editionTime >= START_SECONDS + Publisher.MAX_MESSAGE_DELAY / 1000);
		assertEquals(editionTime, edition.getMessages().get(0).getTime());
		succeed(retry);
		assertEquals(Long.valueOf(editionTime * 1000),
			publishedTimes.get(publishedTimes.size() - 1));
		assertEquals(editionTime / 60,
			store.getLastMessages(ALICE.getID(), "hyphanet").get(0).getTime() / 60000);
	}

	@Test
	public void collisionWithAnEarlierAttemptRecordsItAsInserted() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert first = inserter.last();
		// It reached the network although the transport reported a failure.
		fail(first, Kind.TRANSIENT);
		Insert retry;
		do {
			retry = nextInsert();
			if(Arrays.equals(first.data, retry.data))
				fail(retry, Kind.TRANSIENT);
		} while(Arrays.equals(first.data, retry.data));
		fail(retry, Kind.COLLISION);
		Lookup lookUp = lookup.last();
		assertEquals(first.edition, lookUp.fromEdition);
		lookUp.callback.onFound(first.edition);
		executor.runReady();
		fetcher.last().callback.onFetched(first.edition, first.data);
		executor.runReady();
		assertTrue(events.contains("published hello #0"));
		assertEquals(Long.valueOf(ManualExecutor.START), publishedTimes.get(0));
		assertEquals(first.edition + 1, store.getNextEdition(ALICE.getID(), "hyphanet"));
		assertEquals(1, store.getNextMessageNumber(ALICE.getID(), "hyphanet"));
		// The follow-up comes as after any edition with messages.
		executor.advance(20 * SECOND);
		assertEquals(first.edition + 1, inserter.last().edition);
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
	}

	/** The readers hide a message more than 25 min old: it gets a fresh time as soon as it is
	 *  5 min late, even if its edition was composed less than 10 min before. */
	@Test
	public void lateMessageGetsAFreshTimeEvenIfItsEditionIsRecent() throws IOException {
		startPresent();
		random.fraction = 1;
		send(ROOM, "hello");
		executor.advance(8 * SECOND);
		fail(inserter.last(), Kind.TRANSIENT);
		while(true) {
			Insert retry = nextInsert();
			long age = executor.currentTimeMillis() - ManualExecutor.START;
			long expected = age > Publisher.MAX_MESSAGE_DELAY
				? executor.currentTimeMillis() / 60000 * 60 : START_SECONDS;
			assertEquals(expected, retry.decode().getMessages().get(0).getTime());
			if(age > Publisher.MAX_MESSAGE_DELAY)
				break;
			fail(retry, Kind.TRANSIENT);
		}
	}

	/** A topic set while a presence edition is retried is an edition of the user's: it has its
	 *  own delay, and no date hint may follow it. */
	@Test
	public void topicSetWhileAPresenceEditionIsRetriedKeepsItsDelay() throws IOException {
		startPresent();
		executor.advance(9 * MINUTE);
		fail(inserter.last(), Kind.TRANSIENT);
		long composed = executor.currentTimeMillis();
		int failures = 1;
		long next = shortestRetry(1);
		while(executor.currentTimeMillis() + next - composed < Publisher.MAX_UNCHANGED_RETRY_AGE) {
			executor.advance(next);
			fail(inserter.last(), Kind.TRANSIENT);
			next = shortestRetry(++failures);
		}
		int count = insertCount();
		executor.advance(next - 1);
		assertEquals(count, insertCount());
		assertTrue(call(() -> publisher.setTopic(ROOM, "news")));
		executor.advance(2 * SECOND - 1);
		assertEquals(count, insertCount());
		executor.advance(1);
		assertEquals(count + 1, insertCount());
		assertEquals("news", inserter.last().decode().getTopic().getText());
		assertFalse(inserter.last().presenceEdition);
		succeed(inserter.last());
		// Nothing is left to publish until the next presence edition.
		executor.advance(9 * MINUTE - 1);
		assertEquals(count + 1, insertCount());
	}

	/** The node crashed after an insert and came back much later: the edition which it finds
	 *  there does not make the member present again. */
	@Test
	public void collisionWithAnEditionFromBeforeACrashJoinsAgain() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		assertEquals(0, inserter.last().edition);
		fail(inserter.last(), Kind.COLLISION);
		lookup.last().callback.onFound(0);
		executor.runReady();
		fetcher.last().callback.onFetched(0, EditionEncoder.encode(new Edition(ROOM,
			START_SECONDS - 3600, Presence.HERE, null, Collections.<Message>emptyList(),
			Collections.<String>emptyList())));
		executor.runReady();
		assertFalse(events.contains("hyphanet PRESENT"));
		assertEquals(2, insertCount());
		assertEquals(1, inserter.last().edition);
		assertEquals(START_SECONDS, inserter.last().decode().getTime());
		succeed(inserter.last());
		assertTrue(events.contains("hyphanet PRESENT"));
	}

	/** An earlier attempt reached the network with the message, before the topic was set: the
	 *  topic is published at once, and the message is not published twice. */
	@Test
	public void collisionWithAnEditionWithoutTheTopicPublishesItAgain() throws IOException {
		startPresent();
		send(ROOM, "hello");
		assertTrue(call(() -> publisher.setTopic(ROOM, "news")));
		executor.advance(2 * SECOND);
		fail(inserter.last(), Kind.COLLISION);
		lookup.last().callback.onFound(1);
		executor.runReady();
		fetcher.last().callback.onFetched(1, EditionEncoder.encode(new Edition(ROOM,
			START_SECONDS, Presence.HERE, null,
			Collections.singletonList(new Message(0, START_SECONDS, "hello", false)),
			Collections.<String>emptyList())));
		executor.runReady();
		assertTrue(events.contains("published hello #0"));
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
		assertEquals(3, insertCount());
		assertEquals(2, inserter.last().edition);
		assertEquals("news", inserter.last().decode().getTopic().getText());
	}

	@Test
	public void repeatedCollisionsWait() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		fail(inserter.last(), Kind.COLLISION);
		lookup.last().callback.onNoneFound();
		executor.runReady();
		// The first collision goes on at once, with a new number.
		assertEquals(3, insertCount());
		assertEquals(2, inserter.last().edition);
		assertEquals(Arrays.asList("1:hello"), messages(inserter.last()));
		fail(inserter.last(), Kind.COLLISION);
		assertEquals(2, lookup.last().fromEdition);
		lookup.last().callback.onNoneFound();
		executor.runReady();
		assertEquals(3, insertCount());
		executor.advance(shortestRetry(1) - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertEquals(3, inserter.last().edition);
	}

	@Test
	public void lookupWhichTimedOutGoesOnFromWhatItFound() throws IOException {
		useIdentity(ALICE);
		store.joinRoom(ROOM.toString());
		start(ALICE);
		assertEquals(Publisher.LOOKUP_TIMEOUT, lookup.last().timeoutMillis);
		lookup.last().callback.onTimedOut(7);
		executor.runReady();
		assertEquals(2, lookup.lookups.size());
		assertEquals(8, lookup.last().fromEdition);
		lookup.last().callback.onNoneFound();
		executor.runReady();
		assertEquals(7, fetcher.last().edition);
		fetcher.last().callback.onNotFound(7);
		executor.advance(shortestRetry(1));
		assertEquals(8, lookup.last().fromEdition);
		lookup.last().callback.onNoneFound();
		executor.runReady();
		fetcher.last().callback.onFetched(7, "garbage".getBytes());
		executor.runReady();
		assertEquals(8, inserter.last().edition);
	}

	/** Moves the clock until the next insert starts. */
	private Insert nextInsert() {
		int count = insertCount();
		while(insertCount() == count)
			executor.advance(SECOND);
		return inserter.last();
	}
}
