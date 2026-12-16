/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.List;
import java.util.function.Supplier;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.ui.IrcStatus;

/**
 * The first page of Freechat: the rooms the user joined, with a button to leave each, a form to
 * join a room, and the status window, where the answers to these forms appear. At its end, whether
 * the local IRC server runs, see {@link IrcBox}.
 */
final class RoomListPage implements PageToadlet.Handler {

	private final ChatService service;
	private final EventLog log;
	private final Actions actions;
	private final String formPassword;
	private final Supplier<IrcStatus> ircStatus;

	RoomListPage(ChatService service, EventLog log, Actions actions, String formPassword,
			Supplier<IrcStatus> ircStatus) {
		this.service = service;
		this.log = log;
		this.actions = actions;
		this.formPassword = formPassword;
		this.ircStatus = ircStatus;
	}

	@Override public Reply post(Form form) {
		return actions.post(form);
	}

	@Override public Page get(Form query) {
		HTMLNode content = new HTMLNode("div", "id", "freechat");
		String title = Text.get("Rooms.Title");
		ChatStatus status = null;
		try {
			status = Calls.await(service.getStatus());
			StatusBox.add(content, status, null);
		} catch(Calls.Failure e) {
			StatusBox.add(content, null, e);
		}

		StatusBox.addMessages(content, log);

		HTMLNode rooms = Html.infobox(content, "infobox-normal", Text.get("Rooms.Joined"));
		if(status == null)
			rooms.addChild("p", "class", "freechat-error", Text.get("Rooms.Unknown"));
		else if(status.getJoinedRooms().isEmpty())
			rooms.addChild("p", Text.get("Rooms.None"));
		else
			joinedTable(rooms, status.getJoinedRooms());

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
		IrcBox.add(content, ircStatus.get(), true);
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
