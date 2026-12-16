/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.List;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatStatus;

/**
 * The box at the top of every page which tells what the user should know of Freechat as a
 * whole: no identity chosen, a switch of identity in progress, the problems of
 * {@link ChatStatus}, or that the service could not be asked. Nothing when all is well.
 */
final class StatusBox {

	/** The most notices of the status window shown. */
	static final int MAX_MESSAGES = 20;

	private StatusBox() {}

	/**
	 * Adds the last notices of the status window: the answers to the forms which are not about a
	 * room, such as joining a room or choosing an identity. Nothing if there is none.
	 */
	static void addMessages(HTMLNode parent, EventLog log) {
		List<Notice> notices = log.getNotices(null);
		if(notices.isEmpty())
			return;
		HTMLNode box = Html.infobox(parent, "infobox-normal", Text.get("Status.Messages"));
		HTMLNode lines = box.addChild("div", "class", "freechat-status-window");
		for(Notice notice : notices.subList(Math.max(0, notices.size() - MAX_MESSAGES),
				notices.size()))
			LogLines.notice(lines, notice, null);
	}

	/**
	 * @param status The status, or null if it could not be read.
	 * @param failure Why the status could not be read, or null.
	 */
	static void add(HTMLNode parent, ChatStatus status, Calls.Failure failure) {
		if(status == null) {
			String message = failure != null ? failure.getMessage() : Text.get("Error.Timeout");
			Html.infobox(parent, "infobox-error", Text.get("Status.Header"))
				.addChild("p", message);
			return;
		}
		if(status.getViewIdentity() == null) {
			HTMLNode box = Html.infobox(parent, "infobox-warning", Text.get("Status.Header"));
			HTMLNode p = box.addChild("p", Text.get("Status.NoIdentity") + " ");
			p.addChild("a", "href", WebInterface.IDENTITY_PATH, Text.get("Status.ChooseIdentity"));
		}
		if(status.isSwitching()) {
			HTMLNode box = Html.infobox(parent, "infobox-information", Text.get("Status.Header"));
			HTMLNode p = box.addChild("p", Text.get("Status.Switching",
				"previous", Html.name(status.getPreviousIdentity()),
				"view", Html.name(status.getViewIdentity()),
				"time", Html.format("HH:mm", status.getSwitchTime())) + " ");
			p.addChild("a", "href", WebInterface.IDENTITY_PATH, Text.get("Status.Details"));
		}
		if(!status.getProblems().isEmpty()) {
			HTMLNode list = Html.infobox(parent, "infobox-warning", Text.get("Status.Problems"))
				.addChild("ul");
			for(ChatStatus.Problem problem : status.getProblems())
				list.addChild("li", Text.get("Problem." + problem.name()));
		}
	}
}
