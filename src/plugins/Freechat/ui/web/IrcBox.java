/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import freenet.support.HTMLNode;
import plugins.Freechat.ui.IrcSettings;
import plugins.Freechat.ui.IrcStatus;

/**
 * The box which tells whether the local IRC server runs: where to connect an IRC client, or why
 * it does not run, such as a port used by another program or the user's choice. It also tells
 * when the saved settings could not be read, so that the defaults are in use.
 */
final class IrcBox {

	private IrcBox() {}

	/**
	 * @param status How the server runs, as the plugin tells it.
	 * @param linkToSettings Whether to link to the settings page, where the port is chosen.
	 */
	static void add(HTMLNode parent, IrcStatus status, boolean linkToSettings) {
		boolean warning = status.getState() == IrcStatus.State.FAILED
			|| status.getSettingsProblem() != null;
		HTMLNode box = Html.infobox(parent, warning ? "infobox-warning" : "infobox-normal",
			Text.get("Irc.Header"));
		String port = Integer.toString(status.getPort());
		HTMLNode p;
		switch(status.getState()) {
			case RUNNING:
				p = box.addChild("p", Text.get("Irc.Running", "address", status.getAddress(),
					"port", port));
				break;
			case FAILED:
				// The reason comes from the system, in its words: the hint depends on the port.
				p = box.addChild("p", Text.get("Irc.Failed", "port", port,
					"reason", status.getReason()) + " "
					+ (status.getPort() < IrcSettings.FIRST_UNPRIVILEGED_PORT ? privilegedPort()
						: Text.get("Irc.PortInUse")));
				break;
			case DISABLED:
				p = box.addChild("p", Text.get("Irc.Disabled"));
				break;
			default:
				p = box.addChild("p", Text.get("Irc.Stopped"));
				break;
		}
		if(status.getSettingsProblem() != null) {
			box.addChild("p", Text.get("Irc.SettingsProblem",
				"reason", status.getSettingsProblem()));
		}
		if(linkToSettings) {
			p.addChild("#", " ");
			p.addChild("a", "href", WebInterface.SETTINGS_PATH, Text.get("Irc.Settings"));
		}
	}

	/** @return Why a port below 1024 may not open. */
	static String privilegedPort() {
		return Text.get("Irc.PrivilegedPort",
			"first", Integer.toString(IrcSettings.FIRST_UNPRIVILEGED_PORT));
	}
}
