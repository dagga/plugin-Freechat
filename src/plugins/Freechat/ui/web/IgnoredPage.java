/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatService;

/**
 * The page of the members the user ignores, on this node only: their messages and topics are
 * not shown. Each has a button to stop ignoring it, and a form ignores another, as
 * {@code /ignore} does in a room.
 */
final class IgnoredPage implements PageToadlet.Handler {

	private final ChatService service;
	private final EventLog log;
	private final Actions actions;
	private final String formPassword;

	IgnoredPage(ChatService service, EventLog log, Actions actions, String formPassword) {
		this.service = service;
		this.log = log;
		this.actions = actions;
		this.formPassword = formPassword;
	}

	@Override public Reply post(Form form) {
		return actions.post(form);
	}

	@Override public Page get(Form query) {
		HTMLNode content = new HTMLNode("div", "id", "freechat");
		String title = Text.get("Ignored.Title");
		StatusBox.addMessages(content, log);

		String target = query.get(Actions.TARGET);
		if(target != null && !target.trim().isEmpty())
			matches(content, target.trim());

		HTMLNode box = Html.infobox(content, "infobox-normal", Text.get("Ignored.Header"));
		box.addChild("p", Text.get("Ignored.Help"));
		try {
			List<ChatMember> ignored = new ArrayList<ChatMember>(
				Calls.await(service.getStatus()).getIgnored());
			Collections.sort(ignored, new Comparator<ChatMember>() {
				@Override public int compare(ChatMember a, ChatMember b) {
					return a.getDisplayName().compareToIgnoreCase(b.getDisplayName());
				}
			});
			if(ignored.isEmpty())
				box.addChild("p", Text.get("Ignored.None"));
			else
				table(box, ignored);
		} catch(Calls.Failure e) {
			box.addChild("p", "class", "freechat-error", e.getMessage());
		}

		HTMLNode add = Html.infobox(content, "infobox-normal", Text.get("Ignored.Add"));
		HTMLNode form = Html.form(add, WebInterface.IGNORED_PATH, formPassword);
		Html.hidden(form, Actions.ACTION, Actions.IGNORE);
		form.addChild("#", Text.get("Ignored.Target") + " ");
		form.addChild("input", new String[] { "type", "name", "size" },
			new String[] { "text", Actions.TARGET, "50" });
		form.addChild("#", " ");
		Html.submit(form, Text.get("Ignored.Ignore"));
		add.addChild("p", Text.get("Ignored.AddHelp"));
		return new Page(title, content, 0);
	}

	/** @return The page which shows the members which a target matches, to choose one. */
	static String matchesLocation(String target) {
		try {
			return WebInterface.IGNORED_PATH + "?" + Actions.TARGET + "="
				+ URLEncoder.encode(target, "UTF-8");
		} catch(UnsupportedEncodingException e) {
			throw new AssertionError(e); // UTF-8 is always supported.
		}
	}

	/**
	 * The members which a nickname or the start of an ID matches, each with a button which
	 * ignores it by its whole ID: the user sees whom it is before ignoring.
	 */
	private void matches(HTMLNode parent, String target) {
		HTMLNode box = Html.infobox(parent, "infobox-warning", Text.get("Ignored.Matches",
			"target", target));
		List<ChatMember> found;
		try {
			found = MemberMatcher.find(target,
				actions.candidates(Calls.await(service.getStatus())));
		} catch(Calls.Failure e) {
			box.addChild("p", "class", "freechat-error", e.getMessage());
			return;
		}
		if(found.isEmpty()) {
			box.addChild("p", Text.get("Error.NoMember", "target", target));
			return;
		}
		box.addChild("p", Text.get("Ignored.MatchesHelp"));
		HTMLNode table = box.addChild("table", "class", "freechat-matches");
		for(ChatMember member : found) {
			HTMLNode row = table.addChild("tr");
			Html.member(row.addChild("td"), member);
			row.addChild("td", "class", "freechat-id", member.getID());
			HTMLNode form = Html.form(row.addChild("td"), WebInterface.IGNORED_PATH,
				formPassword);
			Html.hidden(form, Actions.ACTION, Actions.IGNORE);
			Html.hidden(form, Actions.TARGET, member.getID());
			Html.submit(form, Text.get("Ignored.Ignore"));
		}
	}

	private void table(HTMLNode parent, List<ChatMember> ignored) {
		HTMLNode table = parent.addChild("table", "class", "freechat-ignored");
		for(ChatMember member : ignored) {
			HTMLNode row = table.addChild("tr");
			Html.member(row.addChild("td"), member);
			row.addChild("td", "class", "freechat-id", member.getID());
			HTMLNode form = Html.form(row.addChild("td"), WebInterface.IGNORED_PATH,
				formPassword);
			Html.hidden(form, Actions.ACTION, Actions.UNIGNORE);
			Html.hidden(form, Actions.IDENTITY, member.getID());
			Html.submit(form, Text.get("Ignored.Unignore"));
		}
	}
}
