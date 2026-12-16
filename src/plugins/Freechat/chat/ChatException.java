/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

/**
 * Why the {@link ChatService} refused or could not do what an interface asked. The futures of
 * the service complete exceptionally with it; invalid arguments give IllegalArgumentException
 * instead.
 */
public final class ChatException extends Exception {

	private static final long serialVersionUID = 1L;

	public enum Kind {
		/** No identity is active yet: the user must choose one. */
		NO_ACTIVE_IDENTITY,
		/** A switch is pending: the identity may not publish until it completes. */
		SWITCH_PENDING,
		/** The room is not joined. */
		NOT_JOINED,
		/** The identity is not an own identity of the Web of Trust. */
		UNKNOWN_IDENTITY,
		/** The Web of Trust plugin does not answer. */
		WOT_UNAVAILABLE,
		/** The state files could not be written: nothing changed. */
		STORAGE_FAILURE,
		/** The plugin is stopping. */
		TERMINATED
	}

	private final Kind kind;

	public ChatException(Kind kind, String message) {
		super(message);
		if(kind == null)
			throw new NullPointerException();
		this.kind = kind;
	}

	public ChatException(Kind kind, String message, Throwable cause) {
		this(kind, message);
		initCause(cause);
	}

	public Kind getKind() {
		return kind;
	}
}
