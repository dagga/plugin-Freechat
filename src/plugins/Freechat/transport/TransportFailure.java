/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

/**
 * Why an insert or a fetch failed, reduced to what the room engine needs to decide what to do
 * next. The fred error behind it is only kept as text, for the log: the engine does not depend
 * on fred's error codes, and can be tested with fakes which create failures directly.
 */
public final class TransportFailure {

	/** What the room engine should do about a failure. */
	public enum Kind {
		/**
		 * The same request may succeed later: the node had too few peers, a peer was overloaded,
		 * an insert ran out of retries, the node had a local error such as a full temporary disk,
		 * or it stopped the request at its shutdown... The engine requests again at its usual
		 * interval, or inserts the same edition again.
		 */
		TRANSIENT,
		/**
		 * An insert found other data already under the key of the edition: the edition number is
		 * used, for example by an insert before a crash which the node did not record. The engine
		 * must insert at a later edition. Fetches never fail with this kind.
		 */
		COLLISION,
		/**
		 * Retrying cannot help: the data under the key is invalid or too big, or the key itself
		 * is invalid. For a fetch, the edition is dropped (doc/protocol.md section 6,
		 * "Validation").
		 */
		FATAL
	}

	private final Kind kind;

	private final String description;

	/**
	 * @param description What happened, for the log. Not shown to the user.
	 */
	public TransportFailure(Kind kind, String description) {
		if(kind == null)
			throw new NullPointerException("kind");
		this.kind = kind;
		this.description = description;
	}

	public Kind getKind() {
		return kind;
	}

	/** @return Whether the same request may succeed later, see {@link Kind#TRANSIENT}. */
	public boolean isTransient() {
		return kind == Kind.TRANSIENT;
	}

	public String getDescription() {
		return description;
	}

	@Override
	public String toString() {
		return kind + ": " + description;
	}
}
