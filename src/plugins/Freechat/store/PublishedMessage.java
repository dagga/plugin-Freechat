/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

/**
 * A message which an own identity published in a room, as {@link StateStore} keeps it: the
 * following editions repeat the last ones (protocol, section 4.3), including after a restart of
 * the node.
 *
 * Immutable.
 */
public final class PublishedMessage {

	private final long number;
	private final long time;
	private final String text;
	private final boolean action;

	/**
	 * @param number The number of the message in the room (protocol, section 4.3).
	 * @param time When it was sent, in milliseconds since 1970-01-01 UTC.
	 * @param text The text. It must not contain a line feed or a carriage return, which the state
	 *     files cannot hold (section 4.4 of the protocol forbids them anyway), nor a lone
	 *     surrogate, which UTF-8 cannot encode.
	 * @param action True for an IRC action ({@code /me}).
	 */
	public PublishedMessage(long number, long time, String text, boolean action) {
		if(number < 0)
			throw new IllegalArgumentException("Negative message number: " + number);
		StateStore.checkTime("message time", time);
		StateStore.checkValue("text", text, true);
		this.number = number;
		this.time = time;
		this.text = text;
		this.action = action;
	}

	public long getNumber() {
		return number;
	}

	/** In milliseconds since 1970-01-01 UTC. */
	public long getTime() {
		return time;
	}

	public String getText() {
		return text;
	}

	public boolean isAction() {
		return action;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof PublishedMessage))
			return false;
		PublishedMessage other = (PublishedMessage) o;
		return number == other.number && time == other.time && action == other.action
			&& text.equals(other.text);
	}

	@Override
	public int hashCode() {
		return (int) (number ^ (number >>> 32)) * 31 + text.hashCode();
	}

	@Override
	public String toString() {
		return "PublishedMessage[number=" + number + ", time=" + time + ", action=" + action
			+ ", text=" + text + "]";
	}
}
