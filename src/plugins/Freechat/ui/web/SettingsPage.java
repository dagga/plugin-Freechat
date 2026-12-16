/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.IOException;
import java.util.function.Supplier;

import freenet.support.HTMLNode;
import plugins.Freechat.ui.IrcSettings;
import plugins.Freechat.ui.IrcStatus;

/**
 * The settings of Freechat: whether the local IRC server runs, and its port. Saving applies
 * them at once, see {@link IrcSettingsControl}, and the page then shows whether the server
 * runs, see {@link IrcBox}.
 */
final class SettingsPage implements PageToadlet.Handler {

	/** The field of the checkbox which turns the IRC server on, "1" if checked. */
	static final String IRC_ENABLED = "ircEnabled";
	/** The field of the port of the IRC server. */
	static final String IRC_PORT = "ircPort";

	private final EventLog log;
	private final Actions actions;
	private final String formPassword;
	private final IrcSettingsControl irc;
	private final Supplier<IrcStatus> ircStatus;

	SettingsPage(EventLog log, Actions actions, String formPassword, IrcSettingsControl irc,
			Supplier<IrcStatus> ircStatus) {
		this.log = log;
		this.actions = actions;
		this.formPassword = formPassword;
		this.irc = irc;
		this.ircStatus = ircStatus;
	}

	/**
	 * Saves and applies the settings, then shows the page again with the outcome, as the server
	 * tells it once they are applied. A port which is not valid is refused, unless the server is
	 * turned off: the port in use is kept then.
	 */
	@Override public Reply post(Form form) {
		if(!actions.isFormPassword(form.get(WebInterface.FORM_PASSWORD)))
			return Reply.forbidden();
		Reply back = Reply.seeOther(WebInterface.SETTINGS_PATH);
		boolean enabled = "1".equals(form.get(IRC_ENABLED));
		int port = parsePort(form.get(IRC_PORT));
		if(port < 0 && !enabled)
			port = irc.getIrcSettings().getPort();
		if(port < 0) {
			log.addError(null, Text.get("Error.Port", "min", Integer.toString(IrcSettings.MIN_PORT),
				"max", Integer.toString(IrcSettings.MAX_PORT)));
			return back;
		}
		try {
			irc.setIrcSettings(new IrcSettings(enabled, port));
		} catch(IOException e) {
			log.addError(null, Text.get("Error.SettingsNotSaved", "reason", e.toString()));
			return back;
		}
		IrcStatus status = ircStatus.get();
		switch(status.getState()) {
			case RUNNING:
				log.addInfo(null, Text.get("Info.SettingsSaved"));
				break;
			case FAILED: {
				String error = Text.get("Error.SettingsPortFailed",
					"port", Integer.toString(status.getPort()), "reason", status.getReason());
				if(status.getPort() < IrcSettings.FIRST_UNPRIVILEGED_PORT)
					error += " " + IrcBox.privilegedPort();
				log.addError(null, error);
				break;
			}
			case DISABLED:
				log.addInfo(null, Text.get("Info.SettingsSavedOff"));
				break;
			default:
				log.addInfo(null, Text.get("Info.SettingsSavedLater"));
				break;
		}
		return back;
	}

	/**
	 * @param text The port as the user typed it, with or without spaces around it.
	 * @return The port, or -1 if it is not a number from {@link IrcSettings#MIN_PORT} to
	 *     {@link IrcSettings#MAX_PORT}.
	 */
	static int parsePort(String text) {
		String digits = text.trim();
		if(digits.isEmpty() || digits.length() > 5)
			return -1;
		for(int i = 0; i < digits.length(); i++) {
			char c = digits.charAt(i);
			if(c < '0' || c > '9')
				return -1;
		}
		int port = Integer.parseInt(digits);
		return port >= IrcSettings.MIN_PORT && port <= IrcSettings.MAX_PORT ? port : -1;
	}

	@Override public Page get(Form query) {
		HTMLNode content = new HTMLNode("div", "id", "freechat");
		StatusBox.addMessages(content, log);
		IrcBox.add(content, ircStatus.get(), false);

		IrcSettings settings = irc.getIrcSettings();
		HTMLNode box = Html.infobox(content, "infobox-normal", Text.get("Settings.Irc"));
		HTMLNode form = Html.form(box, WebInterface.SETTINGS_PATH, formPassword);
		HTMLNode enabled = form.addChild("p").addChild("label");
		if(settings.isEnabled()) {
			enabled.addChild("input", new String[] { "type", "name", "value", "checked" },
				new String[] { "checkbox", IRC_ENABLED, "1", "checked" });
		} else {
			enabled.addChild("input", new String[] { "type", "name", "value" },
				new String[] { "checkbox", IRC_ENABLED, "1" });
		}
		enabled.addChild("#", " " + Text.get("Settings.IrcEnabled"));
		HTMLNode port = form.addChild("p").addChild("label", Text.get("Settings.IrcPort") + " ");
		port.addChild("input", new String[] { "type", "name", "value", "size", "maxlength" },
			new String[] { "text", IRC_PORT, Integer.toString(settings.getPort()), "6", "5" });
		box.addChild("p", Text.get("Settings.PortHelp",
			"min", Integer.toString(IrcSettings.MIN_PORT),
			"max", Integer.toString(IrcSettings.MAX_PORT),
			"first", Integer.toString(IrcSettings.FIRST_UNPRIVILEGED_PORT),
			"default", Integer.toString(IrcSettings.DEFAULT_PORT)));
		box.addChild("p", Text.get("Settings.IrcHelp"));
		Html.submit(form, Text.get("Settings.Save"));
		return new Page(Text.get("Settings.Title"), content, 0);
	}
}
