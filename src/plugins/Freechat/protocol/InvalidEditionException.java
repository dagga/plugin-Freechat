/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

/**
 * Thrown by {@link EditionDecoder} for an edition which a node must drop, section 6 of
 * doc/protocol.md, "Validation". The message says which rule the edition breaks and is meant
 * for the log, which the specification requires.
 */
public final class InvalidEditionException extends Exception {

	private static final long serialVersionUID = 1L;

	/** The rule of section 6 which the edition breaks. */
	public enum Reason {
		/** Larger than {@link Edition#MAX_BYTES} once decompressed. */
		TOO_LARGE,
		/** Not a valid encoding, section 4.1, or a field of section 4.2 is missing or
		 *  malformed. */
		INVALID_ENCODING,
		/** {@code Version} is not {@link Edition#VERSION}. */
		UNSUPPORTED_VERSION,
		/** {@code Room} does not match the room of the key. */
		WRONG_ROOM,
		/** A message text breaks section 4.4, or the topic its limit of section 4.2. */
		INVALID_TEXT,
		/** The message numbers are not strictly increasing. */
		NUMBERS_NOT_INCREASING
	}

	private final Reason reason;

	InvalidEditionException(Reason reason, String detail) {
		super(reason + ": " + detail);
		this.reason = reason;
	}

	public Reason getReason() {
		return reason;
	}
}
