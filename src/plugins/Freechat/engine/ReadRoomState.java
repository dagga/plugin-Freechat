/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import plugins.Freechat.protocol.RoomName;

/**
 * What the node shows of a room at one moment, for example when a page is loaded or an IRC
 * client joins: see {@link RoomReader#getRoomState(RoomName)}. Immutable.
 */
public final class ReadRoomState {

	private final RoomName room;
	private final List<String> presentMembers;
	private final List<IncomingMessage> messages;
	private final IncomingTopic topic;
	private final boolean active;

	ReadRoomState(RoomName room, List<String> presentMembers, List<IncomingMessage> messages,
			IncomingTopic topic, boolean active) {
		this.room = room;
		this.presentMembers = Collections.unmodifiableList(new ArrayList<String>(presentMembers));
		this.messages = Collections.unmodifiableList(new ArrayList<IncomingMessage>(messages));
		this.topic = topic;
		this.active = active;
	}

	public RoomName getRoom() {
		return room;
	}

	/** The identity IDs of the other members present, the latest arrival first. No own
	 *  identity of the node is ever among them; ignored members are. */
	public List<String> getPresentMembers() {
		return presentMembers;
	}

	/**
	 * The last messages received, at most {@link RoomReader#MAX_KEPT_MESSAGES}, in the order in
	 * which they are shown: by time, then by reception. Without the messages of the members
	 * ignored now.
	 */
	public List<IncomingMessage> getMessages() {
		return messages;
	}

	/** The topic of the room, among the members not ignored, or null if none set one. Its
	 *  text is empty if the member who set it last cleared it. */
	public IncomingTopic getTopic() {
		return topic;
	}

	/** Whether a message was received or sent in the room in the last
	 *  {@link RoomReader#ACTIVE_ROOM_WINDOW} (doc/protocol.md section 6). */
	public boolean isActive() {
		return active;
	}
}
