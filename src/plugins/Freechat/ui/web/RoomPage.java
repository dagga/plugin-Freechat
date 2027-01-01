/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatException;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.ChatTopic;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

/**
 * The page of a room, laid out as an IRC client: the joined rooms on the left, the topic, the
 * log and the input line in the middle, the members present on the right.
 *
 * It works without JavaScript: the input line is a form, and the page has a link to reload it,
 * or to reload it every {@link #AUTO_REFRESH_SECONDS} seconds.
 */
final class RoomPage implements PageToadlet.Handler {

	/** How often the page reloads itself when the user asks it to. */
	static final int AUTO_REFRESH_SECONDS = 30;
	/**
	 * The most lines the script keeps in the log: as many as a page loaded anew shows, the
	 * oldest going first.
	 */
	static final int MAX_LINES = RoomView.MAX_MESSAGES + EventLog.MAX_NOTICES;

	private final ChatService service;
	private final EventLog log;
	private final Actions actions;
	private final String formPassword;
	private final MemberScores scores;

	RoomPage(ChatService service, EventLog log, Actions actions, String formPassword,
			MemberScores scores) {
		this.service = service;
		this.log = log;
		this.actions = actions;
		this.formPassword = formPassword;
		this.scores = scores;
	}

	@Override public Reply post(Form form) {
		return actions.post(form);
	}

	@Override public Page get(Form query) {
		HTMLNode content = new HTMLNode("div", "id", "freechat");
		RoomName room;
		try {
			room = RoomName.parse(query.get(WebInterface.ROOM));
		} catch(IllegalArgumentException e) {
			Html.infobox(content, "infobox-error", Text.get("Room.Invalid"))
				.addChild("p", e.getMessage());
			return new Page(Text.get("Room.Invalid"), content, 0);
		}
		boolean auto = "1".equals(query.get(Actions.AUTO));
		String title = Html.channel(room);

		ChatStatus status = null;
		try {
			status = Calls.await(service.getStatus());
		} catch(Calls.Failure e) {
			StatusBox.add(content, null, e);
			return new Page(title, content, 0);
		}
		StatusBox.add(content, status, null);

		List<RoomName> joined = status.getJoinedRooms();
		RoomView view;
		try {
			view = Calls.await(service.getRoomView(room));
		} catch(Calls.Failure e) {
			if(e.getKind() == ChatException.Kind.NOT_JOINED)
				notJoined(content, room);
			else
				Html.infobox(content, "infobox-error", title).addChild("p", e.getMessage());
			return new Page(title, content, 0);
		}

		HTMLNode layout = content.addChild("div", "id", "freechat-room");
		rooms(layout.addChild("div", "id", "freechat-rooms"), joined, room, auto);
		HTMLNode main = layout.addChild("div", "id", "freechat-main");
		HTMLNode header = main.addChild("div", "id", "freechat-header");
		topic(header.addChild("span", "id", "freechat-topic"), view.getTopic());
		header.addChild("#", " ");
		reloadLinks(header, room, auto);
		// The status is older than the view: an event between them, such as the end of a switch,
		// is in the view but not in the box at the top. The script asks from the older of the two,
		// and replaces the lines which come again.
		long seq = Math.min(status.getEventSeq(), view.getEventSeq());
		HTMLNode logNode = main.addChild("div",
			new String[] { "id", "data-room", "data-seq", "data-session", "data-events",
				"data-max-lines" },
			new String[] { "freechat-log", room.toString(), Long.toString(seq),
				Long.toString(view.getSession()), WebInterface.EVENTS_PATH,
				Integer.toString(MAX_LINES) });
		LogLines.add(logNode.addChild("div", "id", "freechat-lines"), view.getMessages(),
			notices(room, view.getEventSeq(), status.getIgnored()), room);
		input(main, room, auto);
		presence(main.addChild("div", "id", "freechat-presence"), status, view);
		// Out of the presence, which the script replaces: the script changes it once.
		timeNote(main);
		members(layout.addChild("div", "id", "freechat-members"), status, view, scores);
		return new Page(title, content, auto ? AUTO_REFRESH_SECONDS : 0, true);
	}

	/**
	 * @return The notices to show with a view: those of its events, and the local ones; none of
	 *     a member ignored, whose messages the view hides as well.
	 */
	private List<Notice> notices(RoomName room, long eventSeq, Set<ChatMember> ignored) {
		List<Notice> notices = new ArrayList<Notice>();
		for(Notice notice : log.getNotices(room)) {
			if((notice.isLocal() || notice.getSeq() <= eventSeq) && !isOfIgnored(notice, ignored))
				notices.add(notice);
		}
		return notices;
	}

	/** @return Whether the notice is about a member ignored: the room does not show it. */
	static boolean isOfIgnored(Notice notice, Set<ChatMember> ignored) {
		return notice.getMember() != null && ignored.contains(notice.getMember());
	}

	private void notJoined(HTMLNode content, RoomName room) {
		HTMLNode box = Html.infobox(content, "infobox-information", Html.channel(room));
		box.addChild("p", Text.get("Room.NotJoined", "room", Html.channel(room)));
		HTMLNode form = Html.form(box, WebInterface.ROOM_PATH, formPassword);
		Html.hidden(form, Actions.ACTION, Actions.JOIN);
		Html.hidden(form, WebInterface.ROOM, room.toString());
		Html.submit(form, Text.get("Room.Join", "room", Html.channel(room)));
		box.addChild("p").addChild("a", "href", WebInterface.PATH, Text.get("Room.AllRooms"));
	}

