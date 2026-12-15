/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import freenet.client.FetchException;
import freenet.client.FetchException.FetchExceptionMode;
import freenet.client.InsertException;
import freenet.client.InsertException.InsertExceptionMode;
import plugins.Freechat.transport.TransportFailure.Kind;

public final class FredFailuresTest {

	@Test
	public void testMissingEditionIsNotFound() {
		assertTrue(FredFailures.isNotFound(new FetchException(FetchExceptionMode.DATA_NOT_FOUND)));
		assertTrue(FredFailures.isNotFound(
			new FetchException(FetchExceptionMode.RECENTLY_FAILED)));
		assertFalse(FredFailures.isNotFound(
			new FetchException(FetchExceptionMode.ROUTE_NOT_FOUND)));
		assertFalse(FredFailures.isNotFound(new FetchException(FetchExceptionMode.TOO_BIG)));
	}

	@Test
	public void testFetchFailures() {
		assertFetchFailure(Kind.TRANSIENT, FetchExceptionMode.ROUTE_NOT_FOUND);
		assertFetchFailure(Kind.TRANSIENT, FetchExceptionMode.REJECTED_OVERLOAD);
		assertFetchFailure(Kind.TRANSIENT, FetchExceptionMode.TRANSFER_FAILED);
		assertFetchFailure(Kind.FATAL, FetchExceptionMode.TOO_BIG);
		assertFetchFailure(Kind.FATAL, FetchExceptionMode.INVALID_METADATA);
		assertFetchFailure(Kind.FATAL, FetchExceptionMode.BLOCK_DECODE_ERROR);
		assertFetchFailure(Kind.FATAL, FetchExceptionMode.INTERNAL_ERROR);
	}

	@Test
	public void testInsertFailures() {
		assertInsertFailure(Kind.COLLISION, InsertExceptionMode.COLLISION);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.ROUTE_NOT_FOUND);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.ROUTE_REALLY_NOT_FOUND);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.REJECTED_OVERLOAD);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.TOO_MANY_RETRIES_IN_BLOCKS);
		assertInsertFailure(Kind.FATAL, InsertExceptionMode.INVALID_URI);
		assertInsertFailure(Kind.FATAL, InsertExceptionMode.INTERNAL_ERROR);
		assertInsertFailure(Kind.FATAL, InsertExceptionMode.TOO_BIG);
	}

	private static void assertFetchFailure(Kind expected, FetchExceptionMode mode) {
		TransportFailure failure = FredFailures.toFailure(new FetchException(mode));
		assertEquals(mode.toString(), expected, failure.getKind());
		assertEquals(expected == Kind.TRANSIENT, failure.isTransient());
	}

	private static void assertInsertFailure(Kind expected, InsertExceptionMode mode) {
		TransportFailure failure = FredFailures.toFailure(new InsertException(mode));
		assertEquals(mode.toString(), expected, failure.getKind());
		assertEquals(expected == Kind.TRANSIENT, failure.isTransient());
	}
}
