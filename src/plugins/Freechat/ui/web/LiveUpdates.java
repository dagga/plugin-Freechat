/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatException;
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
 *     room was left, the ignore list or the status changed, or too much happened; nothing else
 *     is then given;</li>
 * <li>{@code retry}: true if the service could not answer now, for example while it waits for
 *     the Web of Trust; the answer has the status 503, and the script asks again later, less
 *     and less often;</li>
 * <li>{@code seq}: the seq to ask after next time;</li>
 * <li>{@code lines}: the HTML of the new lines of the log, messages and notices, in the order
 *     of the events; the line of a message which changed state replaces the one with its ID,
 *     and is marked {@code data-update} so that the script drops it if it has none. The order
 *     of the events is the order of arrival: a page loaded anew shows the messages in
 *     {@link plugins.Freechat.chat.ChatMessage#DISPLAY_ORDER}, by time, where a message which
 *     arrived late may come earlier;</li>
 * <li>{@code renames}: the members whose name changed, {@code [{"id":..., "name":...}]}: the
 *     script changes the names with their ID as title;</li>
 * <li>{@code topic}, {@code members}, {@code presence}: the HTML of these panes, anew; left out
 *     when nothing happened.</li>
 * </ul>
 * The HTML is built and escaped by the node, as in the page: the script only inserts it.
 */
final class LiveUpdates {

	/** The answer when the page must reload. */
	static final String RELOAD = "{\"reload\":true}";
	/** The answer when the service cannot answer now, with the status 503. */
	static final String RETRY = "{\"retry\":true}";

	private final ChatService service;
	private final EventLog log;
	private final MemberScores scores;

	LiveUpdates(ChatService service, EventLog log, MemberScores scores) {
		this.service = service;
		this.log = log;
		this.scores = scores;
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
			return RELOAD;
		}
		ChatStatus status;
		try {
			status = Calls.await(service.getStatus());
		} catch(Calls.Failure e) {
			return failure(e);
		}
		if(status.getSession() != session)
			return RELOAD;
		EventLog.Updates updates = log.getUpdates(room, after, status.getEventSeq());
		if(updates.reload)
			return RELOAD;
		if(updates.entries.isEmpty() && updates.seq == after)
			return "{\"reload\":false,\"seq\":" + after + "}"; // Nothing happened.
		RoomView view;
		try {
			view = Calls.await(service.getRoomView(room));
		} catch(Calls.Failure e) {
			return failure(e);
		}
		if(view.getSession() != session)
			return RELOAD;

		HTMLNode lines = new HTMLNode("div");
		StringBuilder renames = new StringBuilder();
		for(EventLog.Entry entry : updates.entries) {
			if(entry.renamed != null) {
				renames.append(renames.length() > 0 ? "," : "").append("{\"id\":")
					.append(Json.string(entry.renamed.getID())).append(",\"name\":")
					.append(Json.string(Html.harmless(entry.renamed.getDisplayName(),
						Html.MAX_NAME_LENGTH)))
					.append('}');
			} else if(entry.message != null) {
				HTMLNode line = LogLines.message(lines, entry.message);
				if(entry.update)
					line.addAttribute("data-update", "1");
			} else if(!RoomPage.isOfIgnored(entry.notice, status.getIgnored())) {
				LogLines.notice(lines, entry.notice, room);
			}
		}
		HTMLNode topic = new HTMLNode("span");
		RoomPage.topic(topic, view.getTopic());
		HTMLNode members = new HTMLNode("div");
		RoomPage.members(members, status, view, scores);
		HTMLNode presence = new HTMLNode("div");
		RoomPage.presence(presence, status, view);

		return "{\"reload\":false,\"seq\":" + updates.seq
			+ ",\"lines\":" + Json.string(lines.generateChildren())
			+ ",\"renames\":[" + renames + "]"
			+ ",\"topic\":" + Json.string(topic.generateChildren())
			+ ",\"members\":" + Json.string(members.generateChildren())
			+ ",\"presence\":" + Json.string(presence.generateChildren()) + "}";
	}

	/**
	 * @return Reload if the page cannot come back: the room was left, or the plugin stops;
	 *     otherwise retry later, since a reload would fail as well.
	 */
	private static String failure(Calls.Failure e) {
		ChatException.Kind kind = e.getKind();
		if(kind == ChatException.Kind.NOT_JOINED || kind == ChatException.Kind.TERMINATED)
			return RELOAD;
		return RETRY;
	}
}
