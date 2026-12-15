/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

/**
 * The failure of a request to the Web of Trust plugin, see {@link WoTClient}.
 *
 * A single exception type with a {@link Kind} rather than one class per failure: the callers of
 * {@link WoTClient} receive it through a future, where a switch on the kind is simpler than a
 * chain of instanceof checks.
 */
public final class WoTException extends Exception {

	private static final long serialVersionUID = 1L;

	/** Why the request failed. */
	public enum Kind {
		/** WoT is not loaded in the node. Retrying later may succeed. */
		NOT_LOADED,
		/** The connection to WoT was closed while sending, usually because WoT was unloaded. */
		DISCONNECTED,
		/** WoT did not reply in time. It may be busy, for example computing scores. */
		TIMEOUT,
		/**
		 * The request was not sent: WoT did not reply yet to an earlier request which timed
		 * out, so it is likely busy, and each request sent meanwhile would keep a thread of
		 * fred waiting. Retrying later may succeed.
		 */
		BUSY,
		/** WoT does not know the identity which the request is about, or its ID is invalid. */
		UNKNOWN_IDENTITY,
		/**
		 * The own identity of the request, the one whose point of view is asked, is not an own
		 * identity in WoT: unknown, deleted, or the identity of somebody else. Or its ID is
		 * invalid.
		 */
		UNKNOWN_OWN_IDENTITY,
		/** WoT replied with an error. */
		ERROR,
		/** WoT replied with a message which Freechat does not understand. */
		BAD_REPLY,
		/** The {@link WoTClient} was terminated. */
		TERMINATED
	}

	private final Kind kind;

	public WoTException(Kind kind, String message) {
		super(kind + ": " + message);
		this.kind = kind;
	}

	public WoTException(Kind kind, String message, Throwable cause) {
		super(kind + ": " + message, cause);
		this.kind = kind;
	}

	public Kind getKind() {
		return kind;
	}
}
