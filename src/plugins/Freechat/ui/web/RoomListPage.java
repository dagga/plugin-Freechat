/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.List;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.protocol.RoomName;

/**
 * The first page of Freechat: the rooms the user joined, with a button to leave each, a form to
 * join a room, and the status window, where the answers to these forms appear.
 */
final class RoomListPage implements PageToadlet.Handler {

	/** The most notices of the status window shown. */
	static final int MAX_STATUS_NOTICES = 20;

	private final ChatService service;
	private final EventLog log;
	private final Actions actions;
	private final String formPassword;

	RoomListPage(ChatService service, EventLog log, Actions actions, String formPassword) {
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
		String title = Text.get("Rooms.Title");
		try {
			ChatStatus status = Calls.await(service.getStatus());
			StatusBox.add(content, status, null);
		} catch(Calls.Failure e) {
			StatusBox.add(content, null, e);
		}

		List<Notice> notices = log.getNotices(null);
		if(!notices.isEmpty()) {
			HTMLNode box = Html.infobox(content, "infobox-normal", Text.get("Rooms.Messages"));
			HTMLNode lines = box.addChild("div", "class", "freechat-status-window");
			for(Notice notice : notices.subList(Math.max(0, notices.size() - MAX_STATUS_NOTICES),
					notices.size()))
				LogLines.notice(lines, notice, null);
		}

		HTMLNode rooms = Html.infobox(content, "infobox-normal", Text.get("Rooms.Joined"));
		try {
			List<RoomName> joined = Calls.await(service.getJoinedRooms());
			if(joined.isEmpty())
				rooms.addChild("p", Text.get("Rooms.None"));
			else
				joinedTable(rooms, joined);
		} catch(Calls.Failure e) {
			rooms.addChild("p", "class", "freechat-error", e.getMessage());
		}

		HTMLNode join = Html.infobox(content, "infobox-normal", Text.get("Rooms.JoinHeader"));
		HTMLNode form = Html.form(join, WebInterface.PATH, formPassword);
		Html.hidden(form, Actions.ACTION, Actions.JOIN);
		form.addChild("#", Text.get("Rooms.JoinLabel") + " ");
		form.addChild("input", new String[] { "type", "name", "size", "maxlength" },
			new String[] { "text", WebInterface.ROOM, "33",
				Integer.toString(RoomName.MAX_LENGTH + 1) });
		form.addChild("#", " ");
		Html.submit(form, Text.get("Rooms.Join"));
		join.addChild("p", Text.get("Rooms.JoinHelp",
			"max", Integer.toString(RoomName.MAX_LENGTH)));
		return new Page(title, content, 0);
	}

	private void joinedTable(HTMLNode parent, List<RoomName> joined) {
		HTMLNode table = parent.addChild("table", "class", "freechat-rooms");
		for(RoomName room : joined) {
			HTMLNode row = table.addChild("tr");
			row.addChild("td").addChild("a", "href", Html.roomPath(room), Html.channel(room));
			HTMLNode form = Html.form(row.addChild("td"), WebInterface.PATH, formPassword);
			Html.hidden(form, Actions.ACTION, Actions.PART);
			Html.hidden(form, WebInterface.ROOM, room.toString());
			Html.submit(form, Text.get("Rooms.Leave"));
		}
		parent.addChild("p", Text.get("Rooms.LeaveHelp"));
	}
}
