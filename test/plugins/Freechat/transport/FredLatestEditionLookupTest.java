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
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.Test;

import freenet.client.ClientMetadata;
import freenet.client.FetchException;
import freenet.client.FetchException.FetchExceptionMode;
import freenet.client.FetchResult;
import freenet.node.RequestStarter;
import freenet.support.io.ArrayBucket;

public final class FredLatestEditionLookupTest {

	private static final String DATE_HINT = "-DATEHINT-";

	private final FakeFredNode node = new FakeFredNode();

	private final FredTransport transport = new FredTransport(node, new Random(1));

	private final LatestEditionLookup lookup = transport.getLookup();

	private final TestIdentity identity = new TestIdentity(1);

	private final RecordingCallback callback = new RecordingCallback();

	// The simulated network: editions 0 to latest exist, except the gaps.

	private long latest = -1;

	private final Set<Long> gaps = new HashSet<Long>();

	/** The editions whose request fails with "route not found". */
	private final Set<Long> routeNotFound = new HashSet<Long>();

	/** The edition in the DAY hint, -1 for none. */
	private long dayHint = -1;

	/** The edition in the WEEK, MONTH and YEAR hints, -1 for none. */
	private long olderHints = -1;

	/** Whether the requests of the hints fail with "route not found". */
	private boolean hintsRouteNotFound = false;

	/** The number of fetches answered so far. */
	private int answered = 0;

	/** Answers the fetches of the fake node, including those which the answers start. */
	private void answerAll() {
		answer(Integer.MAX_VALUE);
	}

	private void answer(int count) {
		for(int i = 0; i < count && answered < node.fetches.size(); i++) {
			FakeFredNode.Fetch fetch = node.fetches.get(answered++);
			if(fetch.cancelCount > 0)
				continue;
			String docName = fetch.uri.getDocName();
			if(docName.contains(DATE_HINT)) {
				String period = docName.substring(docName.indexOf(DATE_HINT) + DATE_HINT.length());
				long hint = period.contains("WEEK") || period.split("-").length < 3
					? olderHints : dayHint;
				if(hintsRouteNotFound)
					failFetch(fetch, FetchExceptionMode.ROUTE_NOT_FOUND);
				else if(hint < 0)
					failFetch(fetch, FetchExceptionMode.DATA_NOT_FOUND);
				else
					succeed(fetch, "HINT\n" + hint + "\n2026-11-15\n");
			} else {
				long edition = fetch.uri.getEdition();
				if(routeNotFound.contains(edition))
					failFetch(fetch, FetchExceptionMode.ROUTE_NOT_FOUND);
				else if(edition <= latest && !gaps.contains(edition))
					succeed(fetch, "Version=1\nEnd\n");
				else
					failFetch(fetch, FetchExceptionMode.DATA_NOT_FOUND);
			}
		}
	}

	private static void succeed(FakeFredNode.Fetch fetch, String data) {
		fetch.callback.onSuccess(new FetchResult(new ClientMetadata(),
			new ArrayBucket(data.getBytes(StandardCharsets.UTF_8))), null);
	}

	private static void failFetch(FakeFredNode.Fetch fetch, FetchExceptionMode mode) {
		fetch.callback.onFailure(new FetchException(mode), null);
	}

	/** @return The number of requests of editions, without the hints. */
	private int editionRequests() {
		int count = 0;
		for(FakeFredNode.Fetch fetch : node.fetches) {
			if(!fetch.uri.getDocName().contains(DATE_HINT))
				count++;
		}
		return count;
	}

	private String lookUp(long fromEdition) {
		lookup.lookUp(identity.requestURI, "hyphanet", fromEdition, 60000, callback);
		answerAll();
		assertEquals(1, callback.results.size());
		return callback.results.get(0);
	}

