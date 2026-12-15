/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The result of {@link EditionEncoder#encode(EditionCandidate)}: the bytes to insert, and what
 * of the candidate they hold, so that the publisher knows which new messages were published
 * and which must wait for the next edition. Immutable.
 */
public final class EncodedEdition {

	private final byte[] bytes;
	private final Edition edition;
	private final List<Message> newMessages;
	private final List<Message> repeatedMessages;

	EncodedEdition(byte[] bytes, Edition edition, List<Message> newMessages,
			List<Message> repeatedMessages) {
		this.bytes = bytes;
		this.edition = edition;
		this.newMessages = Collections.unmodifiableList(newMessages);
		this.repeatedMessages = Collections.unmodifiableList(repeatedMessages);
	}

	/** The edition in UTF-8, at most {@link Edition#MAX_BYTES}. A copy. */
	public byte[] getBytes() {
		return Arrays.copyOf(bytes, bytes.length);
	}

	/** The size of {@link #getBytes()}. */
	public int getLength() {
		return bytes.length;
	}

	/** What the bytes hold, as a reader decodes it. */
	public Edition getEdition() {
		return edition;
	}

	/** The new messages included: the oldest ones of the candidate, without gap. */
	public List<Message> getNewMessages() {
		return newMessages;
	}

	/** The repeated messages included: the most recent ones of the candidate. */
	public List<Message> getRepeatedMessages() {
		return repeatedMessages;
	}

	/** The {@code Seen} entries included: the first ones of the candidate. */
	public List<String> getSeen() {
		return edition.getSeen();
	}
}
