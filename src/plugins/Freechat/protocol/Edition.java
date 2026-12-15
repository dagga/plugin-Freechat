/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The content of one edition of a member in a room, section 4 of doc/protocol.md. Immutable.
 *
 * An Edition is what was published or received: {@link EditionEncoder} creates one from the
 * content which fits in {@link #MAX_BYTES}, {@link EditionDecoder} from the bytes of a fetched
 * edition. Its constructor checks the rules which do not depend on the encoding: the
 * increasing message numbers and the {@code Seen} entries.
 */
public final class Edition {

	/** The value of the field {@code Version} which this code reads and writes. */
	public static final int VERSION = 1;

	/** Maximal size of an edition before compression, in bytes, section 4.1. */
	public static final int MAX_BYTES = 1024;

	/** Maximal number of {@code Seen.<j>} entries, section 4.2. */
	public static final int MAX_SEEN = 8;

	private final RoomName room;
	private final long time;
	private final Presence presence;
	private final Topic topic;
	private final List<Message> messages;
	private final List<String> seen;

	/**
	 * @param room The room of the USK which the edition is published under.
	 * @param time The time of the insert, in seconds since 1970-01-01 UTC, 0 or more. It is
	 *     rounded down to the minute.
	 * @param topic The topic, or null if the edition has none.
	 * @param messages In strictly increasing {@link Message#getNumber()}.
	 * @param seen At most {@link #MAX_SEEN} distinct valid IDs, see
	 *     {@link IdentityIds#isValid(String)}.
	 * @throws IllegalArgumentException If a value is not allowed.
	 */
	public Edition(RoomName room, long time, Presence presence, Topic topic,
			List<Message> messages, List<String> seen) {
		if(room == null || presence == null)
			throw new NullPointerException();
		if(time < 0)
			throw new IllegalArgumentException("Negative time: " + time);
		checkIncreasingNumbers(messages);
		if(seen.size() > MAX_SEEN)
			throw new IllegalArgumentException("More than " + MAX_SEEN + " Seen: " + seen.size());
		checkSeen(seen);
		this.room = room;
		this.time = roundDownToMinute(time);
		this.presence = presence;
		this.topic = topic;
		this.messages = Collections.unmodifiableList(new ArrayList<Message>(messages));
		this.seen = Collections.unmodifiableList(new ArrayList<String>(seen));
	}

	/** Throws if the numbers of the messages are not strictly increasing. */
	static void checkIncreasingNumbers(List<Message> messages) {
		for(int i = 1; i < messages.size(); i++) {
			if(messages.get(i).getNumber() <= messages.get(i - 1).getNumber()) {
				throw new IllegalArgumentException("Message numbers not increasing: "
					+ messages.get(i - 1).getNumber() + ", " + messages.get(i).getNumber());
			}
		}
	}

	/** Throws if an ID is invalid or appears twice. */
	static void checkSeen(List<String> seen) {
		Set<String> distinct = new HashSet<String>();
		for(String id : seen) {
			if(!IdentityIds.isValid(id))
				throw new IllegalArgumentException("Invalid identity ID: " + id);
			if(!distinct.add(id))
				throw new IllegalArgumentException("Identity ID listed twice: " + id);
		}
	}

	/**
	 * The time rounded down to the minute: the protocol publishes only such times (section 7.1),
	 * and a reader rounds down any other (section 6).
	 */
	public static long roundDownToMinute(long time) {
		return time - Math.floorMod(time, 60L);
	}

	/** Always {@link #VERSION}: an edition of another version is never decoded. */
	public int getVersion() {
		return VERSION;
	}

	public RoomName getRoom() {
		return room;
	}

	/** The time of the insert, in seconds since 1970-01-01 UTC, a multiple of 60. */
	public long getTime() {
		return time;
	}

	public Presence getPresence() {
		return presence;
	}

	/** The topic, or null if the edition has none. */
	public Topic getTopic() {
		return topic;
	}

	/** The messages, in increasing {@link Message#getNumber()}. Unmodifiable. */
	public List<Message> getMessages() {
		return messages;
	}

	/** The IDs of the members which the author's node sees present, in the order of the
	 *  edition. Unmodifiable. */
	public List<String> getSeen() {
		return seen;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof Edition))
			return false;
		Edition other = (Edition)o;
		return room.equals(other.room) && time == other.time && presence == other.presence
			&& (topic == null ? other.topic == null : topic.equals(other.topic))
			&& messages.equals(other.messages) && seen.equals(other.seen);
	}

	@Override
	public int hashCode() {
		int hash = room.hashCode();
		hash = hash * 31 + (int)(time ^ (time >>> 32));
		hash = hash * 31 + presence.hashCode();
		hash = hash * 31 + (topic == null ? 0 : topic.hashCode());
		hash = hash * 31 + messages.hashCode();
		return hash * 31 + seen.hashCode();
	}

	@Override
	public String toString() {
		return "Edition of #" + room + " at " + time + ", " + presence.getValue()
			+ (topic != null ? ", " + topic : "") + ", " + messages.size() + " messages, "
			+ seen.size() + " Seen";
	}
}
