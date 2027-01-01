/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.Test;

import freenet.client.InsertException;
import freenet.client.InsertException.InsertExceptionMode;
import freenet.node.RequestStarter;
import freenet.support.io.BucketTools;
import plugins.Freechat.transport.TransportFailure.Kind;

public final class FredEditionInserterTest {

	private final FakeFredNode node = new FakeFredNode();

	private final EditionInserter inserter = new FredTransport(node, new Random(1)).getInserter();

	private final TestIdentity identity = new TestIdentity(1);

	private final RecordingCallback callback = new RecordingCallback();

	@Test
	public void testInsertsOneSSKBlockAtTheEdition() throws IOException {
		byte[] data = new byte[EditionInserter.MAX_EDITION_SIZE];
		data[0] = 'V';
		inserter.insert(identity.insertURI, "hyphanet", 42, data, false, callback);

		assertEquals(1, node.inserts.size());
		FakeFredNode.Insert insert = node.inserts.get(0);
		assertEquals(RoomKeys.editionInsertURI(identity.insertURI, "hyphanet", 42),
			insert.block.desiredURI);
		assertEquals("SSK", insert.block.desiredURI.getKeyType());
		// No MIME type, which would need a metadata block.
		assertTrue(insert.block.clientMetadata.isTrivial());
		assertArrayEquals(data, BucketTools.toByteArray(insert.block.getData()));
		assertTrue(insert.context.dontCompress);
		assertFalse(insert.context.getCHKOnly);
		assertFalse(insert.context.localRequestOnly);
		assertEquals(RequestStarter.INTERACTIVE_PRIORITY_CLASS, insert.priority);
		assertTrue(insert.callback.getRequestClient().realTimeFlag());
		assertFalse(insert.callback.getRequestClient().persistent());
	}

	@Test
	public void testEditionLargerThanOneSSKBlockIsRefused() {
		try {
			inserter.insert(identity.insertURI, "hyphanet", 42,
				new byte[EditionInserter.MAX_EDITION_SIZE + 1], false, callback);
			fail("Accepted an edition larger than an SSK block");
		} catch(IllegalArgumentException e) {
			// Expected
		}
		assertTrue(node.inserts.isEmpty());
	}

	@Test
	public void testInvalidRoomIsRefused() {
		try {
			inserter.insert(identity.insertURI, "a/b", 42, new byte[1], false, callback);
			fail("Accepted an invalid room name");
		} catch(IllegalArgumentException e) {
			// Expected
		}
		assertTrue(node.inserts.isEmpty());
	}

