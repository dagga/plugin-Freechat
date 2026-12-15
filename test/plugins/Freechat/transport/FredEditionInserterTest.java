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

import org.junit.Test;

import freenet.client.InsertException;
import freenet.client.InsertException.InsertExceptionMode;
import freenet.node.RequestStarter;
import freenet.support.io.BucketTools;
import plugins.Freechat.transport.TransportFailure.Kind;

public final class FredEditionInserterTest {

	private final FakeFredNode node = new FakeFredNode();

	private final EditionInserter inserter = new FredTransport(node).getInserter();

	private final TestIdentity identity = new TestIdentity(1);

	private final RecordingCallback callback = new RecordingCallback();

	@Test
	public void testInsertsOneSSKBlockAtTheEdition() throws IOException {
		byte[] data = new byte[EditionInserter.MAX_EDITION_SIZE];
		data[0] = 'V';
		inserter.insert(identity.insertURI, "hyphanet", 42, data, callback);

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
				new byte[EditionInserter.MAX_EDITION_SIZE + 1], callback);
			fail("Accepted an edition larger than an SSK block");
		} catch(IllegalArgumentException e) {
			// Expected
		}
		assertTrue(node.inserts.isEmpty());
	}

	@Test
	public void testInvalidRoomIsRefused() {
		try {
			inserter.insert(identity.insertURI, "a/b", 42, new byte[1], callback);
			fail("Accepted an invalid room name");
		} catch(IllegalArgumentException e) {
			// Expected
		}
		assertTrue(node.inserts.isEmpty());
	}

	@Test
	public void testSuccessGivesTheTime() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], callback);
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
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], cb);
		node.inserts.get(node.inserts.size() - 1).callback.onFailure(new InsertException(mode),
			null);
		assertEquals(1, cb.results.size());
		assertEquals(expected, cb.results.get(0));
	}

	@Test
	public void testInsertRefusedByFredIsAFailure() {
		node.insertRefusal = new InsertException(InsertExceptionMode.INVALID_URI);
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], callback);
		assertEquals(1, callback.results.size());
		assertEquals("failed FATAL", callback.results.get(0));
	}

	@Test
	public void testCancelStopsTheInsertAndTheCallback() {
		Cancellable insert = inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10],
			callback);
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
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], callback);
		node.inserts.get(0).callback.onSuccess(null);
		node.inserts.get(0).callback.onFailure(
			new InsertException(InsertExceptionMode.INTERNAL_ERROR), null);
		assertEquals(1, callback.results.size());
	}

	/** After the first edition of a day, the four date hints of fred's format follow it. */
	@Test
	public void testDateHintsAreInsertedOncePerPeriod() throws IOException {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], callback);
		node.inserts.get(0).callback.onSuccess(null);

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
			assertFalse(hint.callback.getRequestClient().realTimeFlag());
			assertEquals(FredEditionInserter.DATE_HINT_PRIORITY, hint.priority);
		}

		// The next edition of the same day: no hint. Unless the day changed meanwhile, which a
		// test running at midnight UTC could see.
		inserter.insert(identity.insertURI, "hyphanet", 43, new byte[10], callback);
		node.inserts.get(5).callback.onSuccess(null);
		assertTrue(node.inserts.size() <= 7);

		// Another room has its own hints.
		inserter.insert(identity.insertURI, "other", 0, new byte[10], callback);
		node.inserts.get(node.inserts.size() - 1).callback.onSuccess(null);
		FakeFredNode.Insert last = node.inserts.get(node.inserts.size() - 1);
		assertTrue(last.block.desiredURI.getDocName().startsWith("freechat-other-DATEHINT-"));
	}

	@Test
	public void testNoDateHintAfterAFailure() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], callback);
		node.inserts.get(0).callback.onFailure(
			new InsertException(InsertExceptionMode.ROUTE_NOT_FOUND), null);
		assertEquals(1, node.inserts.size());
	}

	@Test
	public void testFailedDateHintIsInsertedAgainWithTheNextEdition() {
		inserter.insert(identity.insertURI, "hyphanet", 42, new byte[10], callback);
		node.inserts.get(0).callback.onSuccess(null);
		// The first hint fails transiently, the second collides with an existing one.
		node.inserts.get(1).callback.onFailure(
			new InsertException(InsertExceptionMode.ROUTE_NOT_FOUND), null);
		node.inserts.get(2).callback.onFailure(
			new InsertException(InsertExceptionMode.COLLISION), null);
		String failedDocName = node.inserts.get(1).block.desiredURI.getDocName();

		inserter.insert(identity.insertURI, "hyphanet", 43, new byte[10], callback);
		node.inserts.get(5).callback.onSuccess(null);
		assertTrue(node.inserts.size() >= 7);
		assertEquals(failedDocName, node.inserts.get(6).block.desiredURI.getDocName());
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
