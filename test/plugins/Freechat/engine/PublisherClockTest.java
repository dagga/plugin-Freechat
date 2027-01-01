/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.store.PendingSwitch;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.wot.OwnIdentity;

/**
 * The {@link Publisher} when the clock of the computer is wrong and then set, for example by NTP
 * after the start of the node: neither the delays of the editions nor the time which separates
 * two identities (doc/protocol.md section 7.2) may follow it.
 */
public final class PublisherClockTest extends PublisherTestBase {

	private static final long HOUR = 60 * MINUTE;
	private static final OwnIdentity CAROL = identity(3);

	@Test
	public void presenceEditionComesInTimeAfterTheClockMovedBack() throws IOException {
		startPresent();
		executor.moveClock(-2 * HOUR);
		executor.advance(9 * MINUTE - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		assertEquals(2, insertCount());
		assertTrue(inserter.last().presenceEdition);
		assertEquals(START_SECONDS - 2 * 3600 + 9 * 60, inserter.last().decode().getTime());
	}

	@Test
	public void messageAndFollowUpComeInTimeAfterTheClockMovedBack() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.moveClock(-2 * HOUR);
		executor.advance(2 * SECOND);
		assertEquals(2, insertCount());
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
		succeed(inserter.last());
		executor.moveClock(-2 * HOUR);
		executor.advance(20 * SECOND);
		assertEquals(3, insertCount());
		assertEquals(Arrays.asList("0:hello"), messages(inserter.last()));
	}

	@Test
	public void messageKeepsItsDelayAfterTheClockMovedForward() throws IOException {
		startPresent();
		send(ROOM, "one");
		executor.advance(SECOND);
		executor.moveClock(HOUR);
		send(ROOM, "two");
		executor.advance(SECOND - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		assertEquals(Arrays.asList("0:one", "1:two"), messages(inserter.last()));
	}

	/** A computer without a battery for its clock starts in 1970. */
	@Test
	public void roomIsJoinedOnceTheClockIsSet() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		executor.moveClock(-ManualExecutor.START);
		start(ALICE);
		executor.advance(MINUTE);
		assertEquals(0, insertCount());
		executor.moveClock(ManualExecutor.START);
		executor.advance(Publisher.MAX_RETRY_DELAY);
		assertEquals(1, insertCount());
		assertTrue(inserter.last().decode().getTime() > START_SECONDS);
	}

	@Test
	public void switchDoesNotCompleteEarlyIfTheClockMovedForward() throws IOException {
		startPresent();
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		executor.advance(MINUTE);
		executor.moveClock(HOUR);
		// By the clock, ALICE published nothing for an hour.
		assertNotNull(switchTo(BOB));
		executor.advance(StateStore.MEMBER_EXPIRY - MINUTE - 1);
		assertEquals(1, insertCount());
		assertNull(store.getPublishingIdentity());
		executor.advance(1);
		assertEquals(2, insertCount());
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	@Test
	public void changeOfTargetDoesNotCompleteTheSwitchIfTheClockMovedForward()
			throws IOException {
		startPresent();
		store.raiseCounters(CAROL.getID(), ROOM.toString(), 0, 0);
		assertNotNull(switchTo(BOB));
		executor.moveClock(HOUR);
		assertNotNull(switchTo(CAROL));
		executor.advance(StateStore.MEMBER_EXPIRY - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		assertEquals(CAROL.getInsertURI(), inserter.last().insertURI);
	}

	@Test
	public void switchEndsWithinThirtyMinutesIfTheClockMovedBack() throws IOException {
		startPresent();
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		executor.moveClock(-3 * HOUR);
		assertNotNull(switchTo(BOB));
		executor.advance(StateStore.MEMBER_EXPIRY - 1);
		assertEquals(1, insertCount());
		executor.advance(StateStore.MAX_SWITCH_DELAY + 1);
		assertEquals(BOB.getID(), store.getPublishingIdentity());
		assertEquals(2, insertCount());
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	@Test
	public void switchEndsAfterARestartIfTheClockMovedBack() throws IOException {
		startPresent();
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		assertNotNull(switchTo(BOB));
		executor.moveClock(-3 * HOUR);
		restart(BOB);
		executor.advance(StateStore.MEMBER_EXPIRY + StateStore.MAX_SWITCH_DELAY - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		assertEquals(BOB.getInsertURI(), inserter.last().insertURI);
	}

	private PendingSwitch switchTo(final OwnIdentity identity) {
		return call(() -> publisher.switchIdentity(identity));
	}
}
