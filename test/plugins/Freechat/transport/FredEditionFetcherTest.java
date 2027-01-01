/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.Test;

import freenet.client.ClientMetadata;
import freenet.client.FetchContext;
import freenet.client.FetchException;
import freenet.client.FetchException.FetchExceptionMode;
import freenet.client.FetchResult;
import freenet.node.RequestStarter;
import freenet.support.io.ArrayBucket;

public final class FredEditionFetcherTest {

	private final FakeFredNode node = new FakeFredNode();

	private final EditionFetcher fetcher = new FredTransport(node, new Random(1)).getFetcher();

	private final TestIdentity identity = new TestIdentity(1);

	private final RecordingCallback callback = new RecordingCallback();

	@Test
	public void testRequestsTheSSKOfTheEditionOnce() {
		fetcher.fetch(identity.requestURI, "hyphanet", 42, callback);

		assertEquals(1, node.fetches.size());
		FakeFredNode.Fetch fetch = node.fetches.get(0);
		assertEquals(RoomKeys.editionRequestURI(identity.requestURI, "hyphanet", 42), fetch.uri);
		assertEquals("SSK", fetch.uri.getKeyType());
		FetchContext context = fetch.context;
		assertEquals(EditionFetcher.MAX_EDITION_SIZE, context.maxOutputLength);
		assertEquals(EditionFetcher.MAX_EDITION_SIZE, context.maxTempLength);
		assertEquals(0, context.maxNonSplitfileRetries);
		assertFalse(context.followRedirects);
		assertFalse(context.allowSplitfiles);
		assertFalse(context.ignoreStore);
		assertFalse(context.localRequestOnly);
		assertEquals(RequestStarter.INTERACTIVE_PRIORITY_CLASS, fetch.priority);
		assertTrue(fetch.callback.getRequestClient().realTimeFlag());
		assertFalse(fetch.callback.getRequestClient().persistent());
	}

	@Test
	public void testLocalFetchNeverGoesToTheNetwork() {
		fetcher.fetchLocally(identity.requestURI, "hyphanet", 42, callback);

		FakeFredNode.Fetch fetch = node.fetches.get(0);
		assertEquals(RoomKeys.editionRequestURI(identity.requestURI, "hyphanet", 42), fetch.uri);
		assertTrue(fetch.context.localRequestOnly);
		assertFalse(fetch.context.ignoreStore);
		assertEquals(EditionFetcher.MAX_EDITION_SIZE, fetch.context.maxOutputLength);
		assertEquals(0, fetch.context.maxNonSplitfileRetries);
		// What fred answers when the block is not in the datastore.
		fetch.callback.onFailure(new FetchException(FetchExceptionMode.DATA_NOT_FOUND), null);
		assertEquals("[not found 42]", callback.results.toString());
	}

	@Test
	public void testInvalidRoomIsRefused() {
		try {
			fetcher.fetch(identity.requestURI, "Hyphanet", 42, callback);
			fail("Accepted an invalid room name");
		} catch(IllegalArgumentException e) {
			// Expected
		}
		assertTrue(node.fetches.isEmpty());
	}

	@Test
	public void testFetchedData() {
		fetcher.fetch(identity.requestURI, "hyphanet", 42, callback);
		byte[] data = "Version=1\nEnd\n".getBytes(StandardCharsets.UTF_8);
		ArrayBucket bucket = new ArrayBucket(data);
		node.fetches.get(0).callback.onSuccess(new FetchResult(new ClientMetadata(), bucket),
			null);
		assertEquals(1, callback.results.size());
		assertEquals("fetched 42: Version=1\nEnd\n", callback.results.get(0));
	}

	/** Fred enforces the size already: this checks that the transport does not rely on it. */
	@Test
	public void testDataLargerThanAnEditionIsAFatalFailure() {
		fetcher.fetch(identity.requestURI, "hyphanet", 42, callback);
		ArrayBucket bucket = new ArrayBucket(new byte[EditionFetcher.MAX_EDITION_SIZE + 1]);
		node.fetches.get(0).callback.onSuccess(new FetchResult(new ClientMetadata(), bucket),
			null);
		assertEquals("failed 42 FATAL", callback.results.get(0));
	}

