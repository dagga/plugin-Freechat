/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.List;
import java.util.Locale;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.protocol.RoomName;

/**
 * The lines of the log of a room, in the spirit of IRC: {@code [21:03] <nick|LXR1> text} for a
 * message, {@code [21:03] * nick|LXR1 waves} for an action, {@code [21:03] -!- ...} for a
 * notice. The user's own messages show their state: greyed while queued, a mark once published,
 * the reason if they failed or perhaps failed.
 */
final class LogLines {

	private LogLines() {}

	/**
	 * Adds the messages and the notices, merged by time: a notice comes before the messages of
	 * a later time. Received messages have times rounded to the minute, and arrive later: a
	 * notice of the same minute comes after them.
	 *
	 * @param messages In {@link ChatMessage#DISPLAY_ORDER}.
	 * @param notices Oldest first.
	 */
	static void add(HTMLNode parent, List<ChatMessage> messages, List<Notice> notices,
			RoomName room) {
		int n = 0;
		for(ChatMessage message : messages) {
			while(n < notices.size() && notices.get(n).getTime() < message.getTime())
				notice(parent, notices.get(n++), room);
			message(parent, message);
		}
		while(n < notices.size())
			notice(parent, notices.get(n++), room);
	}

	/** @return The ID of the element of a message, by which the script replaces it. */
	static String id(ChatMessage message) {
		return "freechat-m" + message.getID();
	}

	/** Adds the line of a message. */
	static HTMLNode message(HTMLNode parent, ChatMessage message) {
		String classes = "freechat-line freechat-message";
		if(message.isOwn())
			classes += " freechat-own freechat-"
				+ message.getState().name().toLowerCase(Locale.ROOT);
		HTMLNode line = parent.addChild("div", new String[] { "class", "id" },
			new String[] { classes, id(message) });
		Html.time(line, message.getTime());
		line.addChild("#", " ");
		if(message.isAction()) {
			line.addChild("#", "* ");
			Html.member(line, message.getAuthor());
		} else {
			line.addChild("#", "<");
			Html.member(line, message.getAuthor());
			line.addChild("#", ">");
		}
		if(!message.getText().isEmpty()) {
			line.addChild("#", " ");
			line.addChild("span", new String[] { "class", "dir" },
				new String[] { "freechat-text", "auto" }, message.getText());
		}
		state(line, message);
		return line;
	}

	private static void state(HTMLNode line, ChatMessage message) {
		String text;
		String title = null;
		switch(message.getState()) {
			case QUEUED:
				text = Text.get("Message.Queued");
				title = Text.get("Message.Queued.Title");
				break;
			case PUBLISHED:
				text = Text.get("Message.Published");
				title = Text.get("Message.Published.Title");
				break;
			case FAILED:
				text = Text.get("Message.Failed", "reason", failure(message));
				break;
			case UNCERTAIN:
				text = Text.get("Message.Uncertain", "reason", failure(message));
				break;
			default:
				return;
		}
		line.addChild("#", " ");
		HTMLNode state = line.addChild("span", "class", "freechat-state", text);
		if(title != null)
			state.addAttribute("title", title);
	}

	private static String failure(ChatMessage message) {
		return message.getFailure() != null
			? Text.get("Failure." + message.getFailure().name()) : "";
	}

	/** Adds the line of a notice. */
	static HTMLNode notice(HTMLNode parent, Notice notice, RoomName room) {
		String classes = "freechat-line freechat-notice";
		if(notice.getType() == Notice.Type.ERROR)
			classes += " freechat-error";
		HTMLNode line = parent.addChild("div", "class", classes);
		// The script replaces a line by its ID rather than show it twice.
		if(!notice.isLocal())
			line.addAttribute("id", "freechat-n" + notice.getSeq());
		Html.time(line, notice.getTime());
		line.addChild("#", " -!- ");
		String key = key(notice);
		if(key == null) {
			line.addChild("#", notice.getText());
			return line;
		}
		// The name of the member in a <bdi>, with its ID as tooltip, and the topic isolated as
		// well, as in the other lines.
		List<String> parts = Text.parts(key);
		String[] parameters = parameters(notice, room, "");
		for(int i = 0; i < parts.size(); i++) {
			String part = parts.get(i);
			if(i % 2 == 0) {
				if(!part.isEmpty())
					line.addChild("#", part);
			} else if(part.equals("member") && notice.getMember() != null) {
				Html.member(line, notice.getMember());
			} else if(part.equals("topic")) {
				line.addChild("span", new String[] { "class", "dir" },
					new String[] { "freechat-topic-text", "auto" }, notice.getText());
			} else {
				String value = Text.parameter(part, parameters);
				line.addChild("#", value != null ? value : "${" + part + "}");
			}
		}
		return line;
	}

	/** @return What a notice says, in plain text. */
	static String text(Notice notice, RoomName room) {
		String key = key(notice);
		if(key == null)
			return notice.getText();
		String member = notice.getMember() != null ? Html.name(notice.getMember()) : "";
		return Text.get(key, parameters(notice, room, member));
	}

	/** @return The key of the text of a notice, or null if the notice has its own text. */
	private static String key(Notice notice) {
		switch(notice.getType()) {
			case JOINED:
				return "Notice.Joined";
			case LEFT:
				return "Notice.Left." + notice.getDeparture().name();
			case TOPIC:
				return notice.getText().isEmpty() ? "Notice.TopicCleared" : "Notice.Topic";
			case TOPIC_NOW:
				return notice.getMember() == null ? "Notice.TopicNone" : "Notice.TopicNow";
			case PRESENCE:
				return "Notice.Presence." + notice.getPresence().name();
			default:
				return null;
		}
	}

	private static String[] parameters(Notice notice, RoomName room, String member) {
		return new String[] { "member", member, "room", room != null ? Html.channel(room) : "",
			"topic", notice.getText() };
	}
}
