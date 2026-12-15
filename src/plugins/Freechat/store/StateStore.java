/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import freenet.support.Logger;
import freenet.support.SimpleFieldSet;

/**
 * What Freechat remembers across restarts of the node. See doc/protocol.md for the rules which
 * make each item necessary:
 * <ul>
 * <li>the active own identity, and a pending switch to another one (section 7.2);</li>
 * <li>the rooms which the user joined, so that the node rejoins them at startup (section 5);
 *     they belong to the user rather than to an identity, so they stay across a switch;</li>
 * <li>for each own identity and room: the next message number, which never goes back
 *     (section 4.3), the next edition number, the time of the last edition inserted, and the
 *     last messages published, which the next editions repeat;</li>
 * <li>for each room, the members whose editions the node received (section 6.1);</li>
 * <li>the local ignore list, never published (section 2).</li>
 * </ul>
 *
 * <h2>Files</h2>
 * The state is kept in two files of the directory given to the constructor, each written as
 * {@link StateFile} describes (a {@link SimpleFieldSet} with a checksum, a backup copy, and
 * atomic renames):
 * <ul>
 * <li>{@value #STATE_FILE_NAME}: everything but the known members. It is small and holds the
 *     counters which must never be lost:
 * <pre>
 * Version=1
 * ActiveIdentity=&lt;ID&gt;
 * PendingSwitch.Target=&lt;ID&gt;
 * PendingSwitch.EarliestPublishTime=&lt;ms&gt;
 * JoinedRoom.&lt;i&gt;=&lt;room&gt;
 * IgnoredIdentity.&lt;i&gt;=&lt;ID&gt;
 * Publication.&lt;i&gt;.Identity=&lt;ID&gt;
 * Publication.&lt;i&gt;.Room=&lt;room&gt;
 * Publication.&lt;i&gt;.NextMessageNumber=&lt;n&gt;
 * Publication.&lt;i&gt;.NextEdition=&lt;n&gt;
 * Publication.&lt;i&gt;.LastEditionTime=&lt;ms&gt;
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Number=&lt;n&gt;
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Time=&lt;ms&gt;
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Text=&lt;text&gt;
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Action=true
 * End
 * CRC32=&lt;checksum&gt;
 * </pre></li>
 * <li>{@value #MEMBERS_FILE_NAME}: the known members. It grows with the rooms and changes with
 *     every edition received, so it is kept apart, and losing it only costs USK lookups:
 * <pre>
 * Version=1
 * Room.&lt;r&gt;.Name=&lt;room&gt;
 * Room.&lt;r&gt;.Member.&lt;i&gt;.Identity=&lt;ID&gt;
 * Room.&lt;r&gt;.Member.&lt;i&gt;.Edition=&lt;n&gt;
 * Room.&lt;r&gt;.Member.&lt;i&gt;.Received=&lt;ms&gt;
 * End
 * CRC32=&lt;checksum&gt;
 * </pre></li>
 * </ul>
 * Identity IDs and room names are values, never keys, so the store needs no assumption about
 * their characters but one: no line feed or carriage return. Their validation belongs to the
 * caller. Optional keys (ActiveIdentity, PendingSwitch, LastEditionTime, Action) are absent when
 * unset. All the times are in milliseconds since 1970-01-01 UTC.
 *
 * <h2>Writes and failures</h2>
 * Every method which changes something writes the file before it returns, so that a value which
 * it returned, such as a message number, can never be handed out again after a crash. Counters
 * change about once per edition, so no batching is done yet. If the write fails, the method
 * throws an {@link IOException} and the state in memory stays as it was.
 *
 * <h2>Threads</h2>
 * All the methods are synchronized on the store, including the writes: two changes can never be
 * written in the wrong order. The objects returned are immutable or copies.
 */
public final class StateStore {

	/** A member who published nothing for this long is no longer present (protocol,
	 *  section 6). A switch waits for it, so that the old identity expired everywhere. */
	public static final long MEMBER_EXPIRY = TimeUnit.MINUTES.toMillis(25);

	/** The random delay added to a switch after the expiry of the old identity is drawn from 0 to
	 *  this, inclusive (protocol, section 7.2). */
	public static final long MAX_SWITCH_DELAY = TimeUnit.MINUTES.toMillis(5);