	@Test
	public void testFailures() {
		assertResult(FetchExceptionMode.DATA_NOT_FOUND, "not found 42");
		assertResult(FetchExceptionMode.RECENTLY_FAILED, "not found 42");
		assertResult(FetchExceptionMode.ROUTE_NOT_FOUND, "failed 42 TRANSIENT");
		assertResult(FetchExceptionMode.REJECTED_OVERLOAD, "failed 42 TRANSIENT");
		assertResult(FetchExceptionMode.TOO_BIG, "failed 42 FATAL");
		assertResult(FetchExceptionMode.INVALID_METADATA, "failed 42 FATAL");
		assertResult(FetchExceptionMode.NOT_ENOUGH_DISK_SPACE, "failed 42 TRANSIENT");
		assertResult(FetchExceptionMode.CANCELLED, "failed 42 TRANSIENT");
	}

	private void assertResult(FetchExceptionMode mode, String expected) {
		RecordingCallback cb = new RecordingCallback();
		fetcher.fetch(identity.requestURI, "hyphanet", 42, cb);
		node.fetches.get(node.fetches.size() - 1).callback.onFailure(new FetchException(mode),
			null);
		assertEquals(1, cb.results.size());
		assertEquals(expected, cb.results.get(0));
	}

	@Test
	public void testFetchRefusedByFredIsAFailure() {
		node.fetchRefusal = new FetchException(FetchExceptionMode.INTERNAL_ERROR);
		fetcher.fetch(identity.requestURI, "hyphanet", 42, callback);
		assertEquals(1, callback.results.size());
		assertEquals("failed 42 TRANSIENT", callback.results.get(0));
	}

	@Test
	public void testCancelStopsTheRequestAndTheCallback() {
		Cancellable fetch = fetcher.fetch(identity.requestURI, "hyphanet", 42, callback);
		fetch.cancel();
		fetch.cancel();
		assertEquals(1, node.fetches.get(0).cancelCount);
		node.fetches.get(0).callback.onFailure(new FetchException(FetchExceptionMode.CANCELLED),
			null);
		assertTrue(callback.results.isEmpty());
	}

	@Test
	public void testOnlyTheFirstResultIsGiven() {
		fetcher.fetch(identity.requestURI, "hyphanet", 42, callback);
		node.fetches.get(0).callback.onFailure(
			new FetchException(FetchExceptionMode.DATA_NOT_FOUND), null);
		node.fetches.get(0).callback.onSuccess(
			new FetchResult(new ClientMetadata(), new ArrayBucket(new byte[1])), null);
		assertEquals(1, callback.results.size());
	}

	@Test
	public void testTerminateCancelsTheRequests() {
		FredTransport transport = new FredTransport(node, new Random(1));
		transport.getFetcher().fetch(identity.requestURI, "hyphanet", 42, callback);
		transport.terminate();
		assertEquals(1, node.fetches.get(0).cancelCount);
		node.fetches.get(0).callback.onFailure(
			new FetchException(FetchExceptionMode.DATA_NOT_FOUND), null);
		assertTrue(callback.results.isEmpty());
		try {
			transport.getFetcher().fetch(identity.requestURI, "hyphanet", 43, callback);
			fail("Fetched after terminate()");
		} catch(IllegalStateException e) {
			// Expected
		}
	}

	private static final class RecordingCallback implements EditionFetcher.Callback {
		final List<String> results = new ArrayList<String>();

		@Override public void onFetched(long edition, byte[] data) {
			results.add("fetched " + edition + ": " + new String(data, StandardCharsets.UTF_8));
		}

		@Override public void onNotFound(long edition) {
			results.add("not found " + edition);
		}

		@Override public void onFailed(long edition, TransportFailure failure) {
			results.add("failed " + edition + " " + failure.getKind());
		}
	}
}
