/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.protocol.RoomName;

/**
 * Small pieces of HTML which the pages share. Every text goes through fred's {@link HTMLNode},
 * which escapes text and attribute values: nicknames, messages and topics come from the network
 * and may hold any markup. No raw HTML is ever added.
 */
final class Html {

	/** Starts a text isolated from the direction of what surrounds it, as {@code <bdi>}. */
	static final char FIRST_STRONG_ISOLATE = '\u2068';
	/** Ends the text which {@link #FIRST_STRONG_ISOLATE} started. */
	static final char POP_DIRECTIONAL_ISOLATE = '\u2069';

	/** The longest name of a member shown, in characters. */
	static final int MAX_NAME_LENGTH = 80;

	private Html() {}

	/**
	 * Adds a form which POSTs to the given path, with fred's form password, as
	 * {@code PluginRespirator.addFormChild()} does.
	 */
	static HTMLNode form(HTMLNode parent, String action, String formPassword) {
		HTMLNode form = parent.addChild("form",
			new String[] { "action", "method", "enctype", "accept-charset" },
			new String[] { action, "post", "multipart/form-data", "utf-8" });
		hidden(form, WebInterface.FORM_PASSWORD, formPassword);
		return form;
	}

	static void hidden(HTMLNode form, String name, String value) {
		form.addChild("input", new String[] { "type", "name", "value" },
			new String[] { "hidden", name, value });
	}

	static void submit(HTMLNode form, String label) {
		form.addChild("input", new String[] { "type", "value" }, new String[] { "submit", label });
	}

	/** Adds a fred infobox: a box with a header, of the given category. @return Its content. */
	static HTMLNode infobox(HTMLNode parent, String category, String header) {
		HTMLNode box = parent.addChild("div", "class", "infobox " + category);
		box.addChild("div", "class", "infobox-header", header);
		return box.addChild("div", "class", "infobox-content");
	}

	/** @return The path of the page of a room. */
	static String roomPath(RoomName room) {
		return WebInterface.ROOM_PATH + "?" + WebInterface.ROOM + "=" + room;
	}

	/** @return The room as IRC names it: {@code #room}. */
	static String channel(RoomName room) {
		return "#" + room;
	}

	/**
	 * The name of a member as shown, {@code nick|LXR1}, which the service made unique and safe.
	 * It is checked again here, as everything which comes from the network: the characters which
	 * could change the display of what follows, such as the controls and the Unicode direction
	 * overrides, are replaced, and a long name is shortened. The name is isolated between
	 * U+2068 and U+2069, the plain text form of {@code <bdi>}: a name written right to left
	 * cannot reorder the text around it.
	 */
	static String name(ChatMember member) {
		return FIRST_STRONG_ISOLATE + harmless(member.getDisplayName(), MAX_NAME_LENGTH)
			+ POP_DIRECTIONAL_ISOLATE;
	}

	/**
	 * @return The text with its controls and invisible characters replaced by U+FFFD, shortened
	 *     to the given number of characters followed by an ellipsis.
	 */
	static String harmless(String text, int maxLength) {
		StringBuilder result = new StringBuilder(Math.min(text.length(), maxLength + 1));
		for(int i = 0; i < text.length(); ) {
			if(result.length() >= maxLength) {
				result.append('\u2026');
				break;
			}
			int c = text.codePointAt(i);
			i += Character.charCount(c);
			if(Character.isISOControl(c) || isInvisible(Character.getType(c)))
				result.append('\ufffd');
			else
				result.appendCodePoint(c);
		}
		return result.toString();
	}

	private static boolean isInvisible(int type) {
		return type == Character.FORMAT || type == Character.LINE_SEPARATOR
			|| type == Character.PARAGRAPH_SEPARATOR || type == Character.SURROGATE
			|| type == Character.PRIVATE_USE || type == Character.UNASSIGNED;
	}

	/**
	 * Adds the name of a member in a {@code <bdi>}, isolated from the direction of the text
	 * around it, with its full ID as tooltip.
	 */
	static HTMLNode member(HTMLNode parent, ChatMember member) {
		return parent.addChild("bdi", new String[] { "class", "title" },
			new String[] { "freechat-nick", member.getID() },
			harmless(member.getDisplayName(), MAX_NAME_LENGTH));
	}

	/**
	 * Adds a time as {@code [21:03]}, in UTC, with the date and seconds as tooltip and the
	 * milliseconds in {@code data-time}, from which the script shows the local time.
	 */
	static HTMLNode time(HTMLNode parent, long millis) {
		return parent.addChild("span", new String[] { "class", "title", "data-time" },
			new String[] { "freechat-time", format("yyyy-MM-dd HH:mm:ss", millis) + " UTC",
				Long.toString(millis) },
			"[" + format("HH:mm", millis) + "]");
	}

	/** @return The time in UTC, in the given pattern of SimpleDateFormat. */
	static String format(String pattern, long millis) {
		SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.ROOT);
		format.setTimeZone(TimeZone.getTimeZone("UTC"));
		return format.format(new Date(millis));
	}
}
