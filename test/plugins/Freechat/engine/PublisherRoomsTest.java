/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.engine.PublisherListener.OwnPresence;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.Presence;

/** Joining, leaving, the topic, the Seen entries and the termination. */
public final class PublisherRoomsTest extends PublisherTestBase {

	@Test
	public void joinPublishesAtOnce() throws IOException {
		startPresent();
		store.raiseCounters(ALICE.getID(), OTHER_ROOM.toString(), 0, 0);
		assertTrue(join(OTHER_ROOM));
		assertFalse(join(OTHER_ROOM));
		assertEquals(2, insertCount());
		Insert join = inserter.last();
		assertEquals(OTHER_ROOM.toString(), join.room);
		assertTrue(join.presenceEdition);
		assertEquals(Arrays.asList("freechat-dev WAITING"), events);
		succeed(join);
		assertEquals(OwnPresence.PRESENT, call(() -> publisher.getOwnPresence(OTHER_ROOM)));
	}

	@Test
	public void partPublishesLeavingWithTheQueuedMessages() throws IOException {
		startPresent();
		send(ROOM, "bye");
		assertTrue(part(ROOM));
		assertFalse(part(ROOM));
		assertEquals(2, insertCount());
		Insert leaving = inserter.last();
		assertFalse(leaving.presenceEdition);
		assertEquals(Presence.LEAVING, leaving.decode().getPresence());
		assertEquals(Arrays.asList("0:bye"), messages(leaving));
		assertNull(send(ROOM, "too late"));
		succeed(leaving);
		assertEquals(Arrays.asList("queued bye", "published bye #0", "hyphanet ABSENT"),
			events);
		assertFalse(store.getRooms().contains("hyphanet"));
		executor.advance(60 * MINUTE);
		assertEquals(2, insertCount());
		assertEquals(0, executor.pendingCount());
	}

