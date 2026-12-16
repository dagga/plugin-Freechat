/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.concurrent.CompletableFuture;

import org.junit.Test;

public final class CallsTest {

	@Test
	public void testTimeoutSaysThatTheCallMayStillHappen() {
		try {
			Calls.await(new CompletableFuture<Void>(), 20);
			fail();
		} catch(Calls.Failure e) {
			assertNull(e.getKind());
			assertTrue(e.getMessage(), e.getMessage().contains("did not answer within 0 s"));
			assertTrue(e.getMessage(), e.getMessage().contains("it may still happen"));
			assertTrue(e.getMessage(), e.getMessage().contains("reload the page"));
		}
	}
}
