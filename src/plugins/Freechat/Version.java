/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

import freenet.pluginmanager.FredPluginRealVersioned;
import freenet.pluginmanager.FredPluginVersioned;

/**
 * The version of this Freechat binary, as shown to fred by class {@link Freechat}:
 * - {@link #REAL_VERSION} for {@link FredPluginRealVersioned}, which fred compares to update
 *   plugins: it MUST be incremented on every release.
 * - {@link #MARKETING_VERSION} and {@link #getGitRevision()} for {@link FredPluginVersioned},
 *   shown on the "Plugins" page of the node.
 */
public final class Version {

	/** Incremented on every release. */
	public static final long REAL_VERSION = 1;

	/** The version told to the user. */
	public static final String MARKETING_VERSION = "0.1-dev";

	/** Name of the resource which the Gradle build generates, see build.gradle. */
	static final String PROPERTIES_RESOURCE = "Version.properties";

	private static final String GIT_REVISION = loadGitRevision();

	private Version() {}

	/**
	 * The output of "git describe --always --abbrev=4 --dirty" when Freechat was built, or
	 * "unknown" if the build did not record it.
	 */
	public static String getGitRevision() {
		return GIT_REVISION;
	}

	/** {@link #MARKETING_VERSION} followed by {@link #getGitRevision()}. */
	public static String getVersion() {
		return MARKETING_VERSION + " (" + GIT_REVISION + ")";
	}

	private static String loadGitRevision() {
		InputStream in = Version.class.getResourceAsStream(PROPERTIES_RESOURCE);
		if(in == null)
			return "unknown";
		try {
			try {
				Properties properties = new Properties();
				properties.load(in);
				String revision = properties.getProperty("git.revision", "").trim();
				return revision.isEmpty() ? "unknown" : revision;
			} finally {
				in.close();
			}
		} catch(IOException e) {
			return "unknown";
		}
	}
}
