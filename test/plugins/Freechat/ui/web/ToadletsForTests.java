/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import freenet.clients.http.Toadlet;

/** Gives the toadlets of the web interface to the tests of other packages. */
public final class ToadletsForTests {

	private ToadletsForTests() {}

	/** @return One toadlet of each class, without a node: their methods fail on a null context. */
	public static List<Toadlet> all() {
		return Arrays.<Toadlet>asList(new PageToadlet(WebInterface.PATH, null, null),
			new StaticToadlet(WebInterface.STATIC_PATH, Collections.<String, String>emptyMap()),
			new EventsToadlet(null));
	}
}
