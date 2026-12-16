/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import plugins.Freechat.protocol.TextRules;

/**
 * The topic which an own identity set in a room, as {@link StateStore} keeps it: every later
 * edition of the identity in the room repeats it (protocol, section 5), including after a
 * restart of the node.
 *
 * Immutable.
 */
public final class OwnTopic {

	private final String text;
	private final long time;

	/**
	 * @param text The text, with the rules of {@link TextRules#isValid(String, int)} and at most
	 *     {@link TextRules#MAX_TOPIC_BYTES} bytes of UTF-8. It may be empty: the identity cleared
	 *     the topic, which its editions must still repeat.
	 * @param time When the identity set it, in milliseconds since 1970-01-01 UTC, unrounded. The
	 *     engine publishes it as {@code TopicTime}, in seconds rounded down to the minute.
	 * @throws IllegalArgumentException If a value is not allowed.
	 */
	public OwnTopic(String text, long time) {
		if(!TextRules.isValid(text, TextRules.MAX_TOPIC_BYTES))
			throw new IllegalArgumentException("Invalid topic: " + text);
		StateStore.checkTime("topic time", time);
		this.text = text;
		this.time = time;
	}

	public String getText() {
		return text;
	}

	/** In milliseconds since 1970-01-01 UTC. */
	public long getTime() {
		return time;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof OwnTopic))
			return false;
		OwnTopic other = (OwnTopic) o;
		return time == other.time && text.equals(other.text);
	}

	@Override
	public int hashCode() {
		return text.hashCode() * 31 + (int) (time ^ (time >>> 32));
	}

	@Override
	public String toString() {
		return "OwnTopic[time=" + time + ", text=" + text + "]";
	}
}