	/** A member is "known in the room" if an edition of it was received in the room within this
	 *  time (protocol, section 6.1). Older entries are removed by
	 *  {@link #pruneKnownMembers(long)}. */
	public static final long KNOWN_MEMBER_RETENTION = TimeUnit.DAYS.toMillis(30);

	/** How many of the last messages published in a room are kept: an edition repeats the last
	 *  2 messages of the previous editions (protocol, section 4.3). */
	public static final int KEPT_MESSAGES = 2;

	/** Returned for a time which was never recorded. */
	public static final long NO_TIME = -1;

	static final String STATE_FILE_NAME = "state.sfs";
	static final String MEMBERS_FILE_NAME = "members.sfs";
	static final int FORMAT_VERSION = 1;

	/** Separates the identity from the room in the keys of {@link State#publications}: neither
	 *  can contain it, see {@link #checkValue(String, String, boolean)}. */
	private static final char KEY_SEPARATOR = '\n';

	private final StateFile stateFile;
	private final StateFile membersFile;

	/** Replaced, never changed in place, so that a failed write leaves it as it was. */
	private State state;

	/** Room name to identity ID to member. Like {@link #state}, the maps are replaced and never
	 *  changed once assigned, which also lets the getters return them without a copy. */
	private Map<String, Map<String, KnownMember>> members;

