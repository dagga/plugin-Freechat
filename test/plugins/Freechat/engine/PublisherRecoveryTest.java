/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.engine.FakeLatestEditionLookup.Lookup;
import plugins.Freechat.protocol.Edition;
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
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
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
			assertEquals(Arrays.asList("0:hello"), messages(retry));
			// Not 20 min old yet: the message keeps its time.
			assertEquals(START_SECONDS, edition.getMessages().get(0).getTime());
			break;
		}
	}

	@Test
	public void messageDelayedMoreThanTwentyMinutesGetsTheTimeOfItsEdition()
			throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		fail(inserter.last(), Kind.TRANSIENT);
		Insert retry;
		while(true) {
			retry = nextInsert();
			if(retry.decode().getTime() * 1000 > ManualExecutor.START + Publisher.MAX_MESSAGE_DELAY)
				break;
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
