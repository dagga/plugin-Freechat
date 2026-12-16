/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import plugins.Freechat.protocol.RoomName;

/** The topic of a room, as the user interfaces show it. Immutable. */
public final class ChatTopic {

	private final RoomName room;
	private final String text;
	private final ChatMember setBy;
	private final long time;

	/**
	 * @param text Empty if the member who set it last cleared it.
	 * @param time In ms since 1970: when it was set.
	 */
	public ChatTopic(RoomName room, String text, ChatMember setBy, long time) {
		if(room == null || text == null || setBy == null)
			throw new NullPointerException();
		this.room = room;
		this.text = text;
		this.setBy = setBy;
		this.time = time;
	}

	public RoomName getRoom() {
		return room;
	}

	/** @return The text, empty if the topic was cleared. */
	public String getText() {
		return text;
	}

	public ChatMember getSetBy() {
		return setBy;
	}

	/** @return In ms since 1970. */
	public long getTime() {
		return time;
	}

	@Override public boolean equals(Object o) {
		if(!(o instanceof ChatTopic))
			return false;
		ChatTopic other = (ChatTopic) o;
		return room.equals(other.room) && text.equals(other.text) && setBy.equals(other.setBy)
			&& time == other.time;
	}

	@Override public int hashCode() {
		return room.hashCode() * 31 + text.hashCode();
	}

	@Override public String toString() {
		return room + " topic by " + setBy + ": " + text;
	}
}
