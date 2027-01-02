/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.engine.PublisherListener.OwnPresence;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.store.PendingSwitch;
import plugins.Freechat.store.PublishedMessage;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.TransportFailure.Kind;
import plugins.Freechat.wot.OwnIdentity;

/** The switch of identity, doc/protocol.md section 7.2. */
public final class PublisherSwitchTest extends PublisherTestBase {

	@Test
	public void previousIdentityStopsAtOnceAndTheNewOneJoinsWhenTheSwitchEnds()
			throws IOException {
		startPresent();
		send(ROOM, "hello");
		PendingSwitch pending = switchTo(BOB);
		assertNotNull(pending);
		assertEquals(ManualExecutor.START + StateStore.MEMBER_EXPIRY,
			pending.getEarliestPublishTime());
		assertTrue(events.contains("failed hello IDENTITY_SWITCHED"));
		assertTrue(events.contains("hyphanet WAITING"));
		assertNull(send(ROOM, "during the switch"));
		assertFalse(call(() -> publisher.setTopic(ROOM, "topic")));
		assertEquals(OwnPresence.WAITING, call(() -> publisher.getOwnPresence(ROOM)));
		// Neither the message nor the presence edition of ALICE, and no leaving.
		executor.advance(StateStore.MEMBER_EXPIRY - 1);
		assertEquals(1, insertCount());
		assertTrue(lookup.lookups.isEmpty());
		// BOB never published in the room: its counters are checked first.
		executor.advance(1);
		assertEquals(BOB.getRequestURI(), lookup.last().requestURI);
		lookup.last().callback.onNoneFound();
		executor.runReady();
		assertEquals(2, insertCount());
		Insert join = inserter.last();
		assertEquals(BOB.getInsertURI(), join.insertURI);
		assertEquals(0, join.edition);
		assertTrue(join.presenceEdition);
		assertEquals(Presence.HERE, join.decode().getPresence());
		assertEquals(1, send(ROOM, "hello again").size());
	}

	@Test
	public void insertInFlightOfThePreviousIdentityFinishesAndDelaysTheSwitch()
			throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert inFlight = inserter.last();
		switchTo(BOB);
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		executor.advance(30 * MINUTE);
		assertNull(store.getPublishingIdentity());
		assertEquals(2, insertCount());
		succeed(inFlight);
		assertTrue(events.contains("published hello #0"));
		assertEquals(Collections.singletonList(new PublishedMessage(0,
			ManualExecutor.START, "hello", false)),
			store.getLastMessages(ALICE.getID(), ROOM.toString()));
		// No follow-up of ALICE; BOB joins 25 min after the end of the insert.
		executor.advance(StateStore.MEMBER_EXPIRY - 1);
		assertEquals(2, insertCount());
		executor.advance(1);
		assertEquals(3, insertCount());
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	@Test
	public void failedInsertOfThePreviousIdentityIsNotRetried() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert inFlight = inserter.last();
		switchTo(BOB);
		fail(inFlight, Kind.TRANSIENT);
		// The failed insert may have reached the network.
		assertTrue(events.contains("failed hello PUBLICATION_UNCERTAIN"));
		executor.advance(20 * MINUTE);
		assertEquals(2, insertCount());
	}

	@Test
	public void switchBeforeAnyInsertIsImmediateButWaitsForTheStartupDelay()
			throws IOException {
		random.fraction = 1;
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		start(ALICE);
		assertNull(switchTo(BOB));
		assertEquals(BOB.getID(), store.getPublishingIdentity());
		executor.advance(5 * MINUTE - 1);
		assertEquals(0, insertCount());
		executor.advance(1);
		assertEquals(1, insertCount());
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	/** The date hints of the previous identity would still be published during the switch. */
	@Test
	public void switchCancelsTheDateHintsOfThePreviousIdentity() throws IOException {
		startPresent();
		part(ROOM);
		assertTrue(inserter.dateHintsCancelled.isEmpty());
		switchTo(BOB);
		assertEquals(Collections.singletonList(ALICE.getInsertURI()),
			inserter.dateHintsCancelled);
	}

	@Test
	public void switchingBackCancelsTheSwitch() throws IOException {
		startPresent();
		assertNotNull(switchTo(BOB));
		assertNull(switchTo(ALICE));
		assertEquals(2, insertCount());
		Insert join = inserter.last();
		assertEquals(ALICE.getInsertURI(), join.insertURI);
		assertEquals(1, join.edition);
	}

	@Test
	public void startDuringAPendingSwitchWaitsForIt() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		long edition = store.beginInsert(ALICE.getID(), ROOM.toString(),
			StateStore.NEW_EDITION, ManualExecutor.START);
		store.recordEditionInserted(ALICE.getID(), ROOM.toString(), edition,
			ManualExecutor.START, Collections.<PublishedMessage>emptyList());
		store.switchIdentity(BOB.getID(), random);
		start(BOB);
		executor.advance(StateStore.MEMBER_EXPIRY - 1);
		assertEquals(0, insertCount());
		executor.advance(1);
		assertEquals(1, insertCount());
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	@Test(expected = IllegalArgumentException.class)
	public void startRefusesAnotherIdentityThanTheStore() throws Throwable {
		useIdentity(ALICE);
		try {
			start(BOB);
		} catch(RuntimeException e) {
			throw e.getCause() != null ? e.getCause() : e;
		}
	}

	@Test
	public void switchingBackTakesOverTheInsertInFlight() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert inFlight = inserter.last();
		assertNotNull(switchTo(BOB));
		assertNull(switchTo(ALICE));
		executor.advance(Publisher.MAX_RETRY_DELAY);
		assertEquals(2, insertCount());
		assertEquals(0, executor.pendingCount());
		succeed(inFlight);
		assertTrue(events.contains("published hello #0"));
		executor.advance(20 * SECOND);
		assertEquals(3, insertCount());
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
		assertEquals(2, inserter.last().edition);
	}

	@Test
	public void previousIdentityIsNeverInSeen() throws IOException {
		String other = identity(100).getID();
		startPresent();
		switchTo(BOB);
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		present.put(ROOM, Arrays.asList(ALICE.getID(), other));
		executor.advance(StateStore.MEMBER_EXPIRY);
		assertNull(store.getPendingSwitch());
		Insert join = inserter.last();
		assertEquals(BOB.getInsertURI(), join.insertURI);
		assertEquals(Arrays.asList(other), join.decode().getSeen());
		// Even once the store forgot the switch.
		succeed(join);
		executor.advance(Publisher.MAX_PRESENCE_INTERVAL);
		assertEquals(Arrays.asList(other), inserter.last().decode().getSeen());
	}

	@Test
	public void waitingIsReportedOnce() throws IOException {
		startPresent();
		switchTo(BOB);
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		executor.advance(StateStore.MEMBER_EXPIRY);
		succeed(inserter.last());
		assertEquals(Arrays.asList("hyphanet WAITING", "hyphanet PRESENT"), events);
	}

	private PendingSwitch switchTo(final OwnIdentity identity) {
		return call(() -> publisher.switchIdentity(identity));
	}
}