	@Test
	public void testSuccessGivesTheTime() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], false, callback);
		node.now = 1797199234567L;
		node.inserts.get(0).callback.onSuccess(null);
		assertEquals(1, callback.results.size());
		assertEquals("inserted at 1797199234567", callback.results.get(0));
	}

	@Test
	public void testFailures() {
		assertFailure(InsertExceptionMode.COLLISION, "failed COLLISION");
		assertFailure(InsertExceptionMode.ROUTE_REALLY_NOT_FOUND, "failed TRANSIENT");
		assertFailure(InsertExceptionMode.REJECTED_OVERLOAD, "failed TRANSIENT");
		assertFailure(InsertExceptionMode.INVALID_URI, "failed FATAL");
		assertFailure(InsertExceptionMode.INTERNAL_ERROR, "failed TRANSIENT");
	}

	private void assertFailure(InsertExceptionMode mode, String expected) {
		RecordingCallback cb = new RecordingCallback();
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], false, cb);
		node.inserts.get(node.inserts.size() - 1).callback.onFailure(new InsertException(mode),
			null);
		assertEquals(1, cb.results.size());
		assertEquals(expected, cb.results.get(0));
	}

	@Test
	public void testInsertRefusedByFredIsAFailure() {
		node.insertRefusal = new InsertException(InsertExceptionMode.INVALID_URI);
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], false, callback);
		assertEquals(1, callback.results.size());
		assertEquals("failed FATAL", callback.results.get(0));
	}

	@Test
	public void testCancelStopsTheInsertAndTheCallback() {
		Cancellable insert = inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10],
			false, callback);
		insert.cancel();
		insert.cancel();
		assertEquals(1, node.inserts.get(0).cancelCount);
		node.inserts.get(0).callback.onFailure(
			new InsertException(InsertExceptionMode.CANCELLED), null);
		node.inserts.get(0).callback.onSuccess(null);
		assertTrue(callback.results.isEmpty());
	}

	@Test
	public void testOnlyTheFirstResultIsGiven() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], false, callback);
		node.inserts.get(0).callback.onSuccess(null);
		node.inserts.get(0).callback.onFailure(
			new InsertException(InsertExceptionMode.INTERNAL_ERROR), null);
		assertEquals(1, callback.results.size());
	}

	/** Inserts a presence edition, which succeeds. */
	private void insertPresence(String room, long edition) {
		inserter.insert(identity.insertURI, room, edition, new byte[10], true, callback);
		node.inserts.get(node.inserts.size() - 1).callback.onSuccess(null);
	}

	@Test
	public void testNoDateHintAfterAMessageEdition() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], false, callback);
		node.inserts.get(0).callback.onSuccess(null);
		assertEquals(1, node.inserts.size());
		assertTrue(node.jobs.isEmpty());
	}

	/** After the first presence edition of a day, the four date hints of fred's format follow it,
	 *  after a random delay. */
	@Test
	public void testDateHintsFollowAPresenceEditionOncePerPeriod() throws IOException {
		insertPresence("hyphanet", 42);
		assertEquals(1, node.inserts.size());
		assertEquals(1, node.jobs.size());
		long delay = node.jobs.get(0).delayMillis;
		assertTrue(delay >= 0 && delay <= FredEditionInserter.MAX_DATE_HINT_DELAY_MILLIS);
		node.jobs.get(0).run();

		assertEquals(5, node.inserts.size());
		for(FakeFredNode.Insert hint : node.inserts.subList(1, 5)) {
			assertEquals("SSK", hint.block.desiredURI.getKeyType());
			assertTrue(hint.block.desiredURI.getDocName(),
				hint.block.desiredURI.getDocName().startsWith("freechat-hyphanet-DATEHINT-"));
			assertArrayEquals(identity.insertURI.getRoutingKey(),
				hint.block.desiredURI.getRoutingKey());
			String data = new String(BucketTools.toByteArray(hint.block.getData()),
				StandardCharsets.UTF_8);
			assertTrue(data, data.startsWith("HINT\n42\n"));
			assertEquals(42, FredLatestEditionLookup.parseDateHint(
				BucketTools.toByteArray(hint.block.getData())));
			assertFalse(hint.callback.getRequestClient().realTimeFlag());
			assertEquals(FredEditionInserter.DATE_HINT_PRIORITY, hint.priority);
		}

		// The next presence edition of the same day: no hint. Unless the day changed meanwhile,
		// which a test running at midnight UTC could see.
		insertPresence("hyphanet", 43);
		assertTrue(node.jobs.size() <= 2);

		// Another room has its own hints.
		insertPresence("other", 0);
		node.jobs.get(node.jobs.size() - 1).run();
		FakeFredNode.Insert last = node.inserts.get(node.inserts.size() - 1);
		assertTrue(last.block.desiredURI.getDocName().startsWith("freechat-other-DATEHINT-"));
	}

	@Test
	public void testNoDateHintAfterAFailure() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], true, callback);
		node.inserts.get(0).callback.onFailure(
			new InsertException(InsertExceptionMode.ROUTE_NOT_FOUND), null);
		assertEquals(1, node.inserts.size());
		assertTrue(node.jobs.isEmpty());
	}

	@Test
	public void testFailedDateHintIsInsertedAgainWithTheNextPresenceEdition() {
		insertPresence("hyphanet", 42);
		node.jobs.get(0).run();
		// The first hint fails transiently, the second collides with an existing one.
		node.inserts.get(1).callback.onFailure(
			new InsertException(InsertExceptionMode.ROUTE_NOT_FOUND), null);
		node.inserts.get(2).callback.onFailure(
			new InsertException(InsertExceptionMode.COLLISION), null);
		String failedDocName = node.inserts.get(1).block.desiredURI.getDocName();

		insertPresence("hyphanet", 43);
		node.jobs.get(node.jobs.size() - 1).run();
		assertTrue(node.inserts.size() >= 7);
		assertEquals(failedDocName, node.inserts.get(6).block.desiredURI.getDocName());
	}

	@Test
	public void testCancelDateHintsWhichWait() {
		insertPresence("hyphanet", 42);
		insertPresence("other", 7);
		TestIdentity next = new TestIdentity(2);
		inserter.insert(next.insertURI, "hyphanet", 0, new byte[10], true, callback);
		node.inserts.get(2).callback.onSuccess(null);
		assertEquals(3, node.jobs.size());

		inserter.cancelDateHints(identity.insertURI);
		assertEquals(1, node.jobs.get(0).cancelCount);
		assertEquals(1, node.jobs.get(1).cancelCount);
		assertEquals(0, node.jobs.get(2).cancelCount); // Another identity
		// The job may have started just before.
		node.jobs.get(0).job.run();
		assertEquals(3, node.inserts.size());

		// If the identity publishes again, its hints follow the next presence edition.
		insertPresence("hyphanet", 43);
		assertEquals(4, node.jobs.size());
		node.jobs.get(3).run();
		assertEquals(4 + 4, node.inserts.size());
	}

	@Test
	public void testCancelDateHintsWhichAreInserted() {
		insertPresence("hyphanet", 42);
		node.jobs.get(0).run();
		node.inserts.get(1).callback.onSuccess(null);
		inserter.cancelDateHints(identity.insertURI);
		assertEquals(0, node.inserts.get(1).cancelCount); // Finished already
		for(FakeFredNode.Insert hint : node.inserts.subList(2, 5))
			assertEquals(1, hint.cancelCount);
		insertPresence("hyphanet", 43);
		node.jobs.get(1).run();
		assertEquals(6 + 3, node.inserts.size());
	}

	@Test
	public void testNoDateHintAfterAnInsertWhichEndsOnceTheyAreCancelled() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], true, callback);
		inserter.cancelDateHints(identity.insertURI);
		assertEquals(0, node.inserts.get(0).cancelCount);
		node.inserts.get(0).callback.onSuccess(null);
		assertEquals(1, callback.results.size());
		assertTrue(node.jobs.isEmpty());
	}

	@Test
	public void testTerminateStopsInsertsAndPendingDateHints() {
		FredTransport transport = new FredTransport(node, new Random(1));
		EditionInserter inserter = transport.getInserter();
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], true, callback);
		node.inserts.get(0).callback.onSuccess(null);
		inserter.insert(identity.insertURI, "hyphanet", 43, new byte[10], false, callback);
		inserter.insert(identity.insertURI, "other", 0, new byte[10], true, callback);
		node.inserts.get(2).callback.onSuccess(null);
		node.jobs.get(1).run();
		assertEquals(1 + 1 + 1 + 4, node.inserts.size());
		assertEquals(1 + 1 + 4, transport.runningCount());

		transport.terminate();
		assertEquals(0, transport.runningCount());
		assertEquals(1, node.jobs.get(0).cancelCount);
		assertEquals(0, node.inserts.get(0).cancelCount); // Finished already
		for(FakeFredNode.Insert insert : node.inserts.subList(1, 7)) {
			if(insert != node.inserts.get(2))
				assertEquals(1, insert.cancelCount);
		}
		node.jobs.get(0).run();
		node.inserts.get(1).callback.onSuccess(null);
		assertEquals(7, node.inserts.size());
		assertEquals(2, callback.results.size());
		try {
			inserter.insert(identity.insertURI, "hyphanet", 44, new byte[10], false, callback);
			fail("Inserted after terminate()");
		} catch(IllegalStateException e) {
			// Expected
		}
	}

	private static final class RecordingCallback implements EditionInserter.Callback {
		final List<String> results = new ArrayList<String>();

		@Override public void onInserted(long timeMillis) {
			results.add("inserted at " + timeMillis);
		}

		@Override public void onFailed(TransportFailure failure) {
			assertTrue(failure.getKind() != Kind.TRANSIENT || failure.isTransient());
			results.add("failed " + failure.getKind());
		}
	}
}
