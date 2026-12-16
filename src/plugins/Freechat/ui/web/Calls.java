/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import freenet.support.Logger;
import plugins.Freechat.chat.ChatException;

/**
 * Waits for the futures of the {@link plugins.Freechat.chat.ChatService} on the threads of
 * fred's web server, which may wait: a page needs the answer to show it. A failure becomes a
 * {@link Failure} with a text for the user.
 */
final class Calls {

	/** How long a page waits for the service. */
	static final long TIMEOUT_SECONDS = 10;

	/** A call of the service which failed, with what to tell the user. */
	static final class Failure extends Exception {

		private static final long serialVersionUID = 1L;

		private final ChatException.Kind kind;

		Failure(String userMessage, ChatException.Kind kind, Throwable cause) {
			super(userMessage, cause);
			this.kind = kind;
		}

		/** @return The kind of the ChatException, or null if the failure is not one. */
		ChatException.Kind getKind() {
			return kind;
		}
	}

	private Calls() {}

	/** @return The value of the future, once it completed. */
	static <T> T await(CompletableFuture<T> future) throws Failure {
		return await(future, TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
	}

	/**
	 * @param timeout In ms: after it, the call fails with a text which says that what it asked
	 *     may still happen, since the service does not cancel it.
	 * @return The value of the future, once it completed.
	 */
	static <T> T await(CompletableFuture<T> future, long timeout) throws Failure {
		try {
			return future.get(timeout, TimeUnit.MILLISECONDS);
		} catch(ExecutionException e) {
			throw failure(e.getCause());
		} catch(TimeoutException e) {
			throw new Failure(Text.get("Error.Timeout",
				"seconds", Long.toString(TimeUnit.MILLISECONDS.toSeconds(timeout))), null, e);
		} catch(InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new Failure(Text.get("Error.Interrupted"), null, e);
		}
	}

	/** @return The failure, with its text for the user, of what a future failed with. */
	static Failure failure(Throwable cause) {
		if(cause instanceof ChatException) {
			ChatException.Kind kind = ((ChatException) cause).getKind();
			String key = "Error." + kind.name();
			String message = Text.has(key) ? Text.get(key) : cause.getMessage();
			return new Failure(message, kind, cause);
		}
		if(cause instanceof IllegalArgumentException)
			return new Failure(Text.get("Error.Invalid", "reason", cause.getMessage()), null,
				cause);
		Logger.error(Calls.class, "Unexpected failure of the chat service", cause);
		return new Failure(Text.get("Error.Unexpected", "reason", String.valueOf(cause)), null,
			cause);
	}
}