	@Test
	public void testRequestsAreRealTimeSSKsWithATimeout() {
		latest = 0;
		lookUp(0);

		assertEquals(1, node.jobs.size());
		assertEquals(60000, node.jobs.get(0).delayMillis);
		assertEquals(1, node.jobs.get(0).cancelCount);
		for(FakeFredNode.Fetch hint : node.fetches.subList(0, 4)) {
			assertTrue(hint.uri.getDocName().startsWith("freechat-hyphanet-DATEHINT-"));
			assertEquals("SSK", hint.uri.getKeyType());
		}
		FakeFredNode.Fetch probe = node.fetches.get(4);
		assertEquals(RoomKeys.editionRequestURI(identity.requestURI, "hyphanet", 0), probe.uri);
		assertEquals(0, probe.context.maxNonSplitfileRetries);
		assertFalse(probe.context.followRedirects);
		assertEquals(RequestStarter.INTERACTIVE_PRIORITY_CLASS, probe.priority);
		assertTrue(probe.callback.getRequestClient().realTimeFlag());
	}

	/** A newcomer who published only its first edition is found: edition 0 is requested. */
	@Test
	public void testNewcomerWithOnlyEditionZeroIsFound() {
		latest = 0;
		assertEquals("found 0", lookUp(0));
	}

	@Test
	public void testNothingPublishedIsNoneFound() {
		assertEquals("none found", lookUp(0));
	}

	@Test
	public void testWithoutHintsSearchesFromTheGivenEdition() {
		latest = 300;
		assertEquals("found 300", lookUp(0));
		// Exponential then binary search: about 2 log2(300).
		assertTrue(String.valueOf(editionRequests()), editionRequests() <= 20);
	}

	@Test
	public void testHintsShortenTheSearch() {
		latest = 5000;
		dayHint = 4900;
		olderHints = 3000;
		assertEquals("found 5000", lookUp(0));
		assertTrue(String.valueOf(editionRequests()), editionRequests() <= 16);
	}

	@Test
	public void testFromAKnownEdition() {
		latest = 57;
		assertEquals("found 57", lookUp(40));
		assertEquals("none found", new LookupRun(58).result());
	}

	@Test
	public void testHintOfAMissingEditionFallsBackToTheOthers() {
		latest = 10;
		dayHint = 4900;
		olderHints = 4000;
		assertEquals("found 10", lookUp(0));
	}

	@Test
	public void testHintsBeforeTheGivenEditionAreIgnored() {
		latest = 40;
		dayHint = 30;
		olderHints = 20;
		assertEquals("none found", lookUp(50));
	}

	/** Edition 2^63 - 1 has no next one: nothing near it is accepted, nor requested. */
	@Test
	public void testEditionsNearTheLastPossibleOneAreRefused() {
		latest = Long.MAX_VALUE;
		dayHint = Long.MAX_VALUE;
		olderHints = EditionFetcher.MAX_EDITION - 2;
		assertEquals("found " + EditionFetcher.MAX_EDITION, lookUp(0));
		for(FakeFredNode.Fetch fetch : node.fetches) {
			if(!fetch.uri.getDocName().contains(DATE_HINT))
				assertTrue(fetch.uri.getEdition() <= EditionFetcher.MAX_EDITION);
		}
	}

	/** With a gap, the result is an edition which exists, before or after the gap. */
	@Test
	public void testGapGivesAnExistingEdition() {
		latest = 100;
		gaps.add(64L);
		gaps.add(32L);
		String result = lookUp(0);
		assertTrue(result, result.startsWith("found "));
		long found = Long.parseLong(result.substring("found ".length()));
		assertTrue(result, found <= latest && !gaps.contains(found));
	}

	/** The publisher relies on it: after a stop, it requests its own editions one by one instead. */
	@Test
	public void testLookupEndsIfItsFirstEditionIsMissing() {
		latest = 6;
		gaps.add(5L);
		dayHint = 2;
		olderHints = 0;
		assertEquals("none found", lookUp(5));
	}

	@Test
	public void testRouteNotFoundIsAFailureRatherThanNoneFound() {
		routeNotFound.add(0L);
		assertEquals("failed TRANSIENT", lookUp(0));
	}

	@Test
	public void testUnavailableHintsAreOnlyMissing() {
		latest = 5;
		hintsRouteNotFound = true;
		assertEquals("found 5", lookUp(0));
	}

