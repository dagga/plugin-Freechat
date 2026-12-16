/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.Comparator;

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
		/**
		 * Written by the user; its insert may or may not have reached the network, and it will
		 * not be tried again, because the user switched identity while it ran: always with the
		 * failure IDENTITY_SWITCHED.
		 */
		UNCERTAIN
	}

	/** Why one of the user's messages was not, or perhaps not, published. */
	public enum Failure {
		/** The insert failed for good, e.g. the data was refused. */
		INSERT_FAILED,
		/**
		 * The user switched to another identity before the message was published: FAILED if
		 * it was still queued, UNCERTAIN if an insert of it was running. The only failure of
		 * UNCERTAIN.
		 */
		IDENTITY_SWITCHED,
		/** The user left the room before the message was published. */
		ROOM_LEFT
	}

	/**
	 * The order in which interfaces show messages: by time, then by ID. Received times are
	 * rounded to the minute, the times of the user's queued messages are not and move when they
	 * are published, so a message may move a little when it is.
	 */
	public static final Comparator<ChatMessage> DISPLAY_ORDER = new Comparator<ChatMessage>() {
		@Override public int compare(ChatMessage a, ChatMessage b) {
			if(a.time != b.time)
				return a.time < b.time ? -1 : 1;
			return a.id < b.id ? -1 : (a.id == b.id ? 0 : 1);
		}
	};

	private final long id;
	private final RoomName room;
	private final ChatMember author;
	private final long time;
	private final String text;
	private final boolean action;
	private final State state;
	private final Failure failure;

	/**
	 * @param id Unique among the messages of the service since it started; given in the order
	 *     the service learnt of the messages.
	 * @param time In ms since 1970. For a received message, the time which its edition gives,
	 *     rounded down to the minute. For one of the user's, the time at which it was sent until
	 *     it is published; once published, that time rounded down to the minute, or the time of
	 *     its edition, rounded down too, if it waited more than 20 min for it.
	 * @param failure Non-null exactly when the state is FAILED or UNCERTAIN.
	 */
	public ChatMessage(long id, RoomName room, ChatMember author, long time, String text,
			boolean action, State state, Failure failure) {
		if(room == null || author == null || text == null || state == null)
			throw new NullPointerException();
		if((failure != null) != (state == State.FAILED || state == State.UNCERTAIN))
			throw new IllegalArgumentException("Failure " + failure + " with state " + state);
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

	/** @return In ms since 1970, see the constructor. */
	public long getTime() {
		return time;
	}

	/** @return The text, checked by the protocol: no control characters; may be empty. */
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

	/** @return Why it failed, or null unless the state is FAILED or UNCERTAIN. */
	public Failure getFailure() {
		return failure;
	}

	/** @return A copy with another time, state and failure, for the user's messages. */
	public ChatMessage withState(long newTime, State newState, Failure newFailure) {
		return new ChatMessage(id, room, author, newTime, text, action, newState, newFailure);
	}

	/** @return A copy by another author object, e.g. after the author was renamed. */
	public ChatMessage withAuthor(ChatMember newAuthor) {
		return new ChatMessage(id, room, newAuthor, time, text, action, state, failure);
	}

	@Override public String toString() {
		return "#" + id + " " + room + " <" + author + "> " + (action ? "* " : "") + text
			+ " [" + state + (failure != null ? ": " + failure : "") + "]";
	}
}
