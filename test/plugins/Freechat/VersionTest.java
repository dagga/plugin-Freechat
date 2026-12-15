/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.Test;

public final class VersionTest {

	/** The build must add Version.properties, else the version would not say which commit a
	 *  binary was built from. */
	@Test
	public void testGitRevisionIsRecordedByTheBuild() {
		assertNotNull(Version.class.getResource(Version.PROPERTIES_RESOURCE));
		assertNotEquals("unknown", Version.getGitRevision());
	}

	@Test
	public void testPluginReportsTheVersion() {
		Freechat plugin = new Freechat();
		assertEquals(Version.REAL_VERSION, plugin.getRealVersion());
		assertEquals(Version.MARKETING_VERSION + " (" + Version.getGitRevision() + ")",
			plugin.getVersion());
	}
}