	@Test
	public void testInvalidHintIsIgnored() {
		assertEquals(-1, FredLatestEditionLookup.parseDateHint(bytes("HINT\nx\n2026-11-15\n")));
		assertEquals(-1, FredLatestEditionLookup.parseDateHint(bytes("HINT\n-5\n2026-11-15\n")));
		assertEquals(-1, FredLatestEditionLookup.parseDateHint(bytes("HINT\n5\n")));
		assertEquals(-1, FredLatestEditionLookup.parseDateHint(bytes("Version=1\n5\nEnd\n")));
		assertEquals(5, FredLatestEditionLookup.parseDateHint(bytes("HINT\n5\n2026-11-15\n")));
	}

	@Test
	public void testSearchIsBounded() {
		latest = Long.MAX_VALUE;
		String result = lookUp(0);
		assertTrue(result, result.startsWith("found "));
		assertTrue(String.valueOf(editionRequests()),
			editionRequests() <= FredLatestEditionLookup.MAX_PROBES);
	}

	@Test
	public void testTimeoutGivesTheLatestEditionFoundAndStopsTheRequests() {
		latest = 1000;
		lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
		// The 4 hints, then editions 0, 1 and 3.
		answer(7);
		node.jobs.get(0).run();
		assertEquals("timed out at 3", callback.results.get(0));
		FakeFredNode.Fetch pending = node.fetches.get(node.fetches.size() - 1);
		assertEquals(7, pending.uri.getEdition());
		assertEquals(1, pending.cancelCount);
		succeed(pending, "Version=1\nEnd\n");
		assertEquals(1, callback.results.size());
		assertEquals(0, transport.runningCount());
	}

	@Test
	public void testCancelStopsTheRequestsTheTimeoutAndTheCallback() {
		Cancellable started = lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
		started.cancel();
		started.cancel();
		assertEquals(1, node.jobs.get(0).cancelCount);
		for(FakeFredNode.Fetch hint : node.fetches)
			assertEquals(1, hint.cancelCount);
		node.fetches.get(0).callback.onFailure(
			new FetchException(FetchExceptionMode.DATA_NOT_FOUND), null);
		node.jobs.get(0).job.run();
		assertTrue(callback.results.isEmpty());
		assertEquals(0, transport.runningCount());
	}

	@Test
	public void testTerminateStopsTheLookup() {
		latest = 1000;
		lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
		answer(5);
		transport.terminate();
		assertEquals(0, transport.runningCount());
		assertEquals(1, node.jobs.get(0).cancelCount);
		assertEquals(1, node.fetches.get(node.fetches.size() - 1).cancelCount);
		answerAll();
		assertTrue(callback.results.isEmpty());
		try {
			lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
			fail("Looked up after terminate()");
		} catch(IllegalStateException e) {
			// Expected
		}
	}

	@Test
	public void testInvalidArgumentsAreRefused() {
		try {
			lookup.lookUp(identity.requestURI, "hyphanet", 0, 0, callback);
			fail("Accepted a timeout of 0");
		} catch(IllegalArgumentException e) {
			// Expected
		}
		try {
			lookup.lookUp(identity.requestURI, "", 0, 60000, callback);
			fail("Accepted an empty room name");
		} catch(IllegalArgumentException e) {
			// Expected
		}
		assertTrue(node.fetches.isEmpty());
		assertTrue(node.jobs.isEmpty());
	}

	private static byte[] bytes(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	/** A second lookup on the same simulated network. */
	private final class LookupRun {
		private final RecordingCallback runCallback = new RecordingCallback();

		LookupRun(long fromEdition) {
			lookup.lookUp(identity.requestURI, "hyphanet", fromEdition, 60000, runCallback);
			answerAll();
		}

		String result() {
			assertEquals(1, runCallback.results.size());
			return runCallback.results.get(0);
		}
	}

	private static final class RecordingCallback implements LatestEditionLookup.Callback {
		final List<String> results = new ArrayList<String>();

		@Override public void onFound(long latestEdition) {
			results.add("found " + latestEdition);
		}

		@Override public void onNoneFound() {
			results.add("none found");
		}

		@Override public void onFailed(TransportFailure failure) {
			results.add("failed " + failure.getKind());
		}

		@Override public void onTimedOut(long latestFoundEdition) {
			results.add("timed out at " + latestFoundEdition);
		}
	}
}
