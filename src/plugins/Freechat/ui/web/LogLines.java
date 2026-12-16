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
			classes += " freechat-own freechat-" + message.getState().name().toLowerCase();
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
			line.addChild("span", "class", "freechat-text", message.getText());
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
		Html.time(line, notice.getTime());
		line.addChild("#", " -!- " + text(notice, room));
		return line;
	}

	/** @return What a notice says, in plain text. */
	static String text(Notice notice, RoomName room) {
		String channel = room != null ? Html.channel(room) : "";
		String member = notice.getMember() != null ? Html.name(notice.getMember()) : "";
		switch(notice.getType()) {
			case JOINED:
				return Text.get("Notice.Joined", "member", member, "room", channel);
			case LEFT:
				return Text.get("Notice.Left." + notice.getDeparture().name(), "member", member,
					"room", channel);
			case TOPIC:
				if(notice.getText().isEmpty())
					return Text.get("Notice.TopicCleared", "member", member);
				return Text.get("Notice.Topic", "member", member, "topic", notice.getText());
			case PRESENCE:
				return Text.get("Notice.Presence." + notice.getPresence().name(), "room", channel);
			default:
				return notice.getText();
		}
	}
}
