/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import plugins.Freechat.protocol.RoomName;

/**
 * What the user interfaces of Freechat, the web pages and the IRC server, can do and see: the
 * only API they use. Its implementation runs the room engine, see doc/protocol.md.
 *
 * <b>Threads.</b> Every method may be called from any thread and returns at once; a null
 * argument throws NullPointerException at once. The futures complete on the service's event
 * thread, the one which calls the {@link ChatListener}s, in order with the events: a future
 * completes after the events which its call caused. A caller attaches its continuations with the
 * {@code *Async} methods, or waits with a timeout from its own thread, never from a listener.
 * When the plugin stops, every pending future fails with TERMINATED.
 *
 * <b>Failures.</b> The futures complete exceptionally with a {@link ChatException}, whose kinds
 * each method lists, or with an IllegalArgumentException for an invalid argument. Any method may
 * fail with TERMINATED, and those which need the Web of Trust or the active identity with
 * NOT_READY while the service starts.
 *
 * <b>Anonymity.</b> Presence in a room is tied to the node, not to an interface (doc/protocol.md
 * section 7.1): an interface never parts a room because a browser page closes or an IRC client
 * disconnects. Only an explicit request of the user parts.
 *
 * <b>Rooms left and joined again.</b> The engine may still report on a room after it was left:
 * the outcome of the user's last messages, the leaving edition, a late read. Dropping the
 * engine's events of a room's previous membership is the service's job, not the interfaces':
 * after roomLeft it gives only those which {@link ChatListener} lists. A room which is joined
 * again while its leaving edition is inserted is a new membership: it gets roomJoined at once,
 * and its presence may then go to ABSENT, once the leaving edition is out, then to WAITING.
 */
public interface ChatService {

	/**
	 * @return The state of Freechat as a whole, one consistent snapshot: identities, switch,
	 *     problems, joined rooms and ignored members, at its {@link ChatStatus#getEventSeq()}.
	 */
	CompletableFuture<ChatStatus> getStatus();

	/**
	 * @return The own identities of the Web of Trust, with whether each has the Freechat
	 *     context. Fails with WOT_UNAVAILABLE.
	 */
	CompletableFuture<List<ChatOwnIdentity>> getOwnIdentities();

	/**
	 * Adds the Freechat context to an own identity, in the Web of Trust: other nodes then follow
	 * it. The edition of the identity which carries the context is public and dated: doing it well
	 * before switching to the identity keeps it from showing when the switch happened, see
	 * doc/protocol.md section 7.3. The interfaces explain this to the user.
	 *
	 * Fails with UNKNOWN_IDENTITY or WOT_UNAVAILABLE.
	 */
	CompletableFuture<Void> addFreechatContext(String identityID);

	/**
	 * Chooses the identity with which the user chats, see doc/protocol.md section 7.2. If no
	 * identity has published yet, it is used at once. Otherwise this starts a switch: the
	 * user reads with the new identity at once, but no identity publishes until the switch
	 * completes, 25 min plus a random 0 to 5 min after the last insert of the previous identity
	 * (later if an insert of it still runs): less than 25 min from now if it last published a
	 * while ago. At the start of a switch, the previous identity's queued messages fail with
	 * IDENTITY_SWITCHED, but those of an insert which runs, which are later PUBLISHED, or
	 * UNCERTAIN if it fails; the presence goes to WAITING in every joined room, and to ABSENT in
	 * the rooms being left. Choosing the previous identity during a switch cancels it. Choosing
	 * the view identity again changes nothing.
	 *
	 * Fails with UNKNOWN_IDENTITY, NO_FREECHAT_CONTEXT, WOT_UNAVAILABLE or STORAGE_FAILURE.
	 *
	 * @return The status once the choice is recorded.
	 */
	CompletableFuture<ChatStatus> setActiveIdentity(String identityID);

	/**
	 * Joins a room. Does nothing if it is joined already. The rooms are the user's, whatever the
	 * identity: a switch keeps them. They are listed by {@link ChatStatus#getJoinedRooms()}.
	 *
	 * Fails with STORAGE_FAILURE.
	 */
	CompletableFuture<Void> join(RoomName room);

	/**
	 * Leaves a room, on an explicit request of the user only. If the user is PRESENT in the room,
	 * this publishes a leaving edition with the messages still queued, which stay QUEUED until
	 * then, and the presence goes to ABSENT once it is out. Otherwise the queued messages fail
	 * with ROOM_LEFT and the presence goes to ABSENT at once. Does nothing if it is not joined.
	 *
	 * Fails with STORAGE_FAILURE.
	 */
	CompletableFuture<Void> part(RoomName room);

	/**
	 * Writes a message. The text is plain text: an interface decodes its own markup itself, e.g.
	 * the IRC server turns a CTCP ACTION into action=true and drops every other CTCP, which
	 * would publish data such as the exact time (doc/protocol.md section 4.4). Control characters
	 * are removed, and a text too long is split into several messages, as
	 * {@link plugins.Freechat.protocol.TextRules} does.
	 *
	 * Fails with NO_ACTIVE_IDENTITY, SWITCH_PENDING or NOT_JOINED (also while the room is being
	 * left, even if joined again meanwhile), and with an IllegalArgumentException if the text
	 * contains the CTCP delimiter \u0001.
	 *
	 * @param action Whether it is an action, {@code /me} in IRC; an action may be empty.
	 * @return The messages queued, in order, also given by messageAdded; empty if the text is
	 *     empty, or nothing but control characters, and not an action.
	 */
	CompletableFuture<List<ChatMessage>> sendMessage(RoomName room, String text, boolean action);

	/**
	 * Sets the topic of a room; an empty text clears it. Control characters are removed, and a
	 * text too long is cut at {@link plugins.Freechat.protocol.TextRules#MAX_TOPIC_BYTES}.
	 *
	 * Fails with NO_ACTIVE_IDENTITY, SWITCH_PENDING, NOT_JOINED (also while the room is being
	 * left, as for {@link #sendMessage}) or STORAGE_FAILURE.
	 */
	CompletableFuture<Void> setTopic(RoomName room, String text);

	/**
	 * @return What to show of a joined room, see {@link RoomView} for how to apply the events
	 *     which follow. Fails with NOT_JOINED.
	 */
	CompletableFuture<RoomView> getRoomView(RoomName room);

	/**
	 * Ignores a member: its messages and topics are no longer shown, and its messages which
	 * arrive meanwhile are dropped. Its messages received before are kept, hidden, and shown
	 * again if it is unignored. Local only: it changes nothing on the network. The ignored members
	 * are listed by {@link ChatStatus#getIgnored()}. Fails with STORAGE_FAILURE.
	 */
	CompletableFuture<Void> ignore(String identityID);

	/**
	 * Stops ignoring a member: its messages kept from before the ignore show again in the
	 * RoomViews taken after, and its topic may be shown again. Fails with STORAGE_FAILURE.
	 */
	CompletableFuture<Void> unignore(String identityID);

	/**
	 * @return What is known of a member, from the Web of Trust; its nickname null if unknown.
	 *     Never fails for a valid ID but with TERMINATED.
	 */
	CompletableFuture<ChatMember> getMember(String identityID);

	/** Adds a listener; it gets the events which happen after this returns. */
	void addListener(ChatListener listener);

	void removeListener(ChatListener listener);
}