	private static void rooms(HTMLNode parent, List<RoomName> joined, RoomName current,
			boolean auto) {
		parent.addChild("strong", Text.get("Room.Rooms"));
		HTMLNode list = parent.addChild("ul");
		for(RoomName room : joined) {
			HTMLNode item = list.addChild("li");
			item.addChild("a", "href", Actions.roomLocation(room, auto), Html.channel(room));
			if(room.equals(current))
				item.addAttribute("class", "freechat-current");
		}
		parent.addChild("p").addChild("a", "href", WebInterface.PATH, Text.get("Room.JoinOther"));
	}

	/** The topic of the room, and who set it when. */
	static void topic(HTMLNode parent, ChatTopic topic) {
		if(topic == null || topic.getText().isEmpty()) {
			parent.addChild("span", "class", "freechat-notopic", Text.get("Room.NoTopic"));
		} else {
			parent.addChild("span", "class", "freechat-topic-text", topic.getText());
			parent.addChild("#", " ");
			HTMLNode by = parent.addChild("span", "class", "freechat-topic-by");
			by.addChild("#", Text.get("Room.TopicBy") + " ");
			Html.member(by, topic.getSetBy());
			by.addChild("#", " ");
			Html.time(by, topic.getTime());
		}
	}

	private static void reloadLinks(HTMLNode parent, RoomName room, boolean auto) {
		HTMLNode links = parent.addChild("span", "class", "freechat-reload");
		links.addChild("a", "href", Actions.roomLocation(room, auto), Text.get("Room.Reload"));
		links.addChild("#", " ");
		links.addChild("a", new String[] { "href", "id" },
			new String[] { Actions.roomLocation(room, !auto), "freechat-auto-refresh" },
			auto ? Text.get("Room.AutoOff")
				: Text.get("Room.AutoOn", "seconds", Integer.toString(AUTO_REFRESH_SECONDS)));
	}

	private void input(HTMLNode parent, RoomName room, boolean auto) {
		HTMLNode form = Html.form(parent, WebInterface.ROOM_PATH, formPassword);
		form.addAttribute("id", "freechat-input");
		Html.hidden(form, Actions.ACTION, Actions.SAY);
		Html.hidden(form, WebInterface.ROOM, room.toString());
		if(auto)
			Html.hidden(form, Actions.AUTO, "1");
		form.addChild("input", new String[] { "type", "name", "size", "maxlength", "autocomplete",
				"autofocus", "dir", "title" },
			new String[] { "text", Actions.LINE, "60", Integer.toString(Actions.MAX_LINE_CHARS),
				"off", "autofocus", "auto", Text.get("Room.Input.Title") });
		Html.submit(form, Text.get("Room.Send"));
	}

	/** The user's own presence in the room, and why it waits if it does. */
	static void presence(HTMLNode parent, ChatStatus status, RoomView view) {
		ChatMember self = status.getViewIdentity();
		String room = Html.channel(view.getRoom());
		String text;
		if(self == null) {
			parent.addChild("div", "class", "freechat-presence-absent",
				Text.get("Presence.NoIdentity"));
			return;
		}
		switch(view.getOwnPresence()) {
			case PRESENT:
				text = Text.get("Presence.Present", "room", room);
				break;
			case WAITING:
				text = status.isSwitching()
					? Text.get("Presence.WaitingSwitch",
						"time", Html.format("HH:mm", status.getSwitchTime()))
					: Text.get("Presence.WaitingStart");
				break;
			default:
				text = Text.get("Presence.Absent", "room", room);
		}
		HTMLNode line = parent.addChild("div", "class",
			"freechat-presence-" + view.getOwnPresence().name().toLowerCase(Locale.ROOT));
		Html.member(line, self);
		line.addChild("#", ": " + text);
	}

	/** Says in which time zone the times are: UTC, or local once the script changed them. */
	private static void timeNote(HTMLNode parent) {
		parent.addChild("div", new String[] { "id", "data-local" },
			new String[] { "freechat-time-note", Text.get("Room.TimesLocal") },
			Text.get("Room.TimesUTC"));
	}

	/** The members present: the user first, then the others by name, with their Scores. */
	static void members(HTMLNode parent, ChatStatus status, RoomView view,
			MemberScores scores) {
		List<ChatMember> members = new ArrayList<ChatMember>(view.getMembers());
		Collections.sort(members, new Comparator<ChatMember>() {
			@Override public int compare(ChatMember a, ChatMember b) {
				return a.getDisplayName().compareToIgnoreCase(b.getDisplayName());
			}
		});
		ChatMember self = status.getViewIdentity();
		boolean selfShown = self != null && view.getOwnPresence() != RoomView.OwnPresence.ABSENT;
		int count = members.size() + (selfShown ? 1 : 0);
		parent.addChild("strong", Text.get("Room.Members", "count", Integer.toString(count)));
		HTMLNode list = parent.addChild("ul");
		if(selfShown) {
			HTMLNode item = list.addChild("li", "class", "freechat-self");
			Html.member(item, self);
			item.addChild("#", " " + Text.get(view.getOwnPresence() == RoomView.OwnPresence.WAITING
				? "Room.SelfWaiting" : "Room.Self"));
		}
		for(ChatMember member : members) {
			HTMLNode item = list.addChild("li");
			Html.member(item, member);
			Integer score = scores.getScore(member.getID());
			if(score != null) {
				item.addChild("#", " ");
				item.addChild("span", new String[] { "class", "title" },
					new String[] { "freechat-score", Text.get("Room.Score.Title") },
					Text.get("Room.Score", "score", score.toString()));
			}
		}
	}
}
