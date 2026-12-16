/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

/**
 * The answer to the script of the room page, which asks every few seconds what changed after
 * the seq it shows: {@code GET /Freechat/Events?room=lobby&after=42&session=7}. A small JSON
 * object:
 * <ul>
 * <li>{@code reload}: true if the page must reload, for example after the plugin restarted, the
 *     ignore list changed, or too much happened; nothing else is then given;</li>
 * <li>{@code seq}: the seq to ask after next time;</li>
 * <li>{@code lines}: the HTML of the new lines of the log, messages and notices, in the order
 *     of the events; the line of a message which changed state replaces the one with its ID,
 *     and is marked {@code data-update} so that the script drops it if it has none;</li>
 * <li>{@code topic}, {@code members}, {@code presence}: the HTML of these panes, anew.</li>
 * </ul>
 * The HTML is built and escaped by the node, as in the page: the script only inserts it.
 */
final class LiveUpdates {

	private final ChatService service;
	private final EventLog log;

	LiveUpdates(ChatService service, EventLog log) {
		this.service = service;
		this.log = log;
	}

	/** @return The JSON of the answer. */
	String get(Form query) {
		RoomName room;
		long after;
		long session;
		try {
			room = RoomName.parse(query.get(WebInterface.ROOM));
			after = Long.parseLong(query.get("after"));
			session = Long.parseLong(query.get("session"));
		} catch(IllegalArgumentException e) {
			return reload();
		}
		ChatStatus status;
		RoomView view;
		try {
			status = Calls.await(service.getStatus());
			view = Calls.await(service.getRoomView(room));
		} catch(Calls.Failure e) {
			// The room was left, or the service stops: the page tells it once reloaded.
			return reload();
		}
		if(status.getSession() != session || view.getSession() != session)
			return reload();
		EventLog.Updates updates = log.getUpdates(room, after);
		if(updates.reload)
			return reload();

		HTMLNode lines = new HTMLNode("div");
		for(EventLog.Entry entry : updates.entries) {
			if(entry.message != null) {
				HTMLNode line = LogLines.message(lines, entry.message);
				if(entry.update)
					line.addAttribute("data-update", "1");
			} else {
				LogLines.notice(lines, entry.notice, room);
			}
		}
		HTMLNode topic = new HTMLNode("span");
		RoomPage.topic(topic, view.getTopic());
		HTMLNode members = new HTMLNode("div");
		RoomPage.members(members, status, view);
		HTMLNode presence = new HTMLNode("div");
		RoomPage.presence(presence, status, view);

		return "{\"reload\":false,\"seq\":" + updates.seq
			+ ",\"lines\":" + Json.string(lines.generateChildren())
			+ ",\"topic\":" + Json.string(topic.generateChildren())
			+ ",\"members\":" + Json.string(members.generateChildren())
			+ ",\"presence\":" + Json.string(presence.generateChildren()) + "}";
	}

	private static String reload() {
		return "{\"reload\":true}";
	}
}
