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
		assertFetchFailure(Kind.FATAL, FetchExceptionMode.UNKNOWN_METADATA);
		// Errors of the local node: the edition may well exist.
		assertFetchFailure(Kind.TRANSIENT, FetchExceptionMode.INTERNAL_ERROR);
		assertFetchFailure(Kind.TRANSIENT, FetchExceptionMode.BUCKET_ERROR);
		assertFetchFailure(Kind.TRANSIENT, FetchExceptionMode.NOT_ENOUGH_DISK_SPACE);
		assertFetchFailure(Kind.TRANSIENT, FetchExceptionMode.CANCELLED);
	}

	@Test
	public void testInsertFailures() {
		assertInsertFailure(Kind.COLLISION, InsertExceptionMode.COLLISION);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.ROUTE_NOT_FOUND);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.ROUTE_REALLY_NOT_FOUND);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.REJECTED_OVERLOAD);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.TOO_MANY_RETRIES_IN_BLOCKS);
		assertInsertFailure(Kind.FATAL, InsertExceptionMode.INVALID_URI);
		assertInsertFailure(Kind.FATAL, InsertExceptionMode.TOO_BIG);
		assertInsertFailure(Kind.FATAL, InsertExceptionMode.META_STRINGS_NOT_SUPPORTED);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.INTERNAL_ERROR);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.BUCKET_ERROR);
		assertInsertFailure(Kind.TRANSIENT, InsertExceptionMode.CANCELLED);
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
