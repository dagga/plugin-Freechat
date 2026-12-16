/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

/**
 * The topic which a member sets, the fields {@code Topic} and {@code TopicTime} of section 4.2
 * of doc/protocol.md. Immutable.
 *
 * The text follows the rules of a message text (section 4.4) with a limit of
 * {@link TextRules#MAX_TOPIC_BYTES}. It may be empty: this is how a member clears the topic,
 * since the topic of a room is the one with the latest time (section 6).
 */
public final class Topic {

	private final String text;
	private final long time;

	/**
	 * @param text See {@link TextRules#isValid(String, int)} with
	 *     {@link TextRules#MAX_TOPIC_BYTES}.
	 * @param time When the member set it, in seconds since 1970-01-01 UTC, 0 or more. It is
	 *     rounded down to the minute.
	 * @throws IllegalArgumentException If a value is not allowed.
	 */
	public Topic(String text, long time) {
		if(!TextRules.isValid(text, TextRules.MAX_TOPIC_BYTES))
			throw new IllegalArgumentException("Invalid topic: " + text);
		if(time < 0)
			throw new IllegalArgumentException("Negative time: " + time);
		this.text = text;
		this.time = Edition.roundDownToMinute(time);
	}

	public String getText() {
		return text;
	}

	/** In seconds since 1970-01-01 UTC, a multiple of 60. */
	public long getTime() {
		return time;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof Topic))
			return false;
		Topic other = (Topic)o;
		return text.equals(other.text) && time == other.time;
	}

	@Override
	public int hashCode() {
		return text.hashCode() * 31 + (int)(time ^ (time >>> 32));
	}

	@Override
	public String toString() {
		return "Topic at " + time + ": " + text;
	}
}
