/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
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
 * <li>the own identity in use, and a pending switch from another one (section 7.2);</li>
 * <li>the rooms which the user joined, so that the node rejoins them at startup (section 5);
 *     they belong to the user rather than to an identity, so they stay across a switch;</li>
 * <li>for each own identity and room: the next message number, which never goes back
 *     (section 4.3), the next edition number, the inserts in flight, the time of the last
 *     edition inserted, and the last messages published, which the next editions repeat;</li>
 * <li>for each own identity and room joined: the topic which the identity set, which every
 *     later edition repeats (section 5);</li>
 * <li>for each room, the members whose editions the node received (section 6.1), with the
 *     highest message number read of each, so that the messages which their next editions
 *     repeat are not shown again (section 4.3);</li>
 * <li>for each room, the members whose USK lookup found no edition there, so that a restart
 *     does not look them up again (section 6.1, "First request");</li>
 * <li>the local ignore list, never published (section 2).</li>
 * </ul>
 *
 * <h2>Use by the engine</h2>
 * <ol>
 * <li>Only {@link #getPublishingIdentity()} may publish; it is null while a switch is pending.
 *     The rooms are read with the trust view of {@link #getViewIdentity()}.</li>
 * <li>If {@link #hasPublicationRecord(String, String)} is false for the identity and a room,
 *     the counters start from 0, which is wrong if the identity already published there: for
 *     example if the directory of Freechat was moved or wiped. The engine must then look up the
 *     identity's own latest edition in the room with a USK lookup, and pass it to
 *     {@link #raiseCounters(String, String, long, long)} before publishing.</li>
 * <li>A message sent gets its number from {@link #takeMessageNumber(String, String)}.</li>
 * <li>A topic set is passed to {@link #setOwnTopic(String, String, String, long)}, and the
 *     editions of the identity in the room repeat {@link #getOwnTopic(String, String)}.</li>
 * <li>Before each insert, {@link #beginInsert(String, String, long, long)} records it as in
 *     flight and gives its edition number. Several editions may be in flight in a room. When an
 *     insert ends, {@link #recordEditionInserted} or
 *     {@link #recordInsertFailed(String, String, long, long)} records the outcome. A switch never
 *     completes while an insert of the previous identity is in flight, and its time moves later
 *     if such an insert ends after the switch was requested.</li>
 * <li>Each edition received from a member is passed to
 *     {@link #recordMemberEdition(String, String, long, long)}, then the highest message number
 *     read in it to {@link #recordHighestMessageRead(String, String, long)}.</li>
 * <li>A member which the node never read in a room is first looked up with a USK lookup
 *     (protocol, section 6.1), unless {@link #getNoEditionFoundTime(String, String)} says that
 *     an earlier lookup found nothing recently: the member never published in the room, and
 *     the engine requests its edition 0 instead. The engine compares the time of that lookup
 *     with a freshness bound of its own, such as the interval at which it redoes the lookups:
 *     an older entry must not make it start from edition 0 when the member has since published
 *     many editions. A lookup which finds nothing is passed to
 *     {@link #recordNoEditionFound(String, String, long)}.</li>
 * <li>Periodically: {@link #completeSwitchIfDue(long)} (every few seconds, during a switch),
 *     {@link #flushMembers()} (every {@link #MEMBERS_FLUSH_INTERVAL}) and
 *     {@link #pruneKnownMembers(long)} (at startup and daily). {@link #close()} at shutdown.</li>
 * </ol>
 *
 * <h2>Files</h2>
 * The state is kept in two files of the directory given to the constructor, both written as
 * {@link StateFile} describes (a {@link SimpleFieldSet} followed by a checksum line):
 * <ul>
 * <li>{@value #STATE_FILE_NAME}, in critical mode (backup copy, fsync, atomic renames):
 *     everything but the known members. It is small and holds the counters which must never be
 *     lost:
 * <pre>
 * Version=1
 * Identity=&lt;ID&gt;                                the view identity
 * PendingSwitch.Previous=&lt;ID&gt;
 * PendingSwitch.EarliestPublishTime=&lt;ms&gt;
 * SwitchDelay.Identity=&lt;ID&gt;                    the random delay last drawn, see
 * SwitchDelay.InsertsStarted=&lt;n&gt;                {@link #switchIdentity(String, Random)}
 * SwitchDelay.Delay=&lt;ms&gt;
 * JoinedRoom.&lt;i&gt;=&lt;room&gt;
 * IgnoredIdentity.&lt;i&gt;=&lt;ID&gt;
 * Publication.&lt;i&gt;.Identity=&lt;ID&gt;
 * Publication.&lt;i&gt;.Room=&lt;room&gt;
 * Publication.&lt;i&gt;.NextMessageNumber=&lt;n&gt;
 * Publication.&lt;i&gt;.NextEdition=&lt;n&gt;
 * Publication.&lt;i&gt;.InsertsStarted=&lt;n&gt;
 * Publication.&lt;i&gt;.LastEditionStarted=&lt;n&gt;     the highest edition whose insert started
 * Publication.&lt;i&gt;.LastEditionTime=&lt;ms&gt;
 * Publication.&lt;i&gt;.LastFailureTime=&lt;ms&gt;
 * Publication.&lt;i&gt;.InsertStartTime=&lt;ms&gt;        the last insert in flight, if any
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Number=&lt;n&gt;
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Time=&lt;ms&gt;
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Text=&lt;text&gt;
 * Publication.&lt;i&gt;.Message.&lt;j&gt;.Action=true
 * Topic.&lt;i&gt;.Identity=&lt;ID&gt;
 * Topic.&lt;i&gt;.Room=&lt;room&gt;
 * Topic.&lt;i&gt;.Text=&lt;text&gt;                      may be empty
 * Topic.&lt;i&gt;.Time=&lt;ms&gt;
 * End
 * CRC32=&lt;checksum&gt;
 * </pre></li>
 * <li>{@value #MEMBERS_FILE_NAME}, in non-critical mode (one fsync, no backup): the known
 *     members. It grows with the rooms and changes with every edition received, while losing it
 *     only costs USK lookups, so it is kept in memory and written by {@link #flushMembers()}:
 * <pre>
 * Version=1
 * Room.&lt;r&gt;.Name=&lt;room&gt;
 * Room.&lt;r&gt;.Member.&lt;i&gt;.Identity=&lt;ID&gt;
 * Room.&lt;r&gt;.Member.&lt;i&gt;.Edition=&lt;n&gt;
 * Room.&lt;r&gt;.Member.&lt;i&gt;.Received=&lt;ms&gt;
 * Room.&lt;r&gt;.Member.&lt;i&gt;.HighestMessageRead=&lt;n&gt;
 * Room.&lt;r&gt;.NoEditionFound.&lt;i&gt;.Identity=&lt;ID&gt;
 * Room.&lt;r&gt;.NoEditionFound.&lt;i&gt;.Time=&lt;ms&gt;
 * End
 * CRC32=&lt;checksum&gt;
 * </pre></li>
 * </ul>
 * Identity IDs and room names are values, never keys, so the store needs few assumptions about
 * their characters: no line feed, no carriage return and no lone surrogate. Their validation
 * belongs to the caller. Optional keys are absent when unset. All the times are in milliseconds
 * since 1970-01-01 UTC, unrounded, by the clock of the node; a time which looks like seconds is
 * refused.
 *
 * <h2>Format version</h2>
 * {@code Version} changes only when an earlier version of Freechat would misread a file, since
 * it then refuses to start: see {@link UnsupportedFormatException}. Keys which an earlier
 * version can ignore are added as optional keys within the same version. The {@code Topic}
 * entries, {@code HighestMessageRead}, {@code LastEditionStarted} and the {@code NoEditionFound}
 * entries were added so:
 * the files written without them still load, and an earlier version which reads them ignores
 * them. What it loses then only costs a topic no longer repeated, repeated messages shown
 * again and USK lookups, never a counter.
 *
 * <h2>Writes and failures</h2>
 * Every method which changes {@value #STATE_FILE_NAME} writes it before it returns, so that a
 * value which it returned, such as a message number, can never be handed out again after a
 * crash. These changes happen about once per edition, so they are not batched. If the write
 * fails, the method throws an {@link IOException} and the state in memory stays as it was.
 *
 * <h2>Threads</h2>
 * The methods on {@value #STATE_FILE_NAME} are synchronized on the store, including its writes:
 * two changes can never be written in the wrong order. The known members have a lock of their
 * own, and are written outside of it, so neither the state nor the members ever wait for a write
 * of the members. The objects returned are immutable or copies.
 */
public final class StateStore implements Closeable {

	/** A member who published nothing for this long is no longer present (protocol,
	 *  section 6). A switch waits for it, so that the previous identity expired everywhere. */
	public static final long MEMBER_EXPIRY = TimeUnit.MINUTES.toMillis(25);

	/** The random delay added to a switch after the expiry of the previous identity is drawn
	 *  from 0 to this, inclusive (protocol, section 7.2). */
	public static final long MAX_SWITCH_DELAY = TimeUnit.MINUTES.toMillis(5);

	/** A member is "known in the room" if an edition of it was received in the room within this
	 *  time (protocol, section 6.1). Older entries are removed by
	 *  {@link #pruneKnownMembers(long)}. */
	public static final long KNOWN_MEMBER_RETENTION = TimeUnit.DAYS.toMillis(30);

	/** A USK lookup which found no edition of a member in a room is forgotten after this time
	 *  by {@link #pruneKnownMembers(long)}. Shorter than {@link #KNOWN_MEMBER_RETENTION}: the
	 *  engine renews the entries which it still needs with a new lookup, so that the members
	 *  file does not keep the identities which never published, in every room, for a month. */
	public static final long NO_EDITION_RETENTION = TimeUnit.DAYS.toMillis(7);

	/** How often the engine should call {@link #flushMembers()}: a crash loses at most this
	 *  much of the known members, which only costs some USK lookups. */
	public static final long MEMBERS_FLUSH_INTERVAL = TimeUnit.MINUTES.toMillis(5);

	/** How many of the last messages published in a room are kept: an edition repeats the last
	 *  2 messages of the previous editions (protocol, section 4.3). */
	public static final int KEPT_MESSAGES = 2;

	/** Returned for a time which was never recorded. */
	public static final long NO_TIME = -1;

	/** 2020-01-01 and 2100-01-01 UTC, in milliseconds. A time outside is a bug of the caller,
	 *  most likely seconds or nanoseconds instead of milliseconds. */
	static final long MIN_PLAUSIBLE_TIME = 1577836800000L;
	static final long MAX_PLAUSIBLE_TIME = 4102444800000L;

	static final String STATE_FILE_NAME = "state.sfs";
	static final String MEMBERS_FILE_NAME = "members.sfs";
	static final int FORMAT_VERSION = 1;

	/** Separates the identity from the room in the keys of {@link State#publications}: neither
	 *  can contain it, see {@link #checkValue(String, String, boolean)}. */
	private static final char KEY_SEPARATOR = '\n';

	/** Guarded by {@code this}. */
	private final StateFile stateFile;

	/** Replaced, never changed in place, so that a failed write leaves it as it was. Guarded by
	 *  {@code this}. */
	private State state;

	private final Object membersLock = new Object();

	/** Room name to identity ID to member. Guarded by {@link #membersLock}. */
	private final TreeMap<String, TreeMap<String, KnownMember>> members =
		new TreeMap<String, TreeMap<String, KnownMember>>();

	/** Room name to identity ID to the time of the last USK lookup which found no edition of
	 *  the identity in the room. Never an identity of {@link #members} in the same room. Guarded
	 *  by {@link #membersLock}. */
	private final TreeMap<String, TreeMap<String, Long>> noEditionFound =
		new TreeMap<String, TreeMap<String, Long>>();

	/** Whether {@link #members} or {@link #noEditionFound} changed since they were last
	 *  written. Guarded by {@link #membersLock}. */
	private boolean membersDirty;

	/** Serializes the writes of {@link #membersFile}, which it guards. */
	private final Object membersWriteLock = new Object();

	private final StateFile membersFile;

	/**
	 * Loads the state from a directory, which is created if needed.
	 *
	 * Inserts which were in flight when the node stopped are recorded as failed at the time of
	 * loading: whether they reached the network is unknown, so a switch counts them as recent.
	 *
	 * @throws UnsupportedFormatException if a file was written by a later version of Freechat.
	 *     It is left as it is.
	 * @throws IOException if the directory cannot be created, or if {@value #STATE_FILE_NAME}
	 *     and its backup exist but are both invalid. Starting from an empty state then would
	 *     number the messages from 0 again, so the plugin must not start: the user can move the
	 *     files away to start afresh. A damaged {@value #MEMBERS_FILE_NAME} is only logged.
	 */
	public StateStore(File directory) throws IOException {
		this(directory, System.currentTimeMillis());
	}

	/** @param now The time of loading, in milliseconds since 1970-01-01 UTC. */
	StateStore(File directory, long now) throws IOException {
		if(!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
			throw new IOException("Cannot create the directory " + directory);
		stateFile = new StateFile(directory, STATE_FILE_NAME, true);
		membersFile = new StateFile(directory, MEMBERS_FILE_NAME, false);

		Members loadedMembers = membersFile.read(StateStore::decodeMembers);
		if(loadedMembers != null) {
			members.putAll(loadedMembers.members);
			noEditionFound.putAll(loadedMembers.noEditionFound);
		}

		State loadedState = stateFile.read(StateStore::decodeState);
		synchronized(this) {
			state = loadedState != null ? loadedState : new State();
			endInsertsInFlight(now);
		}
	}

	// Identities and switch ------------------------------------------------------------------

	/** The own identity which may publish, or null: none was chosen yet, or a switch is pending
	 *  (protocol, section 7.2). */
	public synchronized String getPublishingIdentity() {
		return state.pendingSwitch == null ? state.identity : null;
	}

	/** The own identity in use, whose trust view the rooms are read with: the target of a
	 *  pending switch, if any. Null if none was chosen yet. */
	public synchronized String getViewIdentity() {
		return state.identity;
	}

	/** The switch which waits for its time, or null. */
	public synchronized PendingSwitch getPendingSwitch() {
		return state.pendingSwitch;
	}

	/**
	 * Requests that an own identity becomes the one in use (protocol, section 7.2). The previous
	 * one stops publishing at once.
	 *
	 * <ul>
	 * <li>If no identity was in use yet, or the one in use never started an insert, nothing has
	 *     to expire: the identity may publish at once.</li>
	 * <li>If a switch is pending and the identity is its previous one, the switch is cancelled:
	 *     the previous identity publishes again.</li>
	 * <li>If a switch is pending to another identity, its target changes but its time is kept:
	 *     the previous identity is still the one which must expire.</li>
	 * <li>Otherwise the switch is pending until the latest insert of the previous identity, in
	 *     any room (completed, failed or in flight), plus {@link #MEMBER_EXPIRY}, plus a random
	 *     delay of 0 to {@link #MAX_SWITCH_DELAY}. Call {@link #completeSwitchIfDue(long)} to
	 *     complete it.</li>
	 * </ul>
	 *
	 * The random delay is stored with the number of inserts the previous identity had started,
	 * and drawn again only if it started another one since: cancelling and requesting the switch
	 * again cannot shorten it.
	 *
	 * @param identity The ID of the own identity.
	 * @param random The source of the random delay. A secure one, since it hides the moment of
	 *     the switch.
	 * @return The pending switch, or null if there is none: the identity may publish.
	 */
	public synchronized PendingSwitch switchIdentity(String identity, Random random)
			throws IOException {
		checkValue("identity", identity, false);
		State next = state.copy();
		String current = state.identity;
		PendingSwitch pending = state.pendingSwitch;
		if(current == null) {
			next.identity = identity;
		} else if(pending != null) {
			if(identity.equals(pending.getPreviousIdentity())) {
				next.identity = identity;
				next.pendingSwitch = null;
			} else if(!identity.equals(current)) {
				next.identity = identity;
				next.pendingSwitch = pending.withTarget(identity);
			}
		} else if(!identity.equals(current)) {
			next.identity = identity;
			long insertsStarted = getInsertsStarted(state, current);
			if(insertsStarted > 0) {
				SwitchDelay delay = state.switchDelay;
				if(delay == null || !delay.identity.equals(current)
						|| delay.insertsStarted != insertsStarted) {
					delay = new SwitchDelay(current, insertsStarted,
						random.nextInt((int) MAX_SWITCH_DELAY + 1));
					next.switchDelay = delay;
				}
				next.pendingSwitch = new PendingSwitch(current, identity,
					getLatestInsertTime(state, current) + MEMBER_EXPIRY + delay.delay);
			}
		}
		if(!Objects.equals(next.identity, state.identity)
				|| !Objects.equals(next.pendingSwitch, state.pendingSwitch)
				|| next.switchDelay != state.switchDelay)
			saveState(next);
		return state.pendingSwitch;
	}

	/**
	 * Ends the pending switch if its time has come and no insert of the previous identity is in
	 * flight: the target may then publish.
	 *
	 * @param now In milliseconds since 1970-01-01 UTC.
	 * @return True if the switch ended.
	 */
	public synchronized boolean completeSwitchIfDue(long now) throws IOException {
		checkTime("now", now);
		PendingSwitch pending = state.pendingSwitch;
		if(pending == null || !pending.isDue(now)
				|| hasInsertInFlight(state, pending.getPreviousIdentity()))
			return false;
		State next = state.copy();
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
	 * cannot be reused. The topics set in the room are dropped, those of every own identity:
	 * the rooms joined belong to the user, so the room is left by all of them, and an identity
	 * which comes back starts without a topic.
	 *
	 * @return False if the user was not in the room.
	 */
	public synchronized boolean leaveRoom(String room) throws IOException {
		if(!state.rooms.contains(room))
			return false;
		State next = state.copy();
		next.rooms.remove(room);
		next.topics.keySet().removeIf(key -> key.endsWith(KEY_SEPARATOR + room));
		saveState(next);
		return true;
	}

	// Own topics -----------------------------------------------------------------------------

	/**
	 * Records the topic which an own identity sets in a room, which every later edition of the
	 * identity in the room repeats (protocol, section 5). It replaces the previous one, and is
	 * written to the disk before this returns.
	 *
	 * It stays until the room is left, see {@link #leaveRoom(String)}. It belongs to the
	 * identity: it stays across a switch, and the topic of another identity is another one.
	 *
	 * Its time never goes back: if the clock of the node moved back, the new topic keeps the
	 * time of the previous one. The readers keep the topic with the latest {@code TopicTime},
	 * and the one received last among equal times (protocol, section 6), so an earlier time
	 * would make them ignore the new topic.
	 *
	 * @param text See {@link OwnTopic#OwnTopic(String, long)}. Empty if the identity cleared the
	 *     topic: its editions must still repeat that.
	 * @param time When the identity set it, in milliseconds since 1970-01-01 UTC, unrounded.
	 * @throws IllegalArgumentException If a value is not allowed.
	 * @throws IllegalStateException If the user is not in the room.
	 */
	public synchronized void setOwnTopic(String identity, String room, String text, long time)
			throws IOException {
		String key = key(identity, room);
		OwnTopic topic = new OwnTopic(text, time);
		if(!state.rooms.contains(room))
			throw new IllegalStateException("A topic in " + room + ", which is not joined");
		OwnTopic previous = state.topics.get(key);
		if(previous != null && previous.getTime() > time)
			topic = new OwnTopic(text, previous.getTime());
		if(topic.equals(state.topics.get(key)))
			return;
		State next = state.copy();
		next.topics.put(key, topic);
		saveState(next);
	}

	/** The topic which an own identity set in a room, or null if it set none since it joined
	 *  the room, see {@link #setOwnTopic(String, String, String, long)}. */
	public synchronized OwnTopic getOwnTopic(String identity, String room) {
		return state.topics.get(key(identity, room));
	}

	// Publication ----------------------------------------------------------------------------

	/**
	 * Whether anything was recorded for an own identity in a room. If not, the counters start
	 * from 0, and the engine must first check with a USK lookup that the identity did not
	 * publish there before, see {@link #raiseCounters(String, String, long, long)}.
	 */
	public synchronized boolean hasPublicationRecord(String identity, String room) {
		return state.publications.containsKey(key(identity, room));
	}

	/**
	 * Raises the counters of an own identity in a room to at least the given values, and never
	 * lowers them. For a room without a record (see
	 * {@link #hasPublicationRecord(String, String)}): after a USK lookup finds the identity's own
	 * latest edition <i>e</i> in the room, whose highest message number is <i>m</i>, the engine
	 * passes <i>e</i> + 1 and <i>m</i> + 1.
	 *
	 * @return True if a counter was raised.
	 */
	public synchronized boolean raiseCounters(String identity, String room,
			long minimumNextEdition, long minimumNextMessageNumber) throws IOException {
		if(minimumNextEdition < 0 || minimumNextMessageNumber < 0)
			throw new IllegalArgumentException("Negative counter");
		Publication publication = getPublication(state, identity, room).copy();
		boolean exists = hasPublicationRecord(identity, room);
		if(exists && publication.nextEdition >= minimumNextEdition
				&& publication.nextMessageNumber >= minimumNextMessageNumber)
			return false;
		publication.nextEdition = Math.max(publication.nextEdition, minimumNextEdition);
		publication.nextMessageNumber = Math.max(publication.nextMessageNumber,
			minimumNextMessageNumber);
		State next = state.copy();
		next.publications.put(key(identity, room), publication);
		saveState(next);
		return true;
	}

	/**
	 * Hands out the number of a new message of an own identity in a room. The next number is
	 * written to the disk before this returns, so the number is never handed out twice, even
	 * after a crash (protocol, section 4.3). A number whose message is never published leaves a
	 * gap, which readers tolerate.
	 *
	 * @throws IllegalStateException if the identity may not publish, see
	 *     {@link #getPublishingIdentity()}.
	 */
	public synchronized long takeMessageNumber(String identity, String room)
			throws IOException {
		checkMayPublish(identity);
		Publication publication = getPublication(state, identity, room).copy();
		long number = publication.nextMessageNumber;
		publication.nextMessageNumber = number + 1;
		State next = state.copy();
		next.publications.put(key(identity, room), publication);
		saveState(next);
		return number;
	}

	/** Given to {@link #beginInsert(String, String, long, long)} for an edition which was not
	 *  inserted before. */
	public static final long NEW_EDITION = -1;

	/**
	 * Records that an insert of an own identity in a room starts. It is written to the disk
	 * before this returns, so that a switch accounts for it even if the node crashes during the
	 * insert. Its outcome must be given to {@link #recordEditionInserted} or
	 * {@link #recordInsertFailed(String, String, long, long)}. Several editions may be in flight
	 * at the same time.
	 *
	 * @param edition The edition to insert again after a failure, or {@link #NEW_EDITION}: the one
	 *     after all those inserted or in flight.
	 * @param time In milliseconds since 1970-01-01 UTC.
	 * @return The edition number to insert.
	 * @throws IllegalStateException if the identity may not publish, see
	 *     {@link #getPublishingIdentity()}, or if this edition is already in flight.
	 */
	public synchronized long beginInsert(String identity, String room, long edition, long time)
			throws IOException {
		checkMayPublish(identity);
		checkTime("time", time);
		if(edition < 0 && edition != NEW_EDITION)
			throw new IllegalArgumentException("Negative edition: " + edition);
		Publication publication = getPublication(state, identity, room).copy();
		long number = edition;
		if(edition == NEW_EDITION) {
			number = publication.nextEdition;
			if(!publication.inFlight.isEmpty())
				number = Math.max(number, publication.inFlight.lastKey() + 1);
		}
		if(publication.inFlight.containsKey(number))
			throw new IllegalStateException("Edition " + number + " of " + identity + " in "
				+ room + " is already in flight");
		publication.inFlight.put(number, time);
		publication.insertsStarted++;
		publication.lastEditionStarted = Math.max(publication.lastEditionStarted, number);
		State next = state.copy();
		next.publications.put(key(identity, room), publication);
		saveState(next);
		return number;
	}

	/**
	 * Whether an edition after {@link #getNextEdition(String, String)} may exist: its insert
	 * started beside the one of an earlier edition, and the store never learnt that it succeeded,
	 * for example because the node stopped. Inserting the next edition would then go back, before an
	 * edition which the readers have: the engine must first look up the latest one, as for a room
	 * without a record.
	 */
	public synchronized boolean mayHaveLaterEdition(String identity, String room) {
		Publication publication = getPublication(state, identity, room);
		return publication.lastEditionStarted > publication.nextEdition;
	}

	/** The highest edition whose insert started for an own identity in a room, or -1. */
	public synchronized long getLastEditionStarted(String identity, String room) {
		return getPublication(state, identity, room).lastEditionStarted;
	}

	/** When the last insert which failed for an own identity in a room ended, or {@link #NO_TIME}.
	 *  Those which a stop of the node ended count. */
	public synchronized long getLastFailureTime(String identity, String room) {
		return getPublication(state, identity, room).lastFailureTime;
	}

	/** Whether an insert of an own identity in a room is in flight, see
	 *  {@link #beginInsert(String, String, long, long)}. */
	public synchronized boolean isInsertInFlight(String identity, String room) {
		return !getPublication(state, identity, room).inFlight.isEmpty();
	}

	/**
	 * Records that an edition was inserted, and ends its insert in flight. The editions of a room
	 * may end in any order.
	 *
	 * The counters only grow: the next edition becomes at least {@code edition + 1}, and the next
	 * message number at least one more than the highest number among the messages. Recording an
	 * older edition again therefore changes nothing but the messages kept.
	 *
	 * It is accepted for an identity which may no longer publish: an insert which was in flight
	 * when a switch was requested. The pending switch then moves later if needed.
	 *
	 * If the node crashes between the end of the insert and this call, the same edition number
	 * is inserted again after the restart, and the insert fails with a collision: the transport
	 * then has to record that edition and use the next one.
	 *
	 * @param edition The edition number of the insert.
	 * @param time When the insert completed, unrounded, in milliseconds since 1970-01-01 UTC:
	 *     the member is present from then on, and expires {@link #MEMBER_EXPIRY} later.
	 * @param newMessages The messages published for the first time in this edition, if any. The
	 *     repeated ones need not be given again.
	 */
	public synchronized void recordEditionInserted(String identity, String room, long edition,
			long time, List<PublishedMessage> newMessages) throws IOException {
		checkValue("identity", identity, false);
		checkValue("room", room, false);
		checkTime("time", time);
		if(edition < 0)
			throw new IllegalArgumentException("Negative edition: " + edition);
		Publication publication = getPublication(state, identity, room).copy();

		TreeMap<Long, PublishedMessage> messages = new TreeMap<Long, PublishedMessage>();
		for(PublishedMessage message : publication.lastMessages)
			messages.put(message.getNumber(), message);
		for(PublishedMessage message : newMessages)
			messages.put(message.getNumber(), message);
		while(messages.size() > KEPT_MESSAGES)
			messages.pollFirstEntry();
		if(!messages.isEmpty())
			publication.nextMessageNumber = Math.max(publication.nextMessageNumber,
				messages.lastKey() + 1);
		publication.lastMessages =
			Collections.unmodifiableList(new ArrayList<PublishedMessage>(messages.values()));
		publication.nextEdition = Math.max(publication.nextEdition, edition + 1);
		publication.lastEditionTime = Math.max(publication.lastEditionTime, time);
		if(publication.inFlight.remove(edition) == null)
			publication.insertsStarted++; // An insert without beginInsert(): count it anyway.

		State next = state.copy();
		next.publications.put(key(identity, room), publication);
		postponeSwitch(next, identity, time);
		saveState(next);
	}

	/**
	 * Records that the insert of an edition of an own identity in a room failed. Whether some of it
	 * reached the network is unknown, so a pending switch counts it as an edition of that time.
	 * The edition number is not used up: {@link #beginInsert(String, String, long, long)} may give
	 * it again, unless a later edition was inserted or is in flight.
	 *
	 * @param edition The edition number of the insert.
	 * @param time When it failed, in milliseconds since 1970-01-01 UTC.
	 */
	public synchronized void recordInsertFailed(String identity, String room, long edition,
			long time) throws IOException {
		checkTime("time", time);
		Publication publication = getPublication(state, identity, room).copy();
		publication.inFlight.remove(edition);
		publication.lastFailureTime = Math.max(publication.lastFailureTime, time);
		State next = state.copy();
		next.publications.put(key(identity, room), publication);
		postponeSwitch(next, identity, time);
		saveState(next);
	}

	/** The number which {@link #takeMessageNumber(String, String)} will return next. */
	public synchronized long getNextMessageNumber(String identity, String room) {
		return getPublication(state, identity, room).nextMessageNumber;
	}

	/** The number of the next edition to insert for an own identity in a room: one more than the
	 *  highest recorded by {@link #recordEditionInserted} or raised by
	 *  {@link #raiseCounters(String, String, long, long)}. */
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
		long latest = NO_TIME;
		for(Publication publication : getPublications(state, identity))
			latest = Math.max(latest, publication.lastEditionTime);
		return latest;
	}

	/** The last messages published by an own identity in a room, at most
	 *  {@link #KEPT_MESSAGES}, in the order of their numbers. */
	public synchronized List<PublishedMessage> getLastMessages(String identity, String room) {
		return getPublication(state, identity, room).lastMessages;
	}

	// Known members --------------------------------------------------------------------------

	/** The member as known in a room, or null if no edition of it was received there (or it was
	 *  pruned). */
	public KnownMember getKnownMember(String room, String identity) {
		synchronized(membersLock) {
			Map<String, KnownMember> roomMembers = members.get(room);
			return roomMembers == null ? null : roomMembers.get(identity);
		}
	}

	/** The members known in a room, by identity ID. It may hold entries older than
	 *  {@link #KNOWN_MEMBER_RETENTION} until the next {@link #pruneKnownMembers(long)}. */
	public Map<String, KnownMember> getKnownMembers(String room) {
		synchronized(membersLock) {
			Map<String, KnownMember> roomMembers = members.get(room);
			return roomMembers == null ? Collections.<String, KnownMember>emptyMap()
				: Collections.unmodifiableMap(new TreeMap<String, KnownMember>(roomMembers));
		}
	}

	/**
	 * Records that an edition of a member was received in a room. Both the edition and the time
	 * only grow: receiving an older edition, for example to fill a gap (protocol, section 4.3),
	 * does not make the node request it again. It is written by the next
	 * {@link #flushMembers()}. It forgets that a lookup found no edition of the member in the
	 * room, see {@link #recordNoEditionFound(String, String, long)}.
	 *
	 * @param receivedTime In milliseconds since 1970-01-01 UTC, by the clock of the node.
	 */
	public void recordMemberEdition(String room, String identity, long edition,
			long receivedTime) {
		checkValue("room", room, false);
		checkValue("identity", identity, false);
		checkTime("receivedTime", receivedTime);
		KnownMember received = new KnownMember(edition, receivedTime);
		synchronized(membersLock) {
			TreeMap<String, KnownMember> roomMembers = members.get(room);
			if(roomMembers == null) {
				roomMembers = new TreeMap<String, KnownMember>();
				members.put(room, roomMembers);
			}
			KnownMember old = roomMembers.get(identity);
			KnownMember updated = old == null ? received
				: new KnownMember(Math.max(old.getLastEdition(), edition),
					Math.max(old.getLastReceivedTime(), receivedTime),
					old.getHighestMessageRead());
			if(!updated.equals(old)) {
				roomMembers.put(identity, updated);
				membersDirty = true;
			}
			TreeMap<String, Long> lookups = noEditionFound.get(room);
			if(lookups != null && lookups.remove(identity) != null) {
				if(lookups.isEmpty())
					noEditionFound.remove(room);
				membersDirty = true;
			}
		}
	}

	/**
	 * Records that a message of a member was read in a room, so that the node does not show it
	 * again when the next editions repeat it, even after a restart (protocol, section 4.3). The
	 * number only grows: see {@link KnownMember#getHighestMessageRead()}, which also says what
	 * happens if the numbering of the member restarts. It is written by the next
	 * {@link #flushMembers()}, and forgotten with the member by
	 * {@link #pruneKnownMembers(long)}.
	 *
	 * The number is kept on the member, so the edition which held the message must be passed to
	 * {@link #recordMemberEdition(String, String, long, long)} first. If the member is not known
	 * in the room, nothing is recorded: for example an edition too old to be recorded, which the
	 * next prune would drop anyway.
	 *
	 * @param number The number of the message, or the highest of several read at once.
	 * @return False if the member is not known in the room: nothing was recorded.
	 */
	public boolean recordHighestMessageRead(String room, String identity, long number) {
		checkValue("room", room, false);
		checkValue("identity", identity, false);
		if(number < 0)
			throw new IllegalArgumentException("Negative message number: " + number);
		synchronized(membersLock) {
			Map<String, KnownMember> roomMembers = members.get(room);
			KnownMember old = roomMembers == null ? null : roomMembers.get(identity);
			if(old == null)
				return false;
			if(number > old.getHighestMessageRead()) {
				roomMembers.put(identity, new KnownMember(old.getLastEdition(),
					old.getLastReceivedTime(), number));
				membersDirty = true;
			}
			return true;
		}
	}

	/**
	 * Records that a USK lookup of a member in a room found no edition: the member never
	 * published there, as far as the network knows. After a restart, the engine then requests
	 * the member's edition 0 rather than doing the whole lookup again, see
	 * {@link #getNoEditionFoundTime(String, String)}. It is written by the next
	 * {@link #flushMembers()}.
	 *
	 * The member may have published since. The store keeps the entry for up to
	 * {@link #NO_EDITION_RETENTION}, which is no freshness guarantee: the engine compares the
	 * time with a bound of its own, and does the whole lookup again if the entry is older, as
	 * it would without it.
	 *
	 * The time only grows. It is ignored if the member is known in the room (an edition of it
	 * was received there), and forgotten when an edition is, see
	 * {@link #recordMemberEdition(String, String, long, long)}.
	 *
	 * @param time When the lookup ended, in milliseconds since 1970-01-01 UTC, by the clock of
	 *     the node. {@link #pruneKnownMembers(long)} forgets it {@link #NO_EDITION_RETENTION}
	 *     later, unless a later lookup finds nothing again.
	 */
	public void recordNoEditionFound(String room, String identity, long time) {
		checkValue("room", room, false);
		checkValue("identity", identity, false);
		checkTime("time", time);
		synchronized(membersLock) {
			Map<String, KnownMember> roomMembers = members.get(room);
			if(roomMembers != null && roomMembers.containsKey(identity))
				return;
			TreeMap<String, Long> lookups = noEditionFound.get(room);
			if(lookups == null) {
				lookups = new TreeMap<String, Long>();
				noEditionFound.put(room, lookups);
			}
			Long old = lookups.get(identity);
			if(old == null || old < time) {
				lookups.put(identity, time);
				membersDirty = true;
			}
		}
	}

	/** When the last USK lookup of a member in a room found no edition, or {@link #NO_TIME}:
	 *  none did, or an edition of the member was received there since, see
	 *  {@link #recordNoEditionFound(String, String, long)}. */
	public long getNoEditionFoundTime(String room, String identity) {
		synchronized(membersLock) {
			Map<String, Long> lookups = noEditionFound.get(room);
			Long time = lookups == null ? null : lookups.get(identity);
			return time == null ? NO_TIME : time;
		}
	}

	/**
	 * Forgets the members from whom no edition was received in a room for more than
	 * {@link #KNOWN_MEMBER_RETENTION}: they are no longer "known in the room" (protocol,
	 * section 6.1). Their highest message number read goes with them. It forgets as well the
	 * lookups which found no edition, see {@link #recordNoEditionFound(String, String, long)},
	 * whose time is older than {@link #NO_EDITION_RETENTION}: the time of the last lookup which
	 * found nothing is the one which counts. It is written by the next
	 * {@link #flushMembers()}.
	 *
	 * @param now In milliseconds since 1970-01-01 UTC.
	 * @return The number of entries removed, of both kinds.
	 */
	public int pruneKnownMembers(long now) {
		checkTime("now", now);
		long limit = now - KNOWN_MEMBER_RETENTION;
		int removed = 0;
		long lookupLimit = now - NO_EDITION_RETENTION;
		synchronized(membersLock) {
			Iterator<TreeMap<String, Long>> lookupRooms = noEditionFound.values().iterator();
			while(lookupRooms.hasNext()) {
				TreeMap<String, Long> lookups = lookupRooms.next();
				Iterator<Long> times = lookups.values().iterator();
				while(times.hasNext()) {
					if(times.next() < lookupLimit) {
						times.remove();
						removed++;
					}
				}
				if(lookups.isEmpty())
					lookupRooms.remove();
			}
			Iterator<TreeMap<String, KnownMember>> rooms = members.values().iterator();
			while(rooms.hasNext()) {
				TreeMap<String, KnownMember> roomMembers = rooms.next();
				Iterator<KnownMember> entries = roomMembers.values().iterator();
				while(entries.hasNext()) {
					if(entries.next().getLastReceivedTime() < limit) {
						entries.remove();
						removed++;
					}
				}
				if(roomMembers.isEmpty())
					rooms.remove();
			}
			if(removed > 0)
				membersDirty = true;
		}
		return removed;
	}

	/**
	 * Writes the known members if they changed. The engine calls it every
	 * {@link #MEMBERS_FLUSH_INTERVAL}; {@link #close()} calls it too. The members can be read
	 * and changed while it writes.
	 *
	 * @return True if something was written.
	 * @throws IOException if the write failed. The changes stay to be written by the next call.
	 */
	public boolean flushMembers() throws IOException {
		synchronized(membersWriteLock) {
			SimpleFieldSet snapshot;
			synchronized(membersLock) {
				if(!membersDirty)
					return false;
				snapshot = encodeMembers(members, noEditionFound);
				membersDirty = false;
			}
			try {
				membersFile.write(snapshot);
			} catch(IOException e) {
				synchronized(membersLock) {
					membersDirty = true;
				}
				throw e;
			}
			return true;
		}
	}

	/** Writes what is not written yet, that is the known members. The store can still be used
	 *  afterwards. */
	@Override
	public void close() throws IOException {
		flushMembers();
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
	 * a carriage return would split its line, and a lone surrogate would be written as '?'. The
	 * real validation of identity IDs, room names and texts is done by the protocol code, before
	 * they reach the store.
	 */
	static void checkValue(String what, String value, boolean allowEmpty) {
		if(value == null)
			throw new NullPointerException("The " + what + " is null");
		if(!allowEmpty && value.isEmpty())
			throw new IllegalArgumentException("The " + what + " is empty");
		for(int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if(c == '\n' || c == '\r')
				throw new IllegalArgumentException("The " + what + " contains a line break");
			if(Character.isHighSurrogate(c) && i + 1 < value.length()
					&& Character.isLowSurrogate(value.charAt(i + 1))) {
				i++;
			} else if(Character.isSurrogate(c)) {
				throw new IllegalArgumentException("The " + what + " contains a lone surrogate");
			}
		}
	}

	/** Refuses a time which is not in milliseconds, see {@link #MIN_PLAUSIBLE_TIME}. */
	static void checkTime(String what, long time) {
		if(time < MIN_PLAUSIBLE_TIME || time >= MAX_PLAUSIBLE_TIME)
			throw new IllegalArgumentException("The " + what + " is not a time in milliseconds "
				+ "since 1970: " + time);
	}

	/** Must be called with the lock held. */
	private void checkMayPublish(String identity) {
		checkValue("identity", identity, false);
		if(!identity.equals(getPublishingIdentity()))
			throw new IllegalStateException(identity + " may not publish: the publishing "
				+ "identity is " + getPublishingIdentity());
	}

	/** Must be called with the lock held. */
	private void saveState(State next) throws IOException {
		stateFile.write(encodeState(next));
		state = next;
	}

	/** Records the inserts which were in flight when the node stopped as failed now. Must be
	 *  called with the lock held. */
	private void endInsertsInFlight(long now) throws IOException {
		State next = state.copy();
		boolean changed = false;
		for(Publication publication : state.publications.values()) {
			if(publication.inFlight.isEmpty())
				continue;
			Logger.warning(this, "An insert of " + publication.identity + " in "
				+ publication.room + " was in flight when the node stopped.");
			Publication ended = publication.copy();
			ended.inFlight.clear();
			ended.lastFailureTime = Math.max(ended.lastFailureTime, now);
			next.publications.put(key(ended.identity, ended.room), ended);
			postponeSwitch(next, ended.identity, now);
			changed = true;
		}
		if(changed)
			saveState(next);
	}

	/** If the identity is the previous one of the pending switch, makes the switch wait for the
	 *  expiry of an insert which ended at that time. */
	private static void postponeSwitch(State next, String identity, long time) {
		PendingSwitch pending = next.pendingSwitch;
		if(pending == null || !identity.equals(pending.getPreviousIdentity()))
			return;
		long earliest = time + MEMBER_EXPIRY + next.switchDelay.delay;
		if(earliest > pending.getEarliestPublishTime())
			next.pendingSwitch = pending.withEarliestPublishTime(earliest);
	}

	private static String key(String identity, String room) {
		checkValue("identity", identity, false);
		checkValue("room", room, false);
		return identity + KEY_SEPARATOR + room;
	}

	private static Publication getPublication(State state, String identity, String room) {
		Publication publication = state.publications.get(key(identity, room));
		return publication != null ? publication : new Publication(identity, room);
	}

	private static Iterable<Publication> getPublications(State state, String identity) {
		checkValue("identity", identity, false);
		// The keys of an identity are those between "identity\n" and "identity\u000b".
		SortedMap<String, Publication> ofIdentity = state.publications.subMap(
			identity + KEY_SEPARATOR, identity + (char) (KEY_SEPARATOR + 1));
		return ofIdentity.values();
	}

	private static long getInsertsStarted(State state, String identity) {
		long started = 0;
		for(Publication publication : getPublications(state, identity))
			started += publication.insertsStarted;
		return started;
	}

	/** The latest time at which an insert of the identity may have reached the network:
	 *  completed, failed, or started and still in flight. */
	private static long getLatestInsertTime(State state, String identity) {
		long latest = NO_TIME;
		for(Publication publication : getPublications(state, identity)) {
			latest = Math.max(latest, publication.lastEditionTime);
			latest = Math.max(latest, publication.lastFailureTime);
			latest = Math.max(latest, publication.getLastInsertStart());
		}
		return latest;
	}

	private static boolean hasInsertInFlight(State state, String identity) {
		for(Publication publication : getPublications(state, identity)) {
			if(!publication.inFlight.isEmpty())
				return true;
		}
		return false;
	}

	/** The part of the state written to {@value #STATE_FILE_NAME}. Copied before a change: see
	 *  {@link StateStore#state}. */
	private static final class State {
		String identity;
		PendingSwitch pendingSwitch;
		SwitchDelay switchDelay;
		final TreeSet<String> rooms = new TreeSet<String>();
		final TreeSet<String> ignored = new TreeSet<String>();
		/** By {@link StateStore#key(String, String)}. The values are never changed once in a
		 *  map: they are copied, see {@link Publication#copy()}. */
		final TreeMap<String, Publication> publications = new TreeMap<String, Publication>();
		/** By {@link StateStore#key(String, String)}. */
		final TreeMap<String, OwnTopic> topics = new TreeMap<String, OwnTopic>();

		State copy() {
			State copy = new State();
			copy.identity = identity;
			copy.pendingSwitch = pendingSwitch;
			copy.switchDelay = switchDelay;
			copy.rooms.addAll(rooms);
			copy.ignored.addAll(ignored);
			copy.publications.putAll(publications);
			copy.topics.putAll(topics);
			return copy;
		}
	}

	/** The random delay drawn for a switch away from an identity, kept for as long as the
	 *  identity starts no other insert. Immutable. */
	private static final class SwitchDelay {
		final String identity;
		/** The total of {@link Publication#insertsStarted} of the identity at the draw. */
		final long insertsStarted;
		final long delay;

		SwitchDelay(String identity, long insertsStarted, long delay) {
			this.identity = identity;
			this.insertsStarted = insertsStarted;
			this.delay = delay;
		}
	}

	/** What an own identity publishes in a room. */
	private static final class Publication {
		final String identity;
		final String room;
		long nextMessageNumber;
		long nextEdition;
		/** Counts the inserts started, to know whether a switch delay may be drawn again. */
		long insertsStarted;
		/** The highest edition whose insert started, or -1. */
		long lastEditionStarted = -1;
		long lastEditionTime = NO_TIME;
		long lastFailureTime = NO_TIME;
		/** When each insert in flight started, by its edition. Only the last start is written to
		 *  the disk: after a crash, it is enough to know that an insert was in flight. */
		final TreeMap<Long, Long> inFlight = new TreeMap<Long, Long>();
		/** Unmodifiable, sorted by number. */
		List<PublishedMessage> lastMessages = Collections.emptyList();

		Publication(String identity, String room) {
			this.identity = identity;
			this.room = room;
		}

		Publication copy() {
			Publication copy = new Publication(identity, room);
			copy.nextMessageNumber = nextMessageNumber;
			copy.nextEdition = nextEdition;
			copy.insertsStarted = insertsStarted;
			copy.lastEditionStarted = lastEditionStarted;
			copy.lastEditionTime = lastEditionTime;
			copy.lastFailureTime = lastFailureTime;
			copy.inFlight.putAll(inFlight);
			copy.lastMessages = lastMessages;
			return copy;
		}

		/** When the last insert in flight started, or {@link StateStore#NO_TIME}. */
		long getLastInsertStart() {
			return inFlight.isEmpty() ? NO_TIME : Collections.max(inFlight.values());
		}
	}

	// Encoding -------------------------------------------------------------------------------

	private static SimpleFieldSet encodeState(State state) {
		SimpleFieldSet fs = new SimpleFieldSet(true);
		fs.put("Version", FORMAT_VERSION);
		fs.putSingle("Identity", state.identity);
		if(state.pendingSwitch != null) {
			fs.putSingle("PendingSwitch.Previous", state.pendingSwitch.getPreviousIdentity());
			fs.put("PendingSwitch.EarliestPublishTime",
				state.pendingSwitch.getEarliestPublishTime());
		}
		if(state.switchDelay != null) {
			fs.putSingle("SwitchDelay.Identity", state.switchDelay.identity);
			fs.put("SwitchDelay.InsertsStarted", state.switchDelay.insertsStarted);
			fs.put("SwitchDelay.Delay", state.switchDelay.delay);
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
			fs.put(prefix + "InsertsStarted", publication.insertsStarted);
			if(publication.lastEditionStarted >= 0)
				fs.put(prefix + "LastEditionStarted", publication.lastEditionStarted);
			putTime(fs, prefix + "LastEditionTime", publication.lastEditionTime);
			putTime(fs, prefix + "LastFailureTime", publication.lastFailureTime);
			putTime(fs, prefix + "InsertStartTime", publication.getLastInsertStart());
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
		i = 0;
		for(Map.Entry<String, OwnTopic> topic : state.topics.entrySet()) {
			String prefix = "Topic." + i++ + ".";
			int separator = topic.getKey().indexOf(KEY_SEPARATOR);
			fs.putSingle(prefix + "Identity", topic.getKey().substring(0, separator));
			fs.putSingle(prefix + "Room", topic.getKey().substring(separator + 1));
			fs.putSingle(prefix + "Text", topic.getValue().getText());
			fs.put(prefix + "Time", topic.getValue().getTime());
		}
		return fs;
	}

	private static void putTime(SimpleFieldSet fs, String key, long time) {
		if(time != NO_TIME)
			fs.put(key, time);
	}

	private static State decodeState(SimpleFieldSet fs) throws IOException {
		checkVersion(fs);
		State state = new State();
		state.identity = getOptionalValue(fs, "Identity");
		if(fs.subset("SwitchDelay") != null) {
			long delay = getLong(fs, "SwitchDelay.Delay");
			if(delay > MAX_SWITCH_DELAY)
				throw new IOException("Invalid SwitchDelay.Delay: " + delay);
			state.switchDelay = new SwitchDelay(getValue(fs, "SwitchDelay.Identity"),
				getLong(fs, "SwitchDelay.InsertsStarted"), delay);
		}
		if(fs.subset("PendingSwitch") != null) {
			if(state.identity == null)
				throw new IOException("A switch is pending but no identity is in use");
			state.pendingSwitch = new PendingSwitch(getValue(fs, "PendingSwitch.Previous"),
				state.identity, getLong(fs, "PendingSwitch.EarliestPublishTime"));
			if(state.switchDelay == null || !state.switchDelay.identity.equals(
					state.pendingSwitch.getPreviousIdentity()))
				throw new IOException("A switch is pending without its delay");
		}
		state.rooms.addAll(getValues(fs, "JoinedRoom"));
		state.ignored.addAll(getValues(fs, "IgnoredIdentity"));
		for(SimpleFieldSet entry : getSubsets(fs, "Publication")) {
			Publication publication = new Publication(getValue(entry, "Identity"),
				getValue(entry, "Room"));
			publication.nextMessageNumber = getLong(entry, "NextMessageNumber");
			publication.nextEdition = getLong(entry, "NextEdition");
			publication.insertsStarted = getLong(entry, "InsertsStarted");
			if(getOptionalValue(entry, "LastEditionStarted") != null)
				publication.lastEditionStarted = getLong(entry, "LastEditionStarted");
			publication.lastEditionTime = getOptionalTime(entry, "LastEditionTime");
			publication.lastFailureTime = getOptionalTime(entry, "LastFailureTime");
			long insertStart = getOptionalTime(entry, "InsertStartTime");
			if(insertStart != NO_TIME)
				publication.inFlight.put(publication.nextEdition, insertStart);
			List<PublishedMessage> messages = new ArrayList<PublishedMessage>();
			for(SimpleFieldSet message : getSubsets(entry, "Message")) {
				messages.add(new PublishedMessage(getLong(message, "Number"),
					getLong(message, "Time"), getValue(message, "Text", true),
					Boolean.parseBoolean(getOptionalValue(message, "Action"))));
			}
			Collections.sort(messages, (a, b) -> Long.compare(a.getNumber(), b.getNumber()));
			if(!messages.isEmpty() && publication.nextMessageNumber
					<= messages.get(messages.size() - 1).getNumber())
				throw new IOException("NextMessageNumber is not above the messages kept");
			publication.lastMessages = Collections.unmodifiableList(messages);
			if(state.publications.put(key(publication.identity, publication.room), publication)
					!= null)
				throw new IOException("Twice the same publication: " + publication.identity
					+ " in " + publication.room);
		}
		// A topic which breaks a rule of the protocol, or of a room no longer joined, is only
		// dropped: it is cosmetic, and must not make the counters impossible to load. The next
		// write leaves it out.
		Set<String> topicKeys = new TreeSet<String>();
		for(SimpleFieldSet entry : getSubsets(fs, "Topic")) {
			String identity = getValue(entry, "Identity");
			String room = getValue(entry, "Room");
			String text = getValue(entry, "Text", true);
			long time = getLong(entry, "Time");
			String key = key(identity, room);
			if(!topicKeys.add(key))
				throw new IOException("Twice the same topic: " + identity + " in " + room);
			if(!state.rooms.contains(room)) {
				Logger.warning(StateStore.class, "Dropping the topic of " + identity + " in "
					+ room + ", which is not joined.");
				continue;
			}
			try {
				state.topics.put(key, new OwnTopic(text, time));
			} catch(IllegalArgumentException e) {
				Logger.warning(StateStore.class, "Dropping the invalid topic of " + identity
					+ " in " + room + ": " + e.getMessage());
			}
		}
		return state;
	}

	/** What {@value #MEMBERS_FILE_NAME} holds. */
	private static final class Members {
		final Map<String, TreeMap<String, KnownMember>> members =
			new TreeMap<String, TreeMap<String, KnownMember>>();
		final Map<String, TreeMap<String, Long>> noEditionFound =
			new TreeMap<String, TreeMap<String, Long>>();
	}

	private static SimpleFieldSet encodeMembers(
			Map<String, TreeMap<String, KnownMember>> members,
			Map<String, TreeMap<String, Long>> noEditionFound) {
		SimpleFieldSet fs = new SimpleFieldSet(true);
		fs.put("Version", FORMAT_VERSION);
		TreeSet<String> rooms = new TreeSet<String>(members.keySet());
		rooms.addAll(noEditionFound.keySet());
		int r = 0;
		for(String room : rooms) {
			String roomPrefix = "Room." + r++ + ".";
			fs.putSingle(roomPrefix + "Name", room);
			Map<String, KnownMember> roomMembers = members.get(room);
			if(roomMembers == null)
				roomMembers = Collections.emptyMap();
			int i = 0;
			for(Map.Entry<String, KnownMember> member : roomMembers.entrySet()) {
				String prefix = roomPrefix + "Member." + i++ + ".";
				fs.putSingle(prefix + "Identity", member.getKey());
				fs.put(prefix + "Edition", member.getValue().getLastEdition());
				fs.put(prefix + "Received", member.getValue().getLastReceivedTime());
				if(member.getValue().getHighestMessageRead() != KnownMember.NO_MESSAGE)
					fs.put(prefix + "HighestMessageRead",
						member.getValue().getHighestMessageRead());
			}
			Map<String, Long> lookups = noEditionFound.get(room);
			if(lookups == null)
				continue;
			i = 0;
			for(Map.Entry<String, Long> lookup : lookups.entrySet()) {
				String prefix = roomPrefix + "NoEditionFound." + i++ + ".";
				fs.putSingle(prefix + "Identity", lookup.getKey());
				fs.put(prefix + "Time", lookup.getValue());
			}
		}
		return fs;
	}

	private static Members decodeMembers(SimpleFieldSet fs) throws IOException {
		checkVersion(fs);
		Members decoded = new Members();
		Set<String> rooms = new TreeSet<String>();
		for(SimpleFieldSet room : getSubsets(fs, "Room")) {
			String name = getValue(room, "Name");
			if(!rooms.add(name))
				throw new IOException("Twice the same room: " + name);
			TreeMap<String, KnownMember> roomMembers = new TreeMap<String, KnownMember>();
			for(SimpleFieldSet member : getSubsets(room, "Member")) {
				String identity = getValue(member, "Identity");
				String read = member.get("HighestMessageRead");
				KnownMember known = new KnownMember(getLong(member, "Edition"),
					getLong(member, "Received"), read == null ? KnownMember.NO_MESSAGE
						: parseLong("HighestMessageRead", read));
				if(roomMembers.put(identity, known) != null)
					throw new IOException("Twice the same member: " + identity);
			}
			TreeMap<String, Long> lookups = new TreeMap<String, Long>();
			for(SimpleFieldSet lookup : getSubsets(room, "NoEditionFound")) {
				String identity = getValue(lookup, "Identity");
				if(roomMembers.containsKey(identity))
					throw new IOException("A lookup found no edition of a known member: "
						+ identity);
				if(lookups.put(identity, getTime(lookup, "Time")) != null)
					throw new IOException("Twice the same lookup: " + identity);
			}
			if(!roomMembers.isEmpty())
				decoded.members.put(name, roomMembers);
			if(!lookups.isEmpty())
				decoded.noEditionFound.put(name, lookups);
		}
		return decoded;
	}

	/** A file of a later, unknown format is refused rather than overwritten: a downgrade of
	 *  Freechat must not lose the counters. */
	private static void checkVersion(SimpleFieldSet fs) throws IOException {
		String version = fs.get("Version");
		int parsed;
		try {
			parsed = Integer.parseInt(version);
		} catch(NumberFormatException e) {
			throw new IOException("Invalid format version: " + version);
		}
		if(parsed > FORMAT_VERSION)
			throw new UnsupportedFormatException("Format version " + parsed + " is of a later "
				+ "version of Freechat: this one knows up to " + FORMAT_VERSION);
		if(parsed != FORMAT_VERSION)
			throw new IOException("Invalid format version: " + version);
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

	/** Counters and times are never negative. */
	private static long getLong(SimpleFieldSet fs, String key) throws IOException {
		return parseLong(key, getValue(fs, key));
	}

	/** A time between {@link #MIN_PLAUSIBLE_TIME} and {@link #MAX_PLAUSIBLE_TIME}. */
	private static long getTime(SimpleFieldSet fs, String key) throws IOException {
		long time = getLong(fs, key);
		try {
			checkTime(key, time);
		} catch(IllegalArgumentException e) {
			throw new IOException(e.getMessage(), e);
		}
		return time;
	}

	private static long getOptionalTime(SimpleFieldSet fs, String key) throws IOException {
		String value = fs.get(key);
		return value == null ? NO_TIME : parseLong(key, value);
	}

	private static long parseLong(String key, String value) throws IOException {
		long parsed;
		try {
			parsed = Long.parseLong(value);
		} catch(NumberFormatException e) {
			throw new IOException("Invalid " + key + ": " + value);
		}
		if(parsed < 0)
			throw new IOException("Negative " + key + ": " + value);
		return parsed;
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
