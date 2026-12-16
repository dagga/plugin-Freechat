/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import plugins.Freechat.protocol.RoomName;

/**
 * What the user interfaces of Freechat, the web pages and the IRC server, can do and see: the
 * only API they use. Its implementation runs the room engine, see doc/protocol.md.
 *
 * Every method may be called from any thread and returns at once. The futures complete on the
 * engine's thread: a caller attaches its continuations with the {@code *Async} methods, or waits
 * with a timeout from its own thread, never from a {@link ChatListener}. They complete
 * exceptionally with a {@link ChatException} when the service refuses, with an
 * IllegalArgumentException for an invalid argument.
 */
public interface ChatService {

	/** @return The state of Freechat as a whole. */
	CompletableFuture<ChatStatus> getStatus();

	/**
	 * @return The own identities of the Web of Trust which the user may choose from, with their
	 *     nicknames. Fails with WOT_UNAVAILABLE if the Web of Trust does not answer.
	 */
	CompletableFuture<List<ChatMember>> getOwnIdentities();

	/**
	 * Makes the identity the active one: at once if none was active, otherwise by a switch, which
	 * takes 25 to 30 min during which the user reads with the new identity but cannot write, see
	 * doc/protocol.md section 7.2. Choosing the active identity again cancels a pending switch.
	 * Adds the Freechat context to the identity in the Web of Trust.
	 *
	 * @return The status once the change is recorded.
	 */
	CompletableFuture<ChatStatus> setActiveIdentity(String identityID);

	/** @return The rooms the user joined, in name order. */
	CompletableFuture<List<RoomName>> getJoinedRooms();

	/** Joins a room. Does nothing if it is joined already. */
	CompletableFuture<Void> join(RoomName room);

	/** Leaves a room, which publishes a leaving edition. Does nothing if it is not joined. */
	CompletableFuture<Void> part(RoomName room);

	/**
	 * Writes a message. The text is sanitized and, if it is too long, split into several
	 * messages, as {@link plugins.Freechat.protocol.TextRules#toMessageTexts(String)} does.
	 *
	 * @param action Whether it is an action, {@code /me} in IRC.
	 * @return The messages queued, in order; also given to the listeners by messageAdded().
	 */
	CompletableFuture<List<ChatMessage>> sendMessage(RoomName room, String text, boolean action);

	/** Sets the topic of a room; an empty text clears it. */
	CompletableFuture<Void> setTopic(RoomName room, String text);

	/** @return What to show of a joined room. Fails with NOT_JOINED otherwise. */
	CompletableFuture<RoomView> getRoomView(RoomName room);

	/** @return The IDs of the members the user ignores: their messages are not shown. */
	CompletableFuture<Set<String>> getIgnored();

	/** Ignores a member: its messages and topics are no longer shown. Local only. */
	CompletableFuture<Void> ignore(String identityID);

	/** Stops ignoring a member. */
	CompletableFuture<Void> unignore(String identityID);

	/** @return What is known of a member, from the Web of Trust. Never fails for a valid ID. */
	CompletableFuture<ChatMember> getMember(String identityID);

	/** Adds a listener; it gets the events which happen after this returns. */
	void addListener(ChatListener listener);

	void removeListener(ChatListener listener);
}
