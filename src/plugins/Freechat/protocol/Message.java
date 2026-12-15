/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

/**
 * A message as it is published in an edition, the fields {@code Message.<i>.*} of section 4.2
 * of doc/protocol.md. Immutable.
 *
 * The time is rounded down to the minute when the object is created, so that a message never
 * holds a time more precise than the one published (section 7.1: a time precise to the second
 * would reveal the clock skew of the node).
 */
public final class Message {

	private final long number;
	private final long time;
	private final String text;
	private final boolean action;

	/**
	 * @param number The number of the message in the room for its author, section 4.3: 0 or
	 *     more.
	 * @param time When the author sent it, in seconds since 1970-01-01 UTC, 0 or more. It is
	 *     rounded down to the minute.
	 * @param text A text which follows section 4.4, see
	 *     {@link TextRules#isValid(String, int)} with {@link TextRules#MAX_MESSAGE_BYTES}.
	 * @param action True for an IRC {@code /me}.
	 * @throws IllegalArgumentException If a value is not allowed.
	 */
	public Message(long number, long time, String text, boolean action) {
		if(number < 0)
			throw new IllegalArgumentException("Negative message number: " + number);
		if(time < 0)
			throw new IllegalArgumentException("Negative time: " + time);
		if(!TextRules.isValid(text, TextRules.MAX_MESSAGE_BYTES))
			throw new IllegalArgumentException("The text breaks section 4.4: " + text);
		this.number = number;
		this.time = Edition.roundDownToMinute(time);
		this.text = text;
		this.action = action;
	}

	public long getNumber() {
		return number;
	}

	/** In seconds since 1970-01-01 UTC, a multiple of 60. */
	public long getTime() {
		return time;
	}

	public String getText() {
		return text;
	}

	/** True for an IRC {@code /me}. */
	public boolean isAction() {
		return action;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof Message))
			return false;
		Message other = (Message)o;
		return number == other.number && time == other.time && text.equals(other.text)
			&& action == other.action;
	}

	@Override
	public int hashCode() {
		return ((int)(number ^ (number >>> 32)) * 31 + (int)(time ^ (time >>> 32))) * 31
			+ text.hashCode() + (action ? 1 : 0);
	}

	@Override
	public String toString() {
		return "Message " + number + " at " + time + (action ? " (action)" : "") + ": " + text;
	}
}