	/**
	 * Loads the state from a directory, which is created if needed.
	 *
	 * @throws IOException if the directory cannot be created, or if {@value #STATE_FILE_NAME}
	 *     and its backup exist but are both invalid. Starting from an empty state then would
	 *     number the messages from 0 again, so the plugin must not start: the user can move the
	 *     files away to start afresh. An invalid {@value #MEMBERS_FILE_NAME} is only logged.
	 */
	public StateStore(File directory) throws IOException {
		if(!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
			throw new IOException("Cannot create the directory " + directory);
		stateFile = new StateFile(directory, STATE_FILE_NAME);
		membersFile = new StateFile(directory, MEMBERS_FILE_NAME);

		State loadedState = stateFile.read(StateStore::decodeState);
		state = loadedState != null ? loadedState : new State();

		Map<String, Map<String, KnownMember>> loadedMembers = null;
		try {
			loadedMembers = membersFile.read(StateStore::decodeMembers);
		} catch(IOException e) {
			Logger.error(this, "The known members of the rooms are lost: " + e, e);
		}
		members = loadedMembers != null ? loadedMembers
			: Collections.<String, Map<String, KnownMember>>emptyMap();
	}

	// Active identity and switch -------------------------------------------------------------

	/** The own identity which publishes, or null if none was chosen yet. During a pending switch
	 *  it is still the old one: see {@link #getPendingSwitch()}. */
	public synchronized String getActiveIdentity() {
		return state.activeIdentity;
	}

	/** The switch to another identity which waits for its time, or null. */
	public synchronized PendingSwitch getPendingSwitch() {
		return state.pendingSwitch;
	}

	/**
	 * Requests that an own identity becomes the active one (protocol, section 7.2).
	 *
	 * <ul>
	 * <li>If no identity is active yet, or the active one never published, nothing has to expire:
	 *     the identity becomes active at once.</li>
	 * <li>If it is the active identity, a pending switch is cancelled.</li>
	 * <li>If a switch is already pending, its target changes but its time is kept: the old
	 *     identity is still the one which must expire, and drawing the random delay again would
	 *     let the user shorten it.</li>
	 * <li>Otherwise the switch is pending until the latest edition of the active identity, in any
	 *     room, plus {@link #MEMBER_EXPIRY}, plus a random delay of 0 to
	 *     {@link #MAX_SWITCH_DELAY}. Call {@link #completeSwitchIfDue(long)} to complete it.</li>
	 * </ul>
	 *
	 * @param identity The ID of the own identity.
	 * @param random The source of the random delay. A secure one, since it hides the moment of
	 *     the switch.
	 * @return The pending switch, or null if there is none: the identity is active.
	 */
	public synchronized PendingSwitch switchIdentity(String identity, Random random)
			throws IOException {
		checkValue("identity", identity, false);
		State next = state.copy();
		if(state.activeIdentity == null) {
			next.activeIdentity = identity;
			next.pendingSwitch = null;
		} else if(identity.equals(state.activeIdentity)) {
			next.pendingSwitch = null;
		} else if(state.pendingSwitch != null) {
			next.pendingSwitch = new PendingSwitch(identity,
				state.pendingSwitch.getEarliestPublishTime());
		} else {
			long lastEditionTime = getLastEditionTime(state, state.activeIdentity);
			if(lastEditionTime == NO_TIME) {
				next.activeIdentity = identity;
			} else {
				long delay = random.nextInt((int) MAX_SWITCH_DELAY + 1);
				next.pendingSwitch = new PendingSwitch(identity,
					lastEditionTime + MEMBER_EXPIRY + delay);
			}
		}
		if(!Objects.equals(next.activeIdentity, state.activeIdentity)
				|| !Objects.equals(next.pendingSwitch, state.pendingSwitch))
			saveState(next);
		return state.pendingSwitch;
	}

	/**
	 * Makes the target of the pending switch the active identity, if its time has come.
	 *
	 * @param now In milliseconds since 1970-01-01 UTC.
	 * @return True if the active identity changed.
	 */
	public synchronized boolean completeSwitchIfDue(long now) throws IOException {
		PendingSwitch pending = state.pendingSwitch;
		if(pending == null || !pending.isDue(now))
			return false;
		State next = state.copy();
		next.activeIdentity = pending.getTargetIdentity();
		next.pendingSwitch = null;
		saveState(next);
		return true;
	}

	// Rooms joined ---------------------------------------------------------------------------

	/** The rooms which the user is in, sorted. */
	public synchronized Set<String> getRooms() {
		return Collections.unmodifiableSet(new TreeSet<String>(state.rooms));
	}

	/** @return False if the user was already in the room. */
	public synchronized boolean joinRoom(String room) throws IOException {
		checkValue("room", room, false);
		if(state.rooms.contains(room))
			return false;
		State next = state.copy();
		next.rooms.add(room);
		saveState(next);
		return true;
	}

	/**
	 * Removes a room from the rooms joined. Its message and edition numbers are kept: if the
	 * user comes back, the numbering must go on, since the edition numbers of the room's USK
	 * cannot be reused.
	 *
	 * @return False if the user was not in the room.
	 */
	public synchronized boolean leaveRoom(String room) throws IOException {
		if(!state.rooms.contains(room))
			return false;
		State next = state.copy();
		next.rooms.remove(room);
		saveState(next);
		return true;
	}

	// Publication counters -------------------------------------------------------------------

	/**
	 * Hands out the number of a new message of an own identity in a room. The next number is
	 * written to the disk before this returns, so the number is never handed out twice, even
	 * after a crash (protocol, section 4.3). A number whose message is never published leaves a
	 * gap, which readers tolerate.
	 */
	public synchronized long takeMessageNumber(String identity, String room)
			throws IOException {
		Publication publication = getPublication(state, identity, room);
		long number = publication.nextMessageNumber;
		State next = state.copy();
		next.publications.put(key(identity, room), new Publication(identity, room, number + 1,
			publication.nextEdition, publication.lastEditionTime, publication.lastMessages));
		saveState(next);
		return number;
	}

	/** The number which {@link #takeMessageNumber(String, String)} will return next: 0 if the
	 *  identity never sent a message in the room. */
	public synchronized long getNextMessageNumber(String identity, String room) {
		return getPublication(state, identity, room).nextMessageNumber;
	}

	/** The number of the next edition to insert for an own identity in a room: one more than the
	 *  highest recorded by {@link #recordEditionInserted}, 0 if there is none. */
	public synchronized long getNextEdition(String identity, String room) {
		return getPublication(state, identity, room).nextEdition;
	}

	/** The time of the latest edition recorded for an own identity in a room, or
	 *  {@link #NO_TIME}. */
	public synchronized long getLastEditionTime(String identity, String room) {
		return getPublication(state, identity, room).lastEditionTime;
	}

	/** The time of the latest edition recorded for an own identity in any room, or
	 *  {@link #NO_TIME}. */
	public synchronized long getLastEditionTime(String identity) {
		return getLastEditionTime(state, identity);
	}

	/** The last messages published by an own identity in a room, at most
	 *  {@link #KEPT_MESSAGES}, in the order of their numbers. */
	public synchronized List<PublishedMessage> getLastMessages(String identity, String room) {
		return getPublication(state, identity, room).lastMessages;
	}

	/**
	 * Records that an edition was inserted.
	 *
	 * The counters only grow: the next edition becomes at least {@code edition + 1}, and the next
	 * message number at least one more than the highest number among the messages. Recording an
	 * older edition again therefore changes nothing but the messages kept.
	 *
	 * The caller should record the edition as soon as its insert succeeded. If the node crashes
	 * in between, the same edition number is inserted again after the restart, and the insert
	 * fails with a collision: the transport then has to record that edition and use the next
	 * one.
	 *
	 * @param edition The edition number of the insert.
	 * @param time When it was inserted, in milliseconds since 1970-01-01 UTC.
	 * @param newMessages The messages published for the first time in this edition, if any. The
	 *     repeated ones need not be given again.
	 */
	public synchronized void recordEditionInserted(String identity, String room, long edition,
			long time, List<PublishedMessage> newMessages) throws IOException {
		checkValue("identity", identity, false);
		checkValue("room", room, false);
		if(edition < 0)
			throw new IllegalArgumentException("Negative edition: " + edition);
		Publication publication = getPublication(state, identity, room);

		TreeMap<Long, PublishedMessage> messages = new TreeMap<Long, PublishedMessage>();
		for(PublishedMessage message : publication.lastMessages)
			messages.put(message.getNumber(), message);
		for(PublishedMessage message : newMessages)
			messages.put(message.getNumber(), message);
		while(messages.size() > KEPT_MESSAGES)
			messages.pollFirstEntry();
		long nextMessageNumber = publication.nextMessageNumber;
		if(!messages.isEmpty())
			nextMessageNumber = Math.max(nextMessageNumber, messages.lastKey() + 1);

		Publication updated = new Publication(identity, room, nextMessageNumber,
			Math.max(publication.nextEdition, edition + 1),
			Math.max(publication.lastEditionTime, time),
			Collections.unmodifiableList(new ArrayList<PublishedMessage>(messages.values())));
		State next = state.copy();
		next.publications.put(key(identity, room), updated);
		saveState(next);
	}

	// Known members --------------------------------------------------------------------------

	/** The member as known in a room, or null if no edition of it was received there (or it was
	 *  pruned). */
	public synchronized KnownMember getKnownMember(String room, String identity) {
		Map<String, KnownMember> roomMembers = members.get(room);
		return roomMembers == null ? null : roomMembers.get(identity);
	}

	/** The members known in a room, by identity ID. It may hold entries older than
	 *  {@link #KNOWN_MEMBER_RETENTION} until the next {@link #pruneKnownMembers(long)}. */
	public synchronized Map<String, KnownMember> getKnownMembers(String room) {
		Map<String, KnownMember> roomMembers = members.get(room);
		return roomMembers == null ? Collections.<String, KnownMember>emptyMap()
			: Collections.unmodifiableMap(roomMembers);
	}

	/**
	 * Records that an edition of a member was received in a room. Both the edition and the time
	 * only grow: receiving an older edition, for example to fill a gap (protocol, section 4.3),
	 * does not make the node request it again.
	 *
	 * @param receivedTime In milliseconds since 1970-01-01 UTC, by the clock of the node.
	 */
	public synchronized void recordMemberEdition(String room, String identity, long edition,
			long receivedTime) throws IOException {
		checkValue("room", room, false);
		checkValue("identity", identity, false);
		Map<String, KnownMember> roomMembers = members.get(room);
		KnownMember old = roomMembers == null ? null : roomMembers.get(identity);
		KnownMember updated = old == null ? new KnownMember(edition, receivedTime)
			: new KnownMember(Math.max(old.getLastEdition(), edition),
				Math.max(old.getLastReceivedTime(), receivedTime));
		if(updated.equals(old))
			return;

		Map<String, KnownMember> nextRoom = roomMembers == null
			? new TreeMap<String, KnownMember>() : new TreeMap<String, KnownMember>(roomMembers);
		nextRoom.put(identity, updated);
		Map<String, Map<String, KnownMember>> next =
			new TreeMap<String, Map<String, KnownMember>>(members);
		next.put(room, nextRoom);
		saveMembers(next);
	}

	/**
	 * Forgets the members from whom no edition was received in a room for more than
	 * {@link #KNOWN_MEMBER_RETENTION}: they are no longer "known in the room" (protocol,
	 * section 6.1). The plugin should call it at startup and then about once a day.
	 *
	 * @param now In milliseconds since 1970-01-01 UTC.
	 * @return The number of entries removed.
	 */
	public synchronized int pruneKnownMembers(long now) throws IOException {
		long limit = now - KNOWN_MEMBER_RETENTION;
		int removed = 0;
		Map<String, Map<String, KnownMember>> next =
			new TreeMap<String, Map<String, KnownMember>>();
		for(Map.Entry<String, Map<String, KnownMember>> room : members.entrySet()) {
			Map<String, KnownMember> kept = new TreeMap<String, KnownMember>();
			for(Map.Entry<String, KnownMember> member : room.getValue().entrySet()) {
				if(member.getValue().getLastReceivedTime() < limit)
					removed++;
				else
					kept.put(member.getKey(), member.getValue());
			}
			if(!kept.isEmpty())
				next.put(room.getKey(), kept);
		}
		if(removed > 0)
			saveMembers(next);
		return removed;
	}

	// Ignore list ----------------------------------------------------------------------------

	/** The identities which the user ignores, sorted. The list is local: it is never
	 *  published. */
	public synchronized Set<String> getIgnoredIdentities() {
		return Collections.unmodifiableSet(new TreeSet<String>(state.ignored));
	}

	public synchronized boolean isIgnored(String identity) {
		return state.ignored.contains(identity);
	}

	/** @return False if the identity was already ignored. */
	public synchronized boolean ignore(String identity) throws IOException {
		checkValue("identity", identity, false);
		if(state.ignored.contains(identity))
			return false;
		State next = state.copy();
		next.ignored.add(identity);
		saveState(next);
		return true;
	}

	/** @return False if the identity was not ignored. */
	public synchronized boolean unignore(String identity) throws IOException {
		if(!state.ignored.contains(identity))
			return false;
		State next = state.copy();
		next.ignored.remove(identity);
		saveState(next);
		return true;
	}

	// Internals ------------------------------------------------------------------------------

	/**
	 * Checks that a string can be stored as a value of a {@link SimpleFieldSet}: a line feed or
	 * a carriage return would split its line. The real validation of identity IDs, room names
	 * and texts is done by the protocol code, before they reach the store.
	 */
	static void checkValue(String what, String value, boolean allowEmpty) {
		if(value == null)
			throw new NullPointerException("The " + what + " is null");
		if(!allowEmpty && value.isEmpty())
			throw new IllegalArgumentException("The " + what + " is empty");
		if(value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
			throw new IllegalArgumentException("The " + what + " contains a line break");
	}

	private void saveState(State next) throws IOException {
		stateFile.write(encodeState(next));
		state = next;
	}

	private void saveMembers(Map<String, Map<String, KnownMember>> next) throws IOException {
		membersFile.write(encodeMembers(next));
		members = next;
	}

	private static String key(String identity, String room) {
		checkValue("identity", identity, false);
		checkValue("room", room, false);
		return identity + KEY_SEPARATOR + room;
	}

	private static Publication getPublication(State state, String identity, String room) {
		Publication publication = state.publications.get(key(identity, room));
		return publication != null ? publication : new Publication(identity, room, 0, 0,
			NO_TIME, Collections.<PublishedMessage>emptyList());
	}

	private static long getLastEditionTime(State state, String identity) {
		// The keys of an identity are those between "identity\n" and "identity\u000b".
		SortedMap<String, Publication> ofIdentity = state.publications.subMap(
			identity + KEY_SEPARATOR, identity + (char) (KEY_SEPARATOR + 1));
		long latest = NO_TIME;
		for(Publication publication : ofIdentity.values())
			latest = Math.max(latest, publication.lastEditionTime);
		return latest;
	}

	/** The part of the state written to {@value #STATE_FILE_NAME}. Copied before a change: see
	 *  {@link StateStore#state}. */
	private static final class State {
		String activeIdentity;
		PendingSwitch pendingSwitch;
		final TreeSet<String> rooms = new TreeSet<String>();
		final TreeSet<String> ignored = new TreeSet<String>();
		/** By {@link StateStore#key(String, String)}. */
		final TreeMap<String, Publication> publications = new TreeMap<String, Publication>();

		State copy() {
			State copy = new State();
			copy.activeIdentity = activeIdentity;
			copy.pendingSwitch = pendingSwitch;
			copy.rooms.addAll(rooms);
			copy.ignored.addAll(ignored);
			copy.publications.putAll(publications);
			return copy;
		}
	}

	/** What an own identity publishes in a room. Immutable. */
	private static final class Publication {
		final String identity;
		final String room;
		final long nextMessageNumber;
		final long nextEdition;
		final long lastEditionTime;
		/** Unmodifiable, sorted by number. */
		final List<PublishedMessage> lastMessages;

		Publication(String identity, String room, long nextMessageNumber, long nextEdition,
				long lastEditionTime, List<PublishedMessage> lastMessages) {
			this.identity = identity;
			this.room = room;
			this.nextMessageNumber = nextMessageNumber;
			this.nextEdition = nextEdition;
			this.lastEditionTime = lastEditionTime;
			this.lastMessages = lastMessages;
		}
	}

	// Encoding -------------------------------------------------------------------------------

	private static SimpleFieldSet encodeState(State state) {
		SimpleFieldSet fs = new SimpleFieldSet(true);
		fs.put("Version", FORMAT_VERSION);
		fs.putSingle("ActiveIdentity", state.activeIdentity);
		if(state.pendingSwitch != null) {
			fs.putSingle("PendingSwitch.Target", state.pendingSwitch.getTargetIdentity());
			fs.put("PendingSwitch.EarliestPublishTime",
				state.pendingSwitch.getEarliestPublishTime());
		}
		int i = 0;
		for(String room : state.rooms)
			fs.putSingle("JoinedRoom." + i++, room);
		i = 0;
		for(String identity : state.ignored)
			fs.putSingle("IgnoredIdentity." + i++, identity);
		i = 0;
		for(Publication publication : state.publications.values()) {
			String prefix = "Publication." + i++ + ".";
			fs.putSingle(prefix + "Identity", publication.identity);
			fs.putSingle(prefix + "Room", publication.room);
			fs.put(prefix + "NextMessageNumber", publication.nextMessageNumber);
			fs.put(prefix + "NextEdition", publication.nextEdition);
			if(publication.lastEditionTime != NO_TIME)
				fs.put(prefix + "LastEditionTime", publication.lastEditionTime);
			int j = 0;
			for(PublishedMessage message : publication.lastMessages) {
				String messagePrefix = prefix + "Message." + j++ + ".";
				fs.put(messagePrefix + "Number", message.getNumber());
				fs.put(messagePrefix + "Time", message.getTime());
				fs.putSingle(messagePrefix + "Text", message.getText());
				if(message.isAction())
					fs.put(messagePrefix + "Action", true);
			}
		}
		return fs;
	}

	private static State decodeState(SimpleFieldSet fs) throws IOException {
		checkVersion(fs);
		State state = new State();
		state.activeIdentity = getOptionalValue(fs, "ActiveIdentity");
		SimpleFieldSet pending = fs.subset("PendingSwitch");
		if(pending != null) {
			state.pendingSwitch = new PendingSwitch(getValue(pending, "Target"),
				getLong(pending, "EarliestPublishTime"));
			if(state.activeIdentity == null)
				throw new IOException("A switch is pending but no identity is active");
		}
		state.rooms.addAll(getValues(fs, "JoinedRoom"));
		state.ignored.addAll(getValues(fs, "IgnoredIdentity"));
		for(SimpleFieldSet entry : getSubsets(fs, "Publication")) {
			String identity = getValue(entry, "Identity");
			String room = getValue(entry, "Room");
			List<PublishedMessage> messages = new ArrayList<PublishedMessage>();
			for(SimpleFieldSet message : getSubsets(entry, "Message")) {
				messages.add(new PublishedMessage(getLong(message, "Number"),
					getLong(message, "Time"), getValue(message, "Text", true),
					Boolean.parseBoolean(getOptionalValue(message, "Action"))));
			}
			Collections.sort(messages, (a, b) -> Long.compare(a.getNumber(), b.getNumber()));
			String lastEditionTime = getOptionalValue(entry, "LastEditionTime");
			Publication publication = new Publication(identity, room,
				getLong(entry, "NextMessageNumber"), getLong(entry, "NextEdition"),
				lastEditionTime == null ? NO_TIME : parseLong("LastEditionTime", lastEditionTime),
				Collections.unmodifiableList(messages));
			if(state.publications.put(key(identity, room), publication) != null)
				throw new IOException("Twice the same publication: " + identity + " in " + room);
		}
		return state;
	}

	private static SimpleFieldSet encodeMembers(Map<String, Map<String, KnownMember>> members) {
		SimpleFieldSet fs = new SimpleFieldSet(true);
		fs.put("Version", FORMAT_VERSION);
		int r = 0;
		for(Map.Entry<String, Map<String, KnownMember>> room : members.entrySet()) {
			String roomPrefix = "Room." + r++ + ".";
			fs.putSingle(roomPrefix + "Name", room.getKey());
			int i = 0;
			for(Map.Entry<String, KnownMember> member : room.getValue().entrySet()) {
				String prefix = roomPrefix + "Member." + i++ + ".";
				fs.putSingle(prefix + "Identity", member.getKey());
				fs.put(prefix + "Edition", member.getValue().getLastEdition());
				fs.put(prefix + "Received", member.getValue().getLastReceivedTime());
			}
		}
		return fs;
	}

	private static Map<String, Map<String, KnownMember>> decodeMembers(SimpleFieldSet fs)
			throws IOException {
		checkVersion(fs);
		Map<String, Map<String, KnownMember>> members =
			new TreeMap<String, Map<String, KnownMember>>();
		for(SimpleFieldSet room : getSubsets(fs, "Room")) {
			Map<String, KnownMember> roomMembers = new TreeMap<String, KnownMember>();
			for(SimpleFieldSet member : getSubsets(room, "Member")) {
				roomMembers.put(getValue(member, "Identity"),
					new KnownMember(getLong(member, "Edition"), getLong(member, "Received")));
			}
			if(members.put(getValue(room, "Name"), roomMembers) != null)
				throw new IOException("Twice the same room: " + getValue(room, "Name"));
		}
		return members;
	}

	/** A file of a later, unknown format is refused rather than overwritten: a downgrade of
	 *  Freechat must not lose the counters. */
	private static void checkVersion(SimpleFieldSet fs) throws IOException {
		String version = fs.get("Version");
		if(!Integer.toString(FORMAT_VERSION).equals(version))
			throw new IOException("Unsupported format version: " + version);
	}

	private static String getOptionalValue(SimpleFieldSet fs, String key) throws IOException {
		String value = fs.get(key);
		if(value != null) {
			try {
				checkValue(key, value, false);
			} catch(IllegalArgumentException e) {
				throw new IOException("Invalid " + key, e);
			}
		}
		return value;
	}

	private static String getValue(SimpleFieldSet fs, String key) throws IOException {
		return getValue(fs, key, false);
	}

	private static String getValue(SimpleFieldSet fs, String key, boolean allowEmpty)
			throws IOException {
		String value = fs.get(key);
		if(value == null || (!allowEmpty && value.isEmpty()))
			throw new IOException("Missing " + key);
		return value;
	}

	private static long getLong(SimpleFieldSet fs, String key) throws IOException {
		return parseLong(key, getValue(fs, key));
	}

	private static long parseLong(String key, String value) throws IOException {
		try {
			return Long.parseLong(value);
		} catch(NumberFormatException e) {
			throw new IOException("Invalid " + key + ": " + value);
		}
	}

	/** The values of the keys {@code prefix.<i>}. */
	private static List<String> getValues(SimpleFieldSet fs, String prefix) throws IOException {
		SimpleFieldSet subset = fs.subset(prefix);
		if(subset == null)
			return Collections.emptyList();
		List<String> values = new ArrayList<String>();
		for(String value : subset.directKeyValues().values()) {
			if(value.isEmpty())
				throw new IOException("Empty value in " + prefix);
			values.add(value);
		}
		return values;
	}

	/** The subsets {@code prefix.<i>}, in no particular order. */
	private static List<SimpleFieldSet> getSubsets(SimpleFieldSet fs, String prefix) {
		SimpleFieldSet subset = fs.subset(prefix);
		if(subset == null)
			return Collections.emptyList();
		String[] names = subset.namesOfDirectSubsets();
		List<SimpleFieldSet> subsets = new ArrayList<SimpleFieldSet>(names.length);
		for(String name : names)
			subsets.add(subset.subset(name));
		return subsets;
	}
}
