/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.IOException;

import plugins.Freechat.store.IrcSettings;

/**
 * The settings of the local IRC server, which the settings page shows and changes. The plugin
 * implements it: the web pages know nothing else of the server.
 */
public interface IrcSettingsControl {

	/** @return The settings in use. */
	IrcSettings getIrcSettings();

	/**
	 * Saves the settings and applies them at once: the server stops, and starts again on its
	 * new port if it is on. It may take a few seconds.
	 *
	 * @throws IOException If the settings cannot be saved; nothing changed then.
	 */
	void setIrcSettings(IrcSettings settings) throws IOException;
}
