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
	private final long publishedTime;

	/**
	 * @param text See {@link TextRules#isValid(String, int)} with
	 *     {@link TextRules#MAX_TOPIC_BYTES}.
	 * @param time When the member set it, in seconds since 1970-01-01 UTC, 0 or more. It is
	 *     rounded down to the minute.
	 * @throws IllegalArgumentException If a value is not allowed.
	 */
	public Topic(String text, long time) {
		this(text, time, time);
	}

	/** @param publishedTime The time in the edition, which {@code time} replaces if it is too far
	 *     in the future: see {@link EditionDecoder#MAX_FUTURE_SECONDS}. */
	Topic(String text, long time, long publishedTime) {
		if(!TextRules.isValid(text, TextRules.MAX_TOPIC_BYTES))
			throw new IllegalArgumentException("Invalid topic: " + text);
		if(time < 0 || publishedTime < 0)
			throw new IllegalArgumentException("Negative time: " + time);
		this.text = text;
		this.time = Edition.roundDownToMinute(time);
		this.publishedTime = Edition.roundDownToMinute(publishedTime);
	}

	public String getText() {
		return text;
	}

	/** In seconds since 1970-01-01 UTC, a multiple of 60. */
	public long getTime() {
		return time;
	}

	/** Whether {@link #getTime()} is the time of reception, since the one in the edition was too
	 *  far in the future (section 6). It then says nothing of when the topic was set. */
	public boolean isTimeReplaced() {
		return time != publishedTime;
	}

	/**
	 * Whether this topic, of a later edition of the same member, repeats the previous one rather
	 * than being set again: it then keeps the moment it was first received (section 6). The same
	 * text with a time replaced again counts as repeated even if the time in the edition changed:
	 * otherwise a member could hold the topic of the room with a time always in the future.
	 */
	public boolean repeats(Topic previous) {
		return text.equals(previous.text) && (publishedTime == previous.publishedTime
			|| time == previous.time || isTimeReplaced());
	}

	/** Compares the text and {@link #getTime()}. */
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
