/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import freenet.pluginmanager.FredPlugin;
import freenet.pluginmanager.FredPluginRealVersioned;
import freenet.pluginmanager.FredPluginThreadless;
import freenet.pluginmanager.FredPluginVersioned;
import freenet.pluginmanager.PluginRespirator;
import freenet.support.Logger;

/**
 * The main class of the plugin, loaded by fred from the manifest attribute "Plugin-Main-Class".
 *
 * Freechat does nothing yet: this is the skeleton which the WoT client, the transport and the
 * local IRC server will be added to, see the epic, issue #1.
 */
public final class Freechat implements FredPlugin, FredPluginThreadless, FredPluginVersioned,
		FredPluginRealVersioned {

	private volatile PluginRespirator pluginRespirator;

	/** Called by fred when the plugin is loaded. As a {@link FredPluginThreadless} it must return
	 *  quickly: the work happens in callbacks and in threads of the plugin's own. */
	@Override
	public void runPlugin(PluginRespirator pr) {
		pluginRespirator = pr;
		Logger.normal(this, "Freechat " + getVersion() + " started.");
	}

	/** Called by fred when the plugin is unloaded, including when the node shuts down. */
	@Override
	public void terminate() {
		pluginRespirator = null;
		Logger.normal(this, "Freechat terminated.");
	}

	@Override
	public String getVersion() {
		return Version.getVersion();
	}

	@Override
	public long getRealVersion() {
		return Version.REAL_VERSION;
	}
}
