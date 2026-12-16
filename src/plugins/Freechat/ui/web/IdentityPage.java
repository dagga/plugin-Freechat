/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.List;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatOwnIdentity;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;

/**
 * The page to choose the identity with which the user chats, among the own identities of the
 * Web of Trust, see doc/protocol.md section 7.2. Only one is used at a time. It warns before a
 * switch: for 25 to 30 min the user reads but cannot write, and the previous identity sends no
 * leaving message. A switch needs a box ticked, which works without a script.
 *
 * It also enables Freechat for an identity, which publishes its Freechat context in the Web of
 * Trust: doing it well before a switch hides when the switch happens (section 7.3).
 */
final class IdentityPage implements PageToadlet.Handler {

	private final ChatService service;
	private final EventLog log;
	private final Actions actions;
	private final String formPassword;
	private final EventLog.Clock clock;

	IdentityPage(ChatService service, EventLog log, Actions actions, String formPassword,
			EventLog.Clock clock) {
		this.service = service;
		this.log = log;
		this.actions = actions;
		this.formPassword = formPassword;
		this.clock = clock;
	}

	@Override public Reply post(Form form) {
		return actions.post(form);
	}

	@Override public Page get(Form query) {
		HTMLNode content = new HTMLNode("div", "id", "freechat");
		String title = Text.get("Identity.Title");
		ChatStatus status;
		try {
			status = Calls.await(service.getStatus());
		} catch(Calls.Failure e) {
			StatusBox.add(content, null, e);
			return new Page(title, content, 0);
		}
		StatusBox.add(content, status, null);
		StatusBox.addMessages(content, log);

		HTMLNode current = Html.infobox(content, "infobox-normal", Text.get("Identity.Current"));
		if(status.getViewIdentity() == null) {
			current.addChild("p", Text.get("Identity.NoneYet"));
		} else {
			HTMLNode p = current.addChild("p", Text.get("Identity.InUse") + " ");
			Html.member(p, status.getViewIdentity());
		}
		if(status.isSwitching())
			switching(current, status);

		HTMLNode choose = Html.infobox(content, "infobox-normal", Text.get("Identity.Choose"));
		List<ChatOwnIdentity> identities;
		try {
			identities = Calls.await(service.getOwnIdentities());
		} catch(Calls.Failure e) {
			choose.addChild("p", "class", "freechat-error", e.getMessage());
			return new Page(title, content, 0);
		}
		if(identities.isEmpty()) {
			choose.addChild("p", Text.get("Identity.NoOwnIdentity"));
			return new Page(title, content, 0);
		}
		if(status.getViewIdentity() != null)
			warning(choose);
		HTMLNode table = choose.addChild("table", "class", "freechat-identities");
		HTMLNode header = table.addChild("tr");
		header.addChild("th", Text.get("Identity.Name"));
		header.addChild("th", Text.get("Identity.ID"));
		header.addChild("th", Text.get("Identity.Action"));
		for(ChatOwnIdentity identity : identities)
			row(table.addChild("tr"), identity, status);
		choose.addChild("p", Text.get("Identity.EnableHelp"));
		return new Page(title, content, 0);
	}

	/** The switch in progress: until when, and the way back. */
	private void switching(HTMLNode parent, ChatStatus status) {
		long minutes = Math.max(0, (status.getSwitchTime() - clock.now() + 59999) / 60000);
		parent.addChild("p", Text.get("Identity.Switching",
			"previous", Html.name(status.getPreviousIdentity()),
			"view", Html.name(status.getViewIdentity()),
			"time", Html.format("HH:mm", status.getSwitchTime()),
			"minutes", Long.toString(minutes)));
		HTMLNode form = Html.form(parent, WebInterface.IDENTITY_PATH, formPassword);
		Html.hidden(form, Actions.ACTION, Actions.USE);
		Html.hidden(form, Actions.IDENTITY, status.getPreviousIdentity().getID());
		Html.hidden(form, Actions.BACK, "1");
		Html.submit(form, Text.get("Identity.GoBack",
			"previous", Html.name(status.getPreviousIdentity())));
	}

	/** What a switch implies, before the buttons which start one. */
	private static void warning(HTMLNode parent) {
		HTMLNode box = Html.infobox(parent, "infobox-warning", Text.get("Identity.Warning"));
		HTMLNode list = box.addChild("ul");
		for(String key : new String[] { "Identity.Warning.Delay", "Identity.Warning.Queued",
				"Identity.Warning.NoLeaving", "Identity.Warning.Link", "Identity.Warning.Rooms",
				"Identity.Warning.Advice", "Identity.Warning.Why" })
			list.addChild("li", Text.get(key));
	}

	private void row(HTMLNode row, ChatOwnIdentity identity, ChatStatus status) {
		ChatMember member = identity.getMember();
		Html.member(row.addChild("td"), member);
		row.addChild("td", "class", "freechat-id", member.getID());
		HTMLNode cell = row.addChild("td");
		if(member.equals(status.getViewIdentity())) {
			cell.addChild("#", Text.get("Identity.Used"));
			return;
		}
		if(!identity.hasFreechatContext()) {
			HTMLNode form = Html.form(cell, WebInterface.IDENTITY_PATH, formPassword);
			Html.hidden(form, Actions.ACTION, Actions.ENABLE);
			Html.hidden(form, Actions.IDENTITY, member.getID());
			Html.submit(form, Text.get("Identity.Enable"));
			return;
		}
		HTMLNode form = Html.form(cell, WebInterface.IDENTITY_PATH, formPassword);
		Html.hidden(form, Actions.ACTION, Actions.USE);
		Html.hidden(form, Actions.IDENTITY, member.getID());
		if(Actions.isSwitch(status, member.getID())) {
			HTMLNode label = form.addChild("label");
			label.addChild("input", new String[] { "type", "name", "value" },
				new String[] { "checkbox", Actions.CONFIRM, "1" });
			label.addChild("#", " " + Text.get("Identity.Confirm") + " ");
			Html.submit(form, Text.get("Identity.SwitchTo"));
		} else if(status.isSwitching()) {
			Html.hidden(form, Actions.BACK, "1");
			Html.submit(form, Text.get("Identity.GoBack", "previous", Html.name(member)));
		} else {
			Html.submit(form, Text.get("Identity.Use"));
		}
	}
}
