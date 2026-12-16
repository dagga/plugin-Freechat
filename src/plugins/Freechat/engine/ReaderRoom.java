/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import plugins.Freechat.protocol.RoomName;

/**
 * What {@link RoomReader} keeps of one room which the user is in: the members it reads, the
 * last messages and the topics. Touched only on the executor's thread.
 */
final class ReaderRoom {

	final RoomName name;

	/** By identity ID. */
	final Map<String, ReaderMember> members = new HashMap<String, ReaderMember>();

	/** The last messages, in the order in which they are shown. */
	final List<IncomingMessage> messages = new ArrayList<IncomingMessage>();

	/** The latest topic of each member which set one, by identity ID. */
	final Map<String, IncomingTopic> topics = new HashMap<String, IncomingTopic>();

	/** The topic of the room as last told to the listener, or null. */
	IncomingTopic topic;

	/** When a message was last received or sent, or {@link ReaderMember#NONE}. */
	long lastActivity = ReaderMember.NONE;

	ReaderRoom(RoomName name) {
		this.name = name;
	}

	/** Adds a message at its place in the order of display, and keeps at most maxKept. */
	void addMessage(IncomingMessage message, int maxKept) {
		int index = messages.size();
		while(index > 0 && message.isBefore(messages.get(index - 1)))
			index--;
		messages.add(index, message);
		while(messages.size() > maxKept)
			messages.remove(0);
	}

	/** The present members, the latest arrival first. */
	List<ReaderMember> presentMembers() {
		List<ReaderMember> present = new ArrayList<ReaderMember>();
		for(ReaderMember member : members.values()) {
			if(member.present)
				present.add(member);
		}
		present.sort((a, b) -> Long.compare(b.arrivalSequence, a.arrivalSequence));
		return present;
	}

	void cancelAll() {
		for(ReaderMember member : members.values()) {
			member.removed = true;
			member.cancelAll();
		}
	}
}
