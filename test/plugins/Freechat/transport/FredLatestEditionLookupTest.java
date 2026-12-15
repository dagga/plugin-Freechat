/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import freenet.client.async.USKFetcherCallback;
import freenet.node.RequestStarter;

public final class FredLatestEditionLookupTest {

	private final FakeFredNode node = new FakeFredNode();

	private final LatestEditionLookup lookup = new FredTransport(node).getLookup();

	private final TestIdentity identity = new TestIdentity(1);

	private final RecordingCallback callback = new RecordingCallback();

	@Test
	public void testLooksUpTheRoomUSKInRealTimeWithDateHints() {
		lookup.lookUp(identity.requestURI, "hyphanet", 5, 60000, callback);

		assertEquals(1, node.lookups.size());
		FakeFredNode.Lookup started = node.lookups.get(0);
		assertEquals(RoomKeys.roomUSK(identity.requestURI, "hyphanet", 5),
			started.usk.getURI());
		assertTrue(started.realTime);
		assertFalse(started.context.ignoreUSKDatehints);
		assertFalse(started.context.localRequestOnly);
		assertEquals(RequestStarter.INTERACTIVE_PRIORITY_CLASS, started.priority);
		assertEquals(RequestStarter.INTERACTIVE_PRIORITY_CLASS,
			started.callback.getPollingPriorityProgress());
		assertEquals(1, node.jobs.size());
		assertEquals(60000, node.jobs.get(0).delayMillis);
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
		assertTrue(node.lookups.isEmpty());
		assertTrue(node.jobs.isEmpty());
	}

	@Test
	public void testFound() {
		lookup.lookUp(identity.requestURI, "hyphanet", 5, 60000, callback);
		fredCallback().onFoundEdition(57, null, null, false, (short) -1, null, true, true);
		assertEquals("found 57", callback.results.get(0));
		assertEquals(1, node.jobs.get(0).cancelCount);
	}

	@Test
	public void testFoundOlderThanAskedIsNoneFound() {
		lookup.lookUp(identity.requestURI, "hyphanet", 5, 60000, callback);
		fredCallback().onFoundEdition(4, null, null, false, (short) -1, null, true, true);
		assertEquals("none found", callback.results.get(0));
	}

	@Test
	public void testNoneFound() {
		lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
		fredCallback().onFailure(null);
		assertEquals("none found", callback.results.get(0));
		assertEquals(1, node.jobs.get(0).cancelCount);
	}

	@Test
	public void testTimeoutStopsTheLookupAndGivesTheLatestKnownEdition() {
		lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
		node.latestKnownEdition = 12;
		node.jobs.get(0).job.run();
		assertEquals(1, node.lookups.get(0).cancelCount);
		// Fred tells that the lookup was cancelled: that is not a second result.
		fredCallback().onCancelled(null);
		fredCallback().onFoundEdition(57, null, null, false, (short) -1, null, true, true);
		assertEquals(1, callback.results.size());
		assertEquals("timed out at 12", callback.results.get(0));
	}

	@Test
	public void testLookupStoppedByFredIsATimeout() {
		lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
		fredCallback().onCancelled(null);
		assertEquals("timed out at -1", callback.results.get(0));
		assertEquals(1, node.jobs.get(0).cancelCount);
	}

	@Test
	public void testCancelStopsTheLookupTheTimeoutAndTheCallback() {
		Cancellable started = lookup.lookUp(identity.requestURI, "hyphanet", 0, 60000, callback);
		started.cancel();
		started.cancel();
		assertEquals(1, node.lookups.get(0).cancelCount);
		assertEquals(1, node.jobs.get(0).cancelCount);
		fredCallback().onCancelled(null);
		node.jobs.get(0).job.run();
		assertTrue(callback.results.isEmpty());
	}

	private USKFetcherCallback fredCallback() {
		return node.lookups.get(0).callback;
	}

	private static final class RecordingCallback implements LatestEditionLookup.Callback {
		final List<String> results = new ArrayList<String>();

		@Override public void onFound(long latestEdition) {
			results.add("found " + latestEdition);
		}

		@Override public void onNoneFound() {
			results.add("none found");
		}

		@Override public void onTimedOut(long latestKnownEdition) {
			results.add("timed out at " + latestKnownEdition);
		}
	}
}
