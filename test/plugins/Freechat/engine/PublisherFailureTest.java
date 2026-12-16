/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionFetcher.Fetch;
import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.engine.FakeLatestEditionLookup.Lookup;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.transport.TransportFailure.Kind;

/** The failures of inserts, and the check of the counters before the first insert. */
public final class PublisherFailureTest extends PublisherTestBase {

	@Test
	public void transientFailureRetriesTheSameBytesWithGrowingDelays() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert first = inserter.last();
		fail(first, Kind.TRANSIENT);
		send(ROOM, "meanwhile");
		executor.advance(shortestRetry(1) - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
		Insert second = inserter.last();
		assertEquals(first.edition, second.edition);
		assertArrayEquals(first.data, second.data);
		fail(second, Kind.TRANSIENT);
		executor.advance(shortestRetry(2) - 1);
		assertEquals(3, insertCount());
		executor.advance(1);
		assertEquals(4, insertCount());
		assertArrayEquals(first.data, inserter.last().data);
		succeed(inserter.last());
		// What was sent meanwhile goes into the next edition, at once.
		assertEquals(5, insertCount());
		assertEquals(first.edition + 1, inserter.last().edition);
		assertEquals(Arrays.asList("0:hello", "1:meanwhile"), messages(inserter.last()));
		assertFalse(events.contains("failed hello INSERT_FAILED"));
	}

	@Test
	public void retryDelayIsCapped() {
		assertEquals(Publisher.FIRST_RETRY_DELAY, Publisher.baseRetryDelay(1));
		assertEquals(4 * Publisher.FIRST_RETRY_DELAY, Publisher.baseRetryDelay(3));
		assertEquals(Publisher.MAX_RETRY_DELAY, Publisher.baseRetryDelay(100));
	}

	@Test
	public void fatalFailureDropsTheMessagesAndWaits() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		fail(inserter.last(), Kind.FATAL);
		assertTrue(events.contains("failed hello INSERT_FAILED"));
		send(ROOM, "next");
		executor.advance(shortestRetry(1) - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
		// The number of the dropped message is not reused, and the edition number is.
		assertEquals(Arrays.asList("1:next"), messages(inserter.last()));
		assertEquals(1, inserter.last().edition);
	}

	@Test
	public void insertRefusedByTheTransportIsFatal() throws IOException {
		startPresent();
		send(ROOM, "hello");
		inserter.refusal = new IllegalStateException("terminated");
		executor.advance(2 * SECOND);
		assertTrue(events.contains("failed hello INSERT_FAILED"));
		assertFalse(store.isInsertInFlight(ALICE.getID(), "hyphanet"));
	}

