/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import freenet.support.HTMLNode;
import plugins.Freechat.ui.IrcStatus;

/**
 * The box which tells whether the local IRC server runs: where to connect an IRC client, or why
 * it does not run, such as a port used by another program or the user's choice.
 */
final class IrcBox {

	private IrcBox() {}

	/**
	 * @param status How the server runs, as the plugin tells it.
	 * @param linkToSettings Whether to link to the settings page, where the port is chosen.
	 */
	static void add(HTMLNode parent, IrcStatus status, boolean linkToSettings) {
		HTMLNode p;
		String port = Integer.toString(status.getPort());
		switch(status.getState()) {
			case RUNNING:
				p = Html.infobox(parent, "infobox-normal", Text.get("Irc.Header"))
					.addChild("p", Text.get("Irc.Running", "address", status.getAddress(),
						"port", port));
				break;
			case FAILED:
				p = Html.infobox(parent, "infobox-warning", Text.get("Irc.Header"))
					.addChild("p", Text.get("Irc.Failed", "port", port,
						"reason", status.getReason()));
				break;
			case DISABLED:
				p = Html.infobox(parent, "infobox-normal", Text.get("Irc.Header"))
					.addChild("p", Text.get("Irc.Disabled"));
				break;
			default:
				p = Html.infobox(parent, "infobox-normal", Text.get("Irc.Header"))
					.addChild("p", Text.get("Irc.Stopped"));
				break;
		}
		if(linkToSettings) {
			p.addChild("#", " ");
			p.addChild("a", "href", WebInterface.SETTINGS_PATH, Text.get("Irc.Settings"));
		}
	}
}
