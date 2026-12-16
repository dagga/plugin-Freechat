/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;

import org.junit.Test;

import freenet.clients.http.Toadlet;
import freenet.clients.http.ToadletContext;
import freenet.support.api.HTTPRequest;
import plugins.Freechat.ui.web.ToadletsForTests;

/**
 * Fred calls the methods of a toadlet by reflection, from its own package: this works only if
 * the class of the toadlet is public. The test calls them as fred does, from another package.
 */
public final class ToadletAccessTest {

	@Test
	public void testFredCanCallTheMethodsOfEveryToadlet() throws Exception {
		for(Toadlet toadlet : ToadletsForTests.all()) {
			for(String name : new String[] { "handleMethodGET", "handleMethodPOST" }) {
				Method method;
				try {
					method = toadlet.getClass().getMethod(name, URI.class, HTTPRequest.class,
						ToadletContext.class);
				} catch(NoSuchMethodException e) {
					continue; // Fred answers 405 itself.
				}
				try {
					method.invoke(toadlet, URI.create(toadlet.path()), null, null);
					fail("The null context must fail inside the method");
				} catch(IllegalAccessException e) {
					throw new AssertionError(toadlet.getClass() + "." + name
						+ " cannot be called from another package", e);
				} catch(InvocationTargetException e) {
					// Reached the method, which failed on the null context, as expected.
					assertTrue(e.getCause() instanceof NullPointerException);
				}
			}
		}
	}
}
