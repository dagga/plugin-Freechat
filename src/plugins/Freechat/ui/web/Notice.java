/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.RoomView;

/**
 * A line of the log of a room which is not a message, as an IRC client shows them: a member
 * joined or left, the topic changed, the user's own presence changed, or the answer to a
 * command the user typed. Immutable; see {@link EventLog}.
 */
final class Notice {

	enum Type {
		/** {@link #getMember()} joined the room. */
		JOINED,
		/** {@link #getMember()} left the room, see {@link #getDeparture()}. */
		LEFT,
		/** {@link #getMember()} set the topic to {@link #getText()}, empty if cleared. */
		TOPIC,
		/**
		 * The topic shown is now {@link #getText()}, set by {@link #getMember()}, or none if the
		 * text is empty: not a change by a member now, but a topic set before the user joined,
		 * or an earlier topic shown again, because the user ignored or unignored a member, or
		 * one is no longer accepted.
		 */
		TOPIC_NOW,
		/** The user's own presence became {@link #getPresence()}. */
		PRESENCE,
		/** Information for the user: {@link #getText()}, for example the help. */
		INFO,
		/** An error for the user: {@link #getText()}, for example an unknown command. */
		ERROR
	}

	private final long seq;
	private final boolean local;
	private final long time;
	private final Type type;
	private final ChatMember member;
	private final ChatListener.Departure departure;
	private final RoomView.OwnPresence presence;
	private final String text;

	Notice(long seq, boolean local, long time, Type type, ChatMember member,
			ChatListener.Departure departure, RoomView.OwnPresence presence, String text) {
		this.seq = seq;
		this.local = local;
		this.time = time;
		this.type = type;
		this.member = member;
		this.departure = departure;
		this.presence = presence;
		this.text = text != null ? text : "";
	}

	/** @return The same notice, with the member as it is named now. */
	Notice withMember(ChatMember renamed) {
		return new Notice(seq, local, time, type, renamed, departure, presence, text);
	}

	/**
	 * @return The seq of the service's event which this notice shows; for a local notice, the seq
	 *     of the last event before it.
	 */
	long getSeq() {
		return seq;
	}

	/**
	 * @return Whether the notice comes from the web interface itself, INFO and ERROR, rather than
	 *     from an event of the service.
	 */
	boolean isLocal() {
		return local;
	}

	/** @return In ms since 1970, by the clock of the node. */
	long getTime() {
		return time;
	}

	Type getType() {
		return type;
	}

	/** @return The member of JOINED, LEFT, TOPIC and TOPIC_NOW, or null. */
	ChatMember getMember() {
		return member;
	}

	/** @return Why the member LEFT, or null. */
	ChatListener.Departure getDeparture() {
		return departure;
	}

	/** @return The new presence of PRESENCE, or null. */
	RoomView.OwnPresence getPresence() {
		return presence;
	}

	/** @return The topic of TOPIC, the text of INFO and ERROR; never null, may be empty. */
	String getText() {
		return text;
	}
}
