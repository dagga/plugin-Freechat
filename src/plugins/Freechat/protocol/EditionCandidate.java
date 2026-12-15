/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Everything which the next edition should hold, before {@link EditionEncoder} keeps what fits
 * in {@link Edition#MAX_BYTES}, in the filling order of section 4.1 of doc/protocol.md.
 *
 * The publisher fills it, for example:
 * <pre>
 * new EditionCandidate(room, now, Presence.HERE)
 * 	.setTopic(topic)
 * 	.setNewMessages(unpublished)
 * 	.setRepeatedMessages(lastTwoPublished)
 * 	.setSeen(seenIds);
 * </pre>
 * Not thread-safe.
 */
public final class EditionCandidate {

	private final RoomName room;
	private final long time;
	private final Presence presence;
	private Topic topic;
	private List<Message> newMessages = Collections.emptyList();
	private List<Message> repeatedMessages = Collections.emptyList();
	private List<String> seen = Collections.emptyList();

	/**
	 * @param time The time of the insert, in seconds since 1970-01-01 UTC. It is rounded down
	 *     to the minute.
	 */
	public EditionCandidate(RoomName room, long time, Presence presence) {
		if(room == null || presence == null)
			throw new NullPointerException();
		if(time < 0)
			throw new IllegalArgumentException("Negative time: " + time);
		this.room = room;
		this.time = time;
		this.presence = presence;
	}

	/** The topic, which every edition repeats once it is set (section 5), or null for none. */
	public EditionCandidate setTopic(Topic topic) {
		this.topic = topic;
		return this;
	}

	/**
	 * The messages not yet published, in strictly increasing numbers. The encoder keeps the
	 * oldest ones which fit, without gap: the others go into the next edition.
	 */
	public EditionCandidate setNewMessages(List<Message> messages) {
		Edition.checkIncreasingNumbers(messages);
		this.newMessages = Collections.unmodifiableList(new ArrayList<Message>(messages));
		return this;
	}

	/**
	 * The last messages of the previous editions to repeat (section 4.3: the last 2), in
	 * strictly increasing numbers, all lower than the numbers of the new messages. The encoder
	 * keeps the most recent ones which fit.
	 */
	public EditionCandidate setRepeatedMessages(List<Message> messages) {
		Edition.checkIncreasingNumbers(messages);
		this.repeatedMessages = Collections.unmodifiableList(new ArrayList<Message>(messages));
		return this;
	}

	/**
	 * The IDs of the members which the node sees present, in order of preference: the most
	 * recent arrivals first, then the others in turn (section 6.1). They must be valid and
	 * distinct. The list may be longer than {@link Edition#MAX_SEEN}: the encoder keeps the
	 * first ones which fit, at most {@link Edition#MAX_SEEN}.
	 */
	public EditionCandidate setSeen(List<String> seen) {
		Edition.checkSeen(seen);
		this.seen = Collections.unmodifiableList(new ArrayList<String>(seen));
		return this;
	}

	public RoomName getRoom() {
		return room;
	}

	public long getTime() {
		return time;
	}

	public Presence getPresence() {
		return presence;
	}

	public Topic getTopic() {
		return topic;
	}

	public List<Message> getNewMessages() {
		return newMessages;
	}

	public List<Message> getRepeatedMessages() {
		return repeatedMessages;
	}

	public List<String> getSeen() {
		return seen;
	}
}