	@Test
	public void partWaitsForTheInsertInFlight() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert message = inserter.last();
		part(ROOM);
		assertEquals(2, insertCount());
		succeed(message);
		assertEquals(3, insertCount());
		assertEquals(Presence.LEAVING, inserter.last().decode().getPresence());
	}

	@Test
	public void partDuringTheStartupDelayPublishesNothing() throws IOException {
		random.fraction = 1;
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		send(ROOM, "early");
		events.clear();
		assertTrue(part(ROOM));
		assertEquals(Arrays.asList("failed early ROOM_LEFT", "hyphanet ABSENT"), events);
		executor.advance(60 * MINUTE);
		assertEquals(0, insertCount());
	}

	@Test
	public void joinAgainBeforeTheLeavingEditionCancelsIt() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert message = inserter.last();
		part(ROOM);
		join(ROOM);
		succeed(message);
		// No leaving edition: the follow-up comes as usual.
		executor.advance(20 * SECOND);
		assertEquals(3, insertCount());
		assertEquals(Presence.HERE, inserter.last().decode().getPresence());
	}

	@Test
	public void joinAgainDuringTheLeavingInsertJoinsAfterIt() throws IOException {
		startPresent();
		part(ROOM);
		Insert leaving = inserter.last();
		assertEquals(Presence.LEAVING, leaving.decode().getPresence());
		assertTrue(join(ROOM));
		succeed(leaving);
		assertEquals(Arrays.asList("hyphanet ABSENT", "hyphanet WAITING"), events);
		assertEquals(3, insertCount());
		Insert join = inserter.last();
		assertEquals(Presence.HERE, join.decode().getPresence());
		assertTrue(join.presenceEdition);
		assertEquals(2, join.edition);
	}

	@Test
	public void topicIsInsertedLikeAMessageThenRepeated() throws IOException {
		startPresent();
		executor.advance(MINUTE + 10 * SECOND);
		assertTrue(call(() -> publisher.setTopic(ROOM, "\u0002news")));
		executor.advance(2 * SECOND - 1);
		assertEquals(1, insertCount());
		executor.advance(1);
		Insert topic = inserter.last();
		assertFalse(topic.presenceEdition);
		Edition edition = topic.decode();
		assertEquals("news", edition.getTopic().getText());
		assertEquals(START_SECONDS + 60, edition.getTopic().getTime());
		succeed(topic);
		// No follow-up: the edition had no message. The presence repeats the topic.
		executor.advance(9 * MINUTE);
		assertEquals(3, insertCount());
		assertTrue(inserter.last().presenceEdition);
		assertEquals("news", inserter.last().decode().getTopic().getText());
	}

	@Test
	public void topicIsShortened() throws IOException {
		startPresent();
		char[] text = new char[300];
		Arrays.fill(text, 't');
		call(() -> publisher.setTopic(ROOM, new String(text)));
		executor.advance(2 * SECOND);
		assertEquals(200, inserter.last().decode().getTopic().getText().length());
	}

	@Test
	public void seenListsTheNewArrivalsFirstThenTheOthersInTurn() throws IOException {
		List<String> ids = new ArrayList<String>();
		for(int i = 0; i < 10; i++)
			ids.add(identity(100 + i).getID());
		List<String> source = new ArrayList<String>(ids);
		source.add(1, ALICE.getID()); // The own identity is never listed.
		source.add(2, "invalid");
		present.put(ROOM, source);
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		assertEquals(ids.subList(0, 8), inserter.last().decode().getSeen());
		succeed(inserter.last());
		executor.advance(9 * MINUTE);
		// The two never listed first, then the least recently listed.
		List<String> expected = new ArrayList<String>(ids.subList(8, 10));
		expected.addAll(ids.subList(0, 6));
		assertEquals(expected, inserter.last().decode().getSeen());
		succeed(inserter.last());
		// A newcomer comes first.
		String newcomer = identity(200).getID();
		source.add(0, newcomer);
		executor.advance(9 * MINUTE);
		List<String> seen = inserter.last().decode().getSeen();
		assertEquals(newcomer, seen.get(0));
		assertEquals(ids.get(6), seen.get(1));
		assertEquals(ids.get(7), seen.get(2));
	}

	@Test
	public void terminateCancelsEverythingAndPublishesNothing() throws IOException {
		startPresent();
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert inFlight = inserter.last();
		send(ROOM, "queued");
		events.clear();
		call(() -> publisher.join(OTHER_ROOM));
		terminate();
		assertTrue(inFlight.cancelled);
		assertTrue(lookup.last().cancelled);
		assertFalse(store.isInsertInFlight(ALICE.getID(), "hyphanet"));
		assertEquals(0, executor.pendingCount());
		executor.advance(60 * MINUTE);
		assertEquals(2, insertCount());
		assertNull(send(ROOM, "after"));
		assertFalse(part(ROOM));
		assertTrue(store.getRooms().contains("hyphanet"));
	}

	@Test
	public void terminateCancelsTheCounterCheck() throws IOException {
		useIdentity(ALICE);
		store.joinRoom(ROOM.toString());
		start(ALICE);
		assertFalse(lookup.last().cancelled);
		terminate();
		assertTrue(lookup.last().cancelled);
		lookup.last().callback.onNoneFound();
		executor.advance(60 * MINUTE);
		assertEquals(0, insertCount());
	}

	@Test(expected = IllegalStateException.class)
	public void refusesCallsFromOutsideTheEngineThread() {
		publisher.start(null);
	}

	@Test
	public void fatalFailureOfTheLeavingEditionStillEndsTheRoom() throws IOException {
		startPresent();
		part(ROOM);
		fail(inserter.last(), plugins.Freechat.transport.TransportFailure.Kind.FATAL);
		assertEquals(Arrays.asList("hyphanet ABSENT"), events);
		executor.advance(60 * MINUTE);
		assertEquals(2, insertCount());
	}

	@Test
	public void messagesWhichDoNotFitInTheLeavingEditionArePublishedBeforeIt()
			throws IOException {
		startPresent();
		char[] text = new char[1000];
		Arrays.fill(text, 'a');
		send(ROOM, new String(text));
		part(ROOM);
		Insert first = inserter.last();
		assertEquals(Presence.HERE, first.decode().getPresence());
		assertEquals(2, first.decode().getMessages().size());
		succeed(first);
		Insert leaving = inserter.last();
		assertEquals(Presence.LEAVING, leaving.decode().getPresence());
		List<String> texts = messages(leaving);
		assertTrue(texts.get(texts.size() - 1).startsWith("2:aaaa"));
	}

	@Test
	public void seenRotationAdvancesOnlyWhenTheInsertSucceeds() throws IOException {
		List<String> ids = new ArrayList<String>();
		for(int i = 0; i < 10; i++)
			ids.add(identity(100 + i).getID());
		present.put(ROOM, ids);
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		assertEquals(ids.subList(0, 8), inserter.last().decode().getSeen());
		fail(inserter.last(), plugins.Freechat.transport.TransportFailure.Kind.FATAL);
		executor.advance(Publisher.MAX_RETRY_DELAY);
		assertEquals(2, insertCount());
		assertEquals(ids.subList(0, 8), inserter.last().decode().getSeen());
	}

	@Test
	public void seenNeverListsAnOwnIdentity() throws IOException {
		String carol = identity(3).getID();
		String other = identity(100).getID();
		present.put(ROOM, Arrays.asList(carol, ALICE.getID(), BOB.getID(), other));
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		call(() -> {
			publisher.addOwnIdentities(Arrays.asList(carol, BOB.getID()));
			return null;
		});
		executor.advance(Publisher.MAX_STARTUP_DELAY);
		succeed(inserter.last());
		executor.advance(Publisher.MAX_PRESENCE_INTERVAL);
		assertEquals(Arrays.asList(other), inserter.last().decode().getSeen());
	}
}