	@Test
	public void collisionChecksTheCountersAndRenumbersTheMessages() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert collided = inserter.last();
		assertEquals(1, collided.edition);
		fail(collided, Kind.COLLISION);
		Lookup lookUp = lookup.last();
		assertEquals(ALICE.getRequestURI(), lookUp.requestURI);
		// From the edition which collided: its highest message number counts too.
		assertEquals(1, lookUp.fromEdition);
		lookUp.callback.onFound(3);
		executor.runReady();
		Fetch fetch = fetcher.last();
		assertEquals(3, fetch.edition);
		fetch.callback.onFetched(3, ownEdition(4, 5));
		executor.runReady();
		assertEquals(3, insertCount());
		Insert next = inserter.last();
		assertEquals(4, next.edition);
		assertEquals(Arrays.asList("6:hello"), messages(next));
		succeed(next);
		assertTrue(events.contains("published hello #6"));
	}

	@Test
	public void firstInsertInARoomWaitsForTheCounterCheck() throws IOException {
		useIdentity(ALICE);
		store.joinRoom(ROOM.toString());
		start(ALICE);
		assertEquals(0, insertCount());
		Lookup lookUp = lookup.last();
		assertEquals(ALICE.getRequestURI(), lookUp.requestURI);
		assertEquals("hyphanet", lookUp.room);
		assertEquals(0, lookUp.fromEdition);
		assertEquals(Publisher.LOOKUP_TIMEOUT, lookUp.timeoutMillis);
		// A message sent meanwhile gets its number after the check.
		send(ROOM, "hello");
		executor.advance(MINUTE);
		assertEquals(0, insertCount());
		lookUp.callback.onFound(4);
		executor.runReady();
		fetcher.last().callback.onFetched(4, ownEdition(6, 7));
		executor.runReady();
		assertTrue(store.hasPublicationRecord(ALICE.getID(), "hyphanet"));
		assertEquals(1, insertCount());
		assertEquals(5, inserter.last().edition);
		assertEquals(Arrays.asList("8:hello"), messages(inserter.last()));
	}

	@Test
	public void noEditionFoundStartsFromZero() throws IOException {
		useIdentity(ALICE);
		store.joinRoom(ROOM.toString());
		start(ALICE);
		lookup.last().callback.onNoneFound();
		executor.runReady();
		assertTrue(store.hasPublicationRecord(ALICE.getID(), "hyphanet"));
		assertEquals(0, inserter.last().edition);
		assertTrue(fetcher.fetches.isEmpty());
	}

	@Test
	public void failedCounterCheckIsRetried() throws IOException {
		useIdentity(ALICE);
		store.joinRoom(ROOM.toString());
		start(ALICE);
		lookup.last().callback.onFailed(new TransportFailure(Kind.TRANSIENT, "test"));
		executor.advance(shortestRetry(1) - 1);
		assertEquals(1, lookup.lookups.size());
		executor.advance(1);
		assertEquals(2, lookup.lookups.size());
		lookup.last().callback.onTimedOut(-1);
		executor.advance(2 * Publisher.FIRST_RETRY_DELAY);
		assertEquals(3, lookup.lookups.size());
		lookup.last().callback.onFound(2);
		executor.runReady();
		fetcher.last().callback.onNotFound(2);
		executor.advance(4 * Publisher.FIRST_RETRY_DELAY);
		assertEquals(4, lookup.lookups.size());
		assertEquals(0, insertCount());
		lookup.last().callback.onNoneFound();
		executor.runReady();
		assertEquals(1, insertCount());
	}

	@Test
	public void invalidOwnEditionRaisesOnlyTheEdition() throws IOException {
		useIdentity(ALICE);
		store.joinRoom(ROOM.toString());
		start(ALICE);
		lookup.last().callback.onFound(2);
		executor.runReady();
		fetcher.last().callback.onFetched(2, "garbage".getBytes(StandardCharsets.UTF_8));
		executor.runReady();
		assertEquals(3, inserter.last().edition);
		assertEquals(0, store.getNextMessageNumber(ALICE.getID(), "hyphanet"));
	}

	@Test
	public void storeRefusingTheInsertIsRetriedLater() throws IOException {
		startPresent();
		// An insert recorded in flight behind the publisher's back makes beginInsert() fail.
		store.beginInsert(ALICE.getID(), "hyphanet", executor.currentTimeMillis());
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		assertEquals(1, insertCount());
		store.recordInsertFailed(ALICE.getID(), "hyphanet", executor.currentTimeMillis());
		executor.advance(Publisher.FIRST_RETRY_DELAY);
		assertEquals(2, insertCount());
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
	}

	/** An edition of ALICE in ROOM with the given message numbers. */
	private static byte[] ownEdition(long... numbers) {
		Message[] messages = new Message[numbers.length];
		for(int i = 0; i < numbers.length; i++)
			messages[i] = new Message(numbers[i], START_SECONDS, "old", false);
		return EditionEncoder.encode(new Edition(ROOM, START_SECONDS, Presence.HERE, null,
			Arrays.asList(messages), Collections.<String>emptyList()));
	}
}
