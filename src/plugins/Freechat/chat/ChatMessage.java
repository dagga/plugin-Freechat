/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import plugins.Freechat.protocol.RoomName;

/**
 * A message of a room, received from another member or written by the user, as the user
 * interfaces show it. Immutable: when the state of one of the user's messages changes, the
 * listener gets a new ChatMessage with the same {@link #getID()}.
 */
public final class ChatMessage {

	/** Where a message stands. */
	public enum State {
		/** Written by another member, and read from the network. */
		RECEIVED,
		/** Written by the user, waiting for its insert. */
		QUEUED,
		/** Written by the user, and inserted. */
		PUBLISHED,
		/** Written by the user, and not inserted: see {@link ChatMessage#getFailure()}. */
		FAILED,
		/** Written by the user; its insert may or may not have reached the network. */
		UNCERTAIN
	}

	private final long id;
	private final RoomName room;
	private final ChatMember author;
	private final long time;
	private final String text;
	private final boolean action;
	private final State state;
	private final String failure;

	/**
	 * @param id Unique among the messages of the service since it started, and growing in the
	 *     order the service learnt of the messages: interfaces can ask for what came after an ID.
	 * @param time In ms since 1970: the time of the message, for the user's messages the time
	 *     at which they were written until they are published, then the time put in the edition.
	 * @param failure Why the message failed, in English for the user, or null unless the state is
	 *     FAILED or UNCERTAIN.
	 */
	public ChatMessage(long id, RoomName room, ChatMember author, long time, String text,
			boolean action, State state, String failure) {
		if(room == null || author == null || text == null || state == null)
			throw new NullPointerException();
		this.id = id;
		this.room = room;
		this.author = author;
		this.time = time;
		this.text = text;
		this.action = action;
		this.state = state;
		this.failure = failure;
	}

	public long getID() {
		return id;
	}

	public RoomName getRoom() {
		return room;
	}

	public ChatMember getAuthor() {
		return author;
	}

	/** @return In ms since 1970. */
	public long getTime() {
		return time;
	}

	/** @return The text, already checked by the protocol: no control characters. */
	public String getText() {
		return text;
	}

	/** @return Whether this is an action, {@code /me} in IRC. */
	public boolean isAction() {
		return action;
	}

	public State getState() {
		return state;
	}

	/** @return Whether the user wrote it. */
	public boolean isOwn() {
		return state != State.RECEIVED;
	}

	/** @return Why it failed, for the user, or null. */
	public String getFailure() {
		return failure;
	}

	/** @return A copy with another state and failure, for the user's messages. */
	public ChatMessage withState(long newTime, State newState, String newFailure) {
		return new ChatMessage(id, room, author, newTime, text, action, newState, newFailure);
	}

	@Override public String toString() {
		return "#" + id + " " + room + " <" + author + "> " + (action ? "* " : "") + text
			+ " [" + state + (failure != null ? ": " + failure : "") + "]";
	}
}
