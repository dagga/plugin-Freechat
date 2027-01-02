/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import freenet.support.Logger;
import plugins.Freechat.engine.PublisherListener.FailureReason;
import plugins.Freechat.engine.PublisherListener.OwnPresence;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionCandidate;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.EncodedEdition;
import plugins.Freechat.protocol.IdentityIds;
import plugins.Freechat.protocol.InvalidEditionException;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.TextRules;
import plugins.Freechat.protocol.Topic;
import plugins.Freechat.store.OwnTopic;
import plugins.Freechat.store.PendingSwitch;
import plugins.Freechat.store.PublishedMessage;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.EditionInserter;
import plugins.Freechat.transport.LatestEditionLookup;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.wot.OwnIdentity;

/**
 * Publishes the editions of the active own identity in the rooms which the user joined,
 * doc/protocol.md sections 4, 5 and 7. It does not read: fetching the editions of the other
 * members is the reading side's work.
 *
 * <h2>Threads</h2>
 * Every public method must be called on the engine's thread, from a job of the
 * {@link EngineExecutor}, and throws {@link IllegalStateException} otherwise. The state of the
 * publisher is touched only there, without locks; the callbacks of the transport only hand a
 * job to the executor. The {@link PublisherListener} and the {@link SeenSource} are called on
 * the same thread.
 *
 * <h2>When an edition is inserted (section 5)</h2>
 * <ul>
 * <li><b>Messages and topic:</b> {@link #MIN_INSERT_DELAY} to {@link #MAX_INSERT_DELAY}, at
 *     random, after the first message or topic change which is not in an edition yet. The
 *     edition holds every message sent until then. Messages which do not fit go into the next
 *     edition, which is inserted at once.</li>
 * <li><b>Follow-up:</b> {@link #MIN_FOLLOW_UP_DELAY} to {@link #MAX_FOLLOW_UP_DELAY} after the
 *     insert of an edition with new messages started, if no other edition followed: it
 *     repeats the last messages.</li>
 * <li><b>Presence:</b> when nothing was inserted in the room for {@link #MIN_PRESENCE_INTERVAL}
 *     to {@link #MAX_PRESENCE_INTERVAL}, counted from the success of the last insert, for as
 *     long as the room is joined and the node runs. A follow-up or a presence edition which falls
 *     due after a new message, but before the end of its delay, gives way to its edition.</li>
 * <li><b>Join:</b> at once, with the messages and topic queued meanwhile.</li>
 * <li><b>Start:</b> {@link #start(OwnIdentity)} draws one delay of 0 to
 *     {@link #MAX_STARTUP_DELAY} for all the rooms (section 7.1). Until it ends, nothing is
 *     inserted: the rooms of the store, the rooms joined meanwhile, the messages and the topic
 *     wait for its end, then each room gets its join edition with what was queued.</li>
 * <li><b>Part:</b> one edition with {@code Presence=leaving}, at once like a join, after the
 *     inserts in flight and with the messages still queued; if they do not all fit, an edition
 *     with {@code Presence=here} publishes them first. If nothing with {@code Presence=here}
 *     was inserted in the room since the start or the switch, for example during the delay at
 *     startup, nothing is published, since a {@code leaving} would end the delay, and the
 *     queued messages fail. Nothing is published at {@link #terminate()} nor at a switch of
 *     identity.</li>
 * </ul>
 * Every edition repeats the topic which the identity set in the room, the last 2 messages of
 * the previous editions (section 4.3) and as many {@code Seen} entries as fit (section 6.1),
 * and carries times rounded down to the minute. The edition, the topic and the message times
 * are those of the moment of the insert, of the topic change and of the message sent, except
 * that a message which waited more than {@link #MAX_MESSAGE_DELAY} gets the time of its
 * edition (section 5), since readers would hide it otherwise.
 *
 * <h2>Inserts which overlap</h2>
 * An insert takes about a minute, much longer than the pause between two messages. So an edition
 * does not wait for the insert of the one before it: up to {@link #MAX_INSERTS_IN_FLIGHT} are in
 * flight per identity and room, each recorded with
 * {@link StateStore#beginInsert(String, String, long, long)}. They may end in any order. The
 * messages in flight are repeated as the published ones are: an edition which succeeds publishes
 * those which it repeats too, whatever becomes of the edition which held them first. Nothing
 * overlaps:
 * <ul>
 * <li>the first edition in the room since the start, the join or the switch: its success shows
 *     that the counters are right;</li>
 * <li>a presence or a {@code leaving} edition with the inserts before it: it only starts once
 *     they ended. A message sent during the insert of a presence edition does not wait for it,
 *     but nothing follows a {@code leaving} one;</li>
 * <li>an edition whose insert failed: nothing new is inserted in the room until the inserts in
 *     flight ended, then each edition which failed is settled as below, one at a time, the
 *     earliest one first. The next insert which succeeds allows them to overlap again.</li>
 * </ul>
 *
 * <h2>Failures</h2>
 * When an insert fails:
 * <ul>
 * <li>{@link TransportFailure.Kind#TRANSIENT}: the edition is inserted again at the same
 *     edition number after a delay of {@link #FIRST_RETRY_DELAY}, doubled after each failure
 *     in a row up to {@link #MAX_RETRY_DELAY}, with a jitter of ± 20 %, until it succeeds. The
 *     inserts which were in flight together when one failed count as one failure. For
 *     {@link #MAX_UNCHANGED_RETRY_AGE} after its composition, unless one of its messages got
 *     older than {@link #MAX_MESSAGE_DELAY} since, the same bytes are inserted: if
 *     the failed insert reached the network after all, fred accepts the same data under the
 *     same key, where other data would collide. After that its {@code Time} would mislead the
 *     readers, so it is composed again with the same messages and numbers and a fresh time; a
 *     collision with the earlier attempt is then recognized as below. What was queued
 *     meanwhile waits for the next edition.</li>
 * <li>{@link TransportFailure.Kind#COLLISION}: the edition number <i>N</i> is used already:
 *     by an earlier attempt of the same edition which reached the network, by an insert which
 *     the node made before a crash and did not record, or by the same identity on another
 *     node. The counters are checked as at the first insert in a room (below), from <i>N</i>
 *     itself, so that the highest message number of <i>N</i> or of a later edition is read.
 *     If <i>N</i> is the latest edition, holds the presence and the new messages of the attempt,
 *     and is not older than it, it was an earlier attempt of this node: it is recorded as
 *     inserted, and a topic set since goes into the next edition, at once. If a later edition
 *     exists, <i>N</i> is compared in the same way when an earlier attempt may have reached the
 *     network, that is when the edition was composed again. Otherwise
 *     the next edition is raised past the latest, and the messages go back to the queue with
 *     new numbers, since their numbers may be used too; the abandoned numbers leave a gap,
 *     which readers tolerate. The messages which a later edition published by repeating them
 *     stay out of it. The editions after <i>N</i> which failed give their messages back to the
 *     queue too, if the edition found uses their numbers or if they would overtake a message
 *     sent before. From the second collision in a row, the next insert waits as
 *     after a transient failure, so that two nodes using the same identity do not loop.</li>
 * <li>{@link TransportFailure.Kind#FATAL}: logged; the edition is dropped, its new messages are
 *     reported failed to the listener, and the next insert in the room waits as after a
 *     transient failure, so that a broken key does not loop. Its number is used again, unless a
 *     later edition was inserted: then it stays unused. A dropped {@code leaving} edition still
 *     ends the room.</li>
 * </ul>
 * If the store cannot write the outcome of an insert, it still marks the insert as in flight:
 * the outcome is kept and written again before the next insert of the identity in the room and
 * before a switch completes, with the same delays as a failed insert. A failure to number the
 * messages, to write the topic or to begin an insert is retried the same way.
 *
 * <h2>Counters at the first insert in a room</h2>
 * If {@link StateStore#hasPublicationRecord(String, String)} is false, the directory of
 * Freechat may have been wiped after the identity published in the room. Before its first
 * insert there, the publisher looks up the identity's own latest edition with
 * {@link LatestEditionLookup}, fetches it with {@link EditionFetcher} to read its highest
 * message number, and passes both to
 * {@link StateStore#raiseCounters(String, String, long, long)}. A failed lookup or fetch is
 * retried with the same delays as an insert; a lookup which timed out after finding an edition
 * goes on from there at once. The room publishes nothing meanwhile. If the edition found
 * cannot be decoded, only the edition counter is raised. Messages get their numbers when they
 * first go into an edition, so a message sent before the check ends never gets a number which
 * the check would show to be used.
 *
 * The same check comes first if the node stopped while several inserts were in flight, see
 * {@link StateStore#mayHaveLaterEdition(String, String)}: a later edition may have reached the
 * network without the earlier one. Inserting the earlier one would then go unnoticed by the
 * readers, who went past it. A lookup does not go past a missing edition, so the editions whose
 * insert started are requested one by one, up to the last one or to two missing in a row: the
 * readers do not go past those either (section 6), so the room goes on before them, and an
 * edition further on collides later. An edition can only be fetched some time after its insert
 * started: the check waits for the end of the delay at startup, and for
 * {@link #LATER_EDITION_DELAY} after the last insert ended.
 *
 * <h2>Switch of identity (section 7.2)</h2>
 * {@link #switchIdentity(OwnIdentity)} asks the store, which decides when the new identity may
 * publish. The previous identity stops at once: its timers, checks and retries end and its
 * queued messages fail; the inserts in flight finish, and their outcomes are recorded, never
 * retried. The publisher calls {@link StateStore#completeSwitchIfDue(long)} at the time of the
 * switch, then every {@link #SWITCH_CHECK_INTERVAL} while an insert of the previous identity is
 * in flight, and when it ends. Then the new identity joins each room at once, still after the
 * delay at startup. Messages cannot be sent meanwhile. Reading goes on: it is not done here.
 * Switching back to the previous identity before the switch completed takes over its inserts
 * still in flight.
 *
 * The date hints of the previous identity which are not inserted yet are cancelled, see
 * {@link EditionInserter#cancelDateHints}: they follow a presence edition after up to 10 min,
 * and their bulk inserts may last until the new identity publishes.
 *
 * The store decides with the clock of the computer, which may be set meanwhile. So the publisher
 * also measures the time without it: the switch never completes less than
 * {@link StateStore#MEMBER_EXPIRY} after the last insert of the session ended, and completes at
 * the latest {@link #MAX_SWITCH_WAIT} after it, or after the start.
 *
 * <h2>Clocks</h2>
 * The times published and stored are those of the clock of the computer. When an edition is due
 * depends only on {@link EngineExecutor#elapsedMillis()}, so that a node whose clock is set back
 * does not fall silent, nor publish early if it is set forward.
 *
 * <h2>Termination</h2>
 * {@link #terminate()} cancels every timer, lookup, fetch and insert, and records the inserts in
 * flight as failed, since whether they reached the network is unknown. It must run on the
 * engine's thread, so the plugin runs it in a job and waits for it, then terminates the
 * transport, then shuts the executor down, then closes the store. Without it, or if the store
 * cannot write, the transport's termination cancels the requests anyway, and the store records
 * the inserts which were in flight as failed when it is loaded again.
 *
 * <h2>The topic of the identity</h2>
 * {@link #setTopic(RoomName, String)} writes the topic to the store with
 * {@link StateStore#setOwnTopic(String, String, String, long)}, and the editions carry the topic
 * as the store holds it, so that they repeat it after a restart too (section 5). It belongs to
 * the identity: each room loads the topic of the identity which publishes, from
 * {@link StateStore#getOwnTopic(String, String)}, at the start and whenever an identity starts
 * publishing, after a switch or a switch back. A topic which the store failed to write is kept,
 * and written again before the next insert of the identity in the room, which waits for it with
 * the delays of a failed insert: an edition never carries a topic which a restart would lose. If
 * the identity stops publishing or the publisher terminates before it is written, it is logged
 * as lost.
 *
 * Leaving the room drops the topic in the store, as {@link StateStore#leaveRoom(String)} does.
 * The {@code leaving} edition, and an edition with {@code Presence=here} which it may need
 * first, still repeat it: they end the topic's life in the room. A join after the part, before
 * or during the insert of the {@code leaving} edition, starts without a topic, as the store
 * does: the topic in memory is cleared rather than written again.
 *
 * <h2>Kept in memory only</h2>
 * The messages not published yet are not written to the store: after a restart, they are lost.
 * The messages published, the counters, the joined rooms and the topic are in the store.
 */
public final class Publisher {

	/** The delay before the edition of a new message or topic is drawn from this... */
	public static final long MIN_INSERT_DELAY = TimeUnit.SECONDS.toMillis(2);
	/** ...to this, inclusive (section 5). */
	public static final long MAX_INSERT_DELAY = TimeUnit.SECONDS.toMillis(8);

	/** At most this many editions are in flight per room. In the measurement of overlapping
	 *  inserts, without a limit, there were rarely more (doc/measurements.md section 8). */
	public static final int MAX_INSERTS_IN_FLIGHT = 5;

	/** The delay of the follow-up after the insert of an edition with new messages started is
	 *  drawn from this... */
	public static final long MIN_FOLLOW_UP_DELAY = TimeUnit.SECONDS.toMillis(20);
	/** ...to this, inclusive (section 5). */
	public static final long MAX_FOLLOW_UP_DELAY = TimeUnit.SECONDS.toMillis(30);

	/** A presence edition follows the last insert after a time drawn from this... */
	public static final long MIN_PRESENCE_INTERVAL = TimeUnit.MINUTES.toMillis(9);
	/** ...to this, inclusive: 10 min ± 1 min (section 5). */
	public static final long MAX_PRESENCE_INTERVAL = TimeUnit.MINUTES.toMillis(11);

	/** The delay at startup is drawn from 0 to this, inclusive (section 7.1). */
	public static final long MAX_STARTUP_DELAY = TimeUnit.MINUTES.toMillis(5);

	/** The delay before the first retry of a failed insert or counter check, ± 20 %. It
	 *  doubles after each failure in a row... */
	public static final long FIRST_RETRY_DELAY = TimeUnit.SECONDS.toMillis(15);
	/** ...up to this, ± 20 %. */
	public static final long MAX_RETRY_DELAY = TimeUnit.MINUTES.toMillis(5);

	/** For this long after its composition, an edition whose insert failed for a transient
	 *  reason is inserted again unchanged; later, it is composed again with a fresh time. */
	public static final long MAX_UNCHANGED_RETRY_AGE = TimeUnit.MINUTES.toMillis(10);

	/** A message which waited longer than this since it was sent is published with the time of
	 *  its edition (section 5). */
	public static final long MAX_MESSAGE_DELAY = TimeUnit.MINUTES.toMillis(5);

	/** The timeout of the lookup of the identity's own latest edition in a room, as the
	 *  reading side's. */
	public static final long LOOKUP_TIMEOUT = TimeUnit.MINUTES.toMillis(5);

	/** How often a due switch of identity is checked again while an insert of the previous
	 *  identity is in flight. */
	public static final long SWITCH_CHECK_INTERVAL = TimeUnit.SECONDS.toMillis(5);

	/** A switch lasts at most this long after the last insert of the previous identity. */
	public static final long MAX_SWITCH_WAIT =
		StateStore.MEMBER_EXPIRY + StateStore.MAX_SWITCH_DELAY;

	/** After a stop with several inserts in flight, the later editions are looked up this long
	 *  after the end of the last insert at the earliest, see the class description. */
	public static final long LATER_EDITION_DELAY = TimeUnit.MINUTES.toMillis(3);

	/** A time which never comes. */
	private static final long NEVER = Long.MAX_VALUE;

	private final EngineExecutor executor;
	private final StateStore store;
	private final EditionInserter inserter;
	private final LatestEditionLookup lookup;
	private final EditionFetcher fetcher;
	private final SeenSource seenSource;
	private final PublisherListener listener;
	private final Random random;

	private boolean started = false;
	private boolean terminated = false;
	private boolean startupOver = false;
	/** When the delay at startup ends, by {@link EngineExecutor#elapsedMillis()}. */
	private long startupEnd;
	/** How many messages were queued, to keep them in the order in which they were sent. */
	private long messagesQueued = 0;
	/** The messages whose edition failed, while another one which repeats them may publish them. */
	private final List<Queued> undecided = new ArrayList<Queued>();
	private Cancellable startupTimer;
	private Cancellable switchTimer;
	/** When the last insert of the session started or ended, by {@link #elapsed()}; before the
	 *  first one, when the publisher started. */
	private long lastInsertTime;
	/** Whether an insert started in the session. */
	private boolean inserted = false;
	/** The failures in a row to write the outcomes of inserts before completing a switch. */
	private int switchWriteFailures = 0;

	/** The keys of the identity in use, the view identity of the store. */
	private OwnIdentity identity;

	/** The ID of the identity whose rooms are in {@link #rooms}, or null if none publishes. */
	private String publishing;

	/** The IDs of the own identities of the node which the publisher heard of: never listed in
	 *  {@code Seen}. */
	private final Set<String> ownIdentities = new HashSet<String>();

	/** The rooms in which {@link #publishing} publishes: the rooms joined, and those left whose
	 *  {@code leaving} edition is not inserted yet. */
	private final Map<RoomName, RoomState> rooms = new TreeMap<RoomName, RoomState>();

	/** The inserts in flight of identities which no longer publish. */
	private final Set<InsertAttempt> orphans = new LinkedHashSet<InsertAttempt>();

	/** The inserts whose outcome the store failed to write, see the class description. */
	private final List<InsertAttempt> unrecorded = new ArrayList<InsertAttempt>();

	/** The presence last reported to the listener, by room. */
	private final Map<RoomName, OwnPresence> reportedPresence =
		new HashMap<RoomName, OwnPresence>();

	/**
	 * @param random The source of every random delay. A secure one in production, since the
	 *     delays hide when the user types and when the node starts.
	 */
	public Publisher(EngineExecutor executor, StateStore store, EditionInserter inserter,
			LatestEditionLookup lookup, EditionFetcher fetcher, SeenSource seenSource,
			PublisherListener listener, Random random) {
		if(executor == null || store == null || inserter == null || lookup == null
				|| fetcher == null || seenSource == null || listener == null || random == null)
			throw new NullPointerException();
		this.executor = executor;
		this.store = store;
		this.inserter = inserter;
		this.lookup = lookup;
		this.fetcher = fetcher;
		this.seenSource = seenSource;
		this.listener = listener;
		this.random = random;
	}

	// Entry points ----------------------------------------------------------------------------

	/**
	 * Starts publishing, once the node started: draws the delay at startup, then publishes in
	 * the rooms of the store with the identity which may publish, and goes on with a pending
	 * switch of identity.
	 *
	 * @param viewIdentity The own identity which {@link StateStore#getViewIdentity()} names, as
	 *     WoT gives it, or null if the store names none: then nothing is published until
	 *     {@link #switchIdentity(OwnIdentity)}.
	 * @throws IllegalArgumentException If the identity is not the one of the store.
	 * @throws IllegalStateException If already started, or not on the engine's thread.
	 */
	public void start(OwnIdentity viewIdentity) {
		checkThread();
		if(started)
			throw new IllegalStateException("Already started");
		String view = store.getViewIdentity();
		String given = viewIdentity == null ? null : viewIdentity.getID();
		if(!Objects.equals(view, given))
			throw new IllegalArgumentException("The identity in use is " + view + ", not "
				+ given);
		started = true;
		lastInsertTime = elapsed();
		if(terminated)
			return;
		identity = viewIdentity;
		if(given != null)
			ownIdentities.add(given);
		long delay = randomBetween(0, MAX_STARTUP_DELAY);
		startupEnd = elapsed() + delay;
		startupTimer = executor.schedule(job(new Runnable() {
			@Override public void run() {
				endStartupDelay();
			}
		}), delay);
		if(store.getPendingSwitch() != null)
			checkSwitch();
		else
			activate();
	}

	/**
	 * Adds to the own identities of the node, which the {@code Seen} entries never list
	 * (section 7.2): the plugin gives every own identity which WoT lists. The identities which
	 * the publisher and the store use are excluded even without this.
	 */
	public void addOwnIdentities(Collection<String> ids) {
		checkThread();
		ownIdentities.addAll(ids);
	}

	/**
	 * Joins a room: the store records it, and the identity which publishes, if any, inserts an
	 * edition with {@code Presence=here} at once, or at the end of the delay at startup. If the
	 * {@code leaving} edition of an earlier part is not inserted yet, it is dropped, or, if its
	 * insert started, followed by a new join.
	 *
	 * @return False if the room was joined already, or after {@link #terminate()}.
	 * @throws IOException If the store cannot be written: nothing changed.
	 */
	public boolean join(RoomName room) throws IOException {
		checkStarted();
		if(terminated || !store.joinRoom(room.toString()))
			return false;
		RoomState state = rooms.get(room);
		if(state != null) {
			if(state.isLeavingInsertStarted()) {
				// The room starts again after the leaving edition, from the store.
				state.rejoin = true;
			} else {
				state.leaving = false;
				// The part dropped the topic in the store, so it is dropped here too.
				state.topic = null;
				state.topicChanged = false;
				if(state.queue.isEmpty())
					state.messagesDue = NEVER;
			}
			reschedule(state);
		} else if(publishing != null)
			addRoom(room);
		else
			notifyPresence(room, OwnPresence.WAITING);
		return true;
	}

	/**
	 * Leaves a room explicitly: the store forgets it, and an edition with
	 * {@code Presence=leaving} is inserted, see the class description.
	 *
	 * @return False if the room was not joined, or after {@link #terminate()}.
	 * @throws IOException If the store cannot be written: nothing changed.
	 */
	public boolean part(RoomName room) throws IOException {
		checkStarted();
		if(terminated || !store.leaveRoom(room.toString()))
			return false;
		RoomState state = rooms.get(room);
		if(state == null) {
			notifyPresence(room, OwnPresence.ABSENT);
			return true;
		}
		state.rejoin = false;
		if(state.unwrittenTopic != null) {
			// The store dropped the topics of the room: the leaving edition still repeats it,
			// with a time which never goes back, as the store would have kept it.
			OwnTopic unwritten = state.unwrittenTopic;
			long time = seconds(unwritten.getTime());
			if(state.topic != null)
				time = Math.max(time, state.topic.getTime());
			state.topic = new Topic(unwritten.getText(), time);
			state.unwrittenTopic = null;
		}
		if(!state.announced) {
			dropRoom(state, FailureReason.ROOM_LEFT);
			notifyPresence(room, OwnPresence.ABSENT);
			return true;
		}
		state.leaving = true;
		reschedule(state);
		return true;
	}

	/**
	 * Queues a line which the user sent in a room. It is sanitized and split into messages of at
	 * most {@link TextRules#MAX_MESSAGE_BYTES} (section 4.4), each reported to
	 * {@link PublisherListener#messageQueued(OutgoingMessage)}.
	 *
	 * @param text The text, without the CTCP delimiters of an action.
	 * @param action True for an IRC {@code /me}: an empty action gives one empty message.
	 * @return The messages queued, in order: empty if nothing is left of the text. Null if no
	 *     message can be sent in the room: it is not joined, no identity may publish (a switch
	 *     is pending), or the publisher was terminated.
	 */
	public List<OutgoingMessage> sendMessage(RoomName room, String text, boolean action) {
		checkStarted();
		RoomState state = getSendableRoom(room);
		if(state == null)
			return null;
		List<String> texts = TextRules.split(TextRules.sanitize(text),
			TextRules.MAX_MESSAGE_BYTES);
		if(action && texts.isEmpty())
			texts = Collections.singletonList("");
		long now = now();
		List<OutgoingMessage> messages = new ArrayList<OutgoingMessage>(texts.size());
		for(String part : texts) {
			OutgoingMessage message = new OutgoingMessage(publishing, room, now, part, action);
			state.queue.add(new Queued(message, messagesQueued++));
			messages.add(message);
		}
		if(messages.isEmpty())
			return messages;
		if(state.messagesDue == NEVER)
			state.messagesDue = elapsed() + randomBetween(MIN_INSERT_DELAY, MAX_INSERT_DELAY);
		for(OutgoingMessage message : messages)
			notifyQueued(message);
		reschedule(state);
		return Collections.unmodifiableList(messages);
	}

	/**
	 * Sets the topic of the identity in a room: it is inserted as a message would be, and every
	 * later edition of the identity in the room repeats it until the room is left, after a
	 * restart or a switch of identity and back too, since the store keeps it. It is sanitized
	 * and shortened to {@link TextRules#MAX_TOPIC_BYTES}. An empty topic clears the room's topic
	 * (section 4.2). If the store cannot write it, it is written again before the next insert in
	 * the room, which waits for it: see the class description.
	 *
	 * @return False if the topic cannot be set, for the reasons of
	 *     {@link #sendMessage(RoomName, String, boolean)}.
	 */
	public boolean setTopic(RoomName room, String text) {
		checkStarted();
		RoomState state = getSendableRoom(room);
		if(state == null)
			return false;
		long now = now();
		String topic = TextRules.truncate(TextRules.sanitize(text), TextRules.MAX_TOPIC_BYTES);
		state.unwrittenTopic = new OwnTopic(topic, now);
		writeTopic(state);
		state.topicChanged = true;
		if(state.messagesDue == NEVER)
			state.messagesDue = elapsed() + randomBetween(MIN_INSERT_DELAY, MAX_INSERT_DELAY);
		reschedule(state);
		return true;
	}

	/**
	 * Makes another own identity the one in use, see the class description and
	 * {@link StateStore#switchIdentity(String, Random)}. Switching to the identity in use only
	 * updates its keys.
	 *
	 * @param target The identity, as WoT gives it. The caller checks that it has the context
	 *     {@code Freechat}.
	 * @return The pending switch, or null if the identity may publish.
	 * @throws IOException If the store cannot be written: nothing changed.
	 * @throws IllegalStateException After {@link #terminate()}.
	 */
	public PendingSwitch switchIdentity(OwnIdentity target) throws IOException {
		checkStarted();
		if(target == null)
			throw new NullPointerException();
		if(terminated)
			throw new IllegalStateException("Terminated");
		String previous = store.getViewIdentity();
		OwnIdentity previousKeys = identity;
		store.switchIdentity(target.getID(), random);
		identity = target;
		if(previous != null)
			ownIdentities.add(previous);
		ownIdentities.add(target.getID());
		String allowed = store.getPublishingIdentity();
		if(publishing != null && !publishing.equals(allowed)) {
			stopPublishing();
			inserter.cancelDateHints(previousKeys.getInsertURI());
		}
		if(store.getPendingSwitch() != null) {
			checkSwitch();
		} else {
			cancel(switchTimer);
			switchTimer = null;
			activate();
		}
		return store.getPendingSwitch();
	}

	/** The presence of the identity in use in a room, as last reported to the listener. */
	public OwnPresence getOwnPresence(RoomName room) {
		checkThread();
		RoomState state = rooms.get(room);
		if(state != null)
			return state.present ? OwnPresence.PRESENT : OwnPresence.WAITING;
		return store.getRooms().contains(room.toString()) ? OwnPresence.WAITING
			: OwnPresence.ABSENT;
	}

	/**
	 * Stops for good, see the class description: publishes nothing, cancels everything, and
	 * drops the queued messages without reporting them. Later calls of the other methods do
	 * nothing, except {@link #switchIdentity(OwnIdentity)}, which throws.
	 */
	public void terminate() {
		checkThread();
		if(terminated)
			return;
		flushOutcomes(null, null);
		for(RoomState state : rooms.values())
			writeTopicOrLog(state);
		terminated = true;
		cancel(startupTimer);
		cancel(switchTimer);
		startupTimer = null;
		switchTimer = null;
		for(RoomState state : rooms.values()) {
			cancelTimers(state);
			for(InsertAttempt attempt : state.inFlight)
				cancelInsert(attempt);
		}
		for(InsertAttempt attempt : orphans)
			cancelInsert(attempt);
		rooms.clear();
		orphans.clear();
		undecided.clear();
		publishing = null;
	}

	// Identity and rooms ----------------------------------------------------------------------

	private void endStartupDelay() {
		startupTimer = null;
		startupOver = true;
		for(RoomState state : new ArrayList<RoomState>(rooms.values()))
			reschedule(state);
	}

	/** Starts publishing in every room of the store, if an identity may publish. */
	private void activate() {
		String allowed = store.getPublishingIdentity();
		if(allowed == null || publishing != null)
			return;
		if(identity == null || !identity.getID().equals(allowed)) {
			Logger.error(this, "No keys for the identity which may publish: " + allowed);
			return;
		}
		publishing = allowed;
		for(String name : store.getRooms()) {
			RoomName room;
			try {
				room = RoomName.parse(name);
			} catch(IllegalArgumentException e) {
				Logger.error(this, "Invalid room in the store: " + name, e);
				continue;
			}
			if(!rooms.containsKey(room))
				addRoom(room);
		}
	}

	private void addRoom(RoomName room) {
		RoomState state = new RoomState(room);
		// The topic of this identity only: never the one of the previous identity.
		state.topic = toTopic(store.getOwnTopic(publishing, room.toString()));
		rooms.put(room, state);
		notifyPresence(room, OwnPresence.WAITING);
		// After switching back, the identity's inserts still in flight are taken over.
		Iterator<InsertAttempt> iterator = orphans.iterator();
		while(iterator.hasNext()) {
			InsertAttempt orphan = iterator.next();
			if(orphan.identity.equals(publishing) && orphan.room.room.equals(room)) {
				iterator.remove();
				orphan.room = state;
				state.inFlight.add(orphan);
				orphan.order = ++state.insertsStarted;
				if(orphan.edition > state.latestEdition) {
					state.latestEdition = orphan.edition;
					state.followUpDue = followUpTime(orphan);
				}
				state.announced = true;
				// A leaving edition is followed by a join, since the room is joined.
				if(orphan.presence == Presence.LEAVING)
					state.leaving = state.rejoin = true;
			}
		}
		if(!state.inFlight.isEmpty())
			return;
		if(!store.hasPublicationRecord(publishing, room.toString()))
			startCounterCheck(state, 0, 0, null);
		else if(store.mayHaveLaterEdition(publishing, room.toString())) {
			startLaterEditionCheck(state);
		} else
			reschedule(state);
	}

	/** The previous identity stops publishing at once, without {@code leaving}. */
	private void stopPublishing() {
		Set<String> joined = store.getRooms();
		for(RoomState state : new ArrayList<RoomState>(rooms.values())) {
			writeTopicOrLog(state);
			failQueued(state, FailureReason.IDENTITY_SWITCHED);
			cancelTimers(state);
			orphans.addAll(state.inFlight);
			notifyPresence(state.room, joined.contains(state.room.toString())
				? OwnPresence.WAITING : OwnPresence.ABSENT);
		}
		rooms.clear();
		publishing = null;
	}

	/** Completes the pending switch if it is due, or checks again later. */
	private void checkSwitch() {
		cancel(switchTimer);
		switchTimer = null;
		boolean written = flushOutcomes(null, null);
		PendingSwitch pending = store.getPendingSwitch();
		long wait = pending == null ? 0 : switchWait(pending);
		if(written) {
			switchWriteFailures = 0;
			try {
				// Due by the clock of the computer too, unless it moved back.
				if(pending != null && wait <= 0 && store.completeSwitchIfDue(
						Math.max(now(), pending.getEarliestPublishTime())))
					Logger.normal(this, "The switch of identity is complete");
			} catch(IOException e) {
				Logger.error(this, "Cannot complete the switch of identity", e);
			}
		} else {
			switchWriteFailures++;
		}
		pending = store.getPendingSwitch();
		if(pending == null) {
			activate();
			return;
		}
		long delay;
		if(!written)
			delay = retryDelay(switchWriteFailures);
		else
			delay = wait > 0 ? wait : SWITCH_CHECK_INTERVAL;
		switchTimer = executor.schedule(job(new Runnable() {
			@Override public void run() {
				switchTimer = null;
				checkSwitch();
			}
		}), delay);
	}

	/** How long until the pending switch may complete, 0 or less if it may now, see the class
	 *  description. */
	private long switchWait(PendingSwitch pending) {
		long silence = elapsed() - lastInsertTime;
		long wait = pending.getEarliestPublishTime() - now();
		if(inserted)
			wait = Math.max(wait, StateStore.MEMBER_EXPIRY - silence);
		return Math.min(wait, MAX_SWITCH_WAIT - silence);
	}

	private void dropRoom(RoomState state, FailureReason reason) {
		failQueued(state, reason);
		cancelTimers(state);
		orphans.addAll(state.inFlight);
		rooms.remove(state.room);
	}

	/** After the {@code leaving} edition: the room is done, or joined again. */
	private void finishLeaving(RoomState state) {
		dropRoom(state, FailureReason.ROOM_LEFT);
		notifyPresence(state.room, OwnPresence.ABSENT);
		if(state.rejoin && store.getRooms().contains(state.room.toString()))
			addRoom(state.room);
	}

	private RoomState getSendableRoom(RoomName room) {
		if(terminated || publishing == null)
			return null;
		RoomState state = rooms.get(room);
		return state == null || state.leaving ? null : state;
	}

	// Inserts ---------------------------------------------------------------------------------

	private boolean canInsert(RoomState state) {
		return !terminated && startupOver && publishing != null && rooms.get(state.room) == state
			&& state.check == null;
	}

	/** Sets the timer of the next edition of the room, if it may insert. An edition which
	 *  collided is checked first, once no other insert is in flight. */
	private void reschedule(final RoomState state) {
		settleUndecided();
		cancel(state.timer);
		state.timer = null;
		if(!canInsert(state))
			return;
		if(state.inFlight.isEmpty() && !state.failed.isEmpty()
				&& state.failed.firstEntry().getValue().collided) {
			InsertAttempt collided = state.failed.pollFirstEntry().getValue();
			startCounterCheck(state, collided.edition, collided.edition + 1, collided);
			return;
		}
		long due = state.dueTime(elapsed());
		if(due == NEVER)
			return;
		state.timer = executor.schedule(job(new Runnable() {
			@Override public void run() {
				state.timer = null;
				if(!canInsert(state))
					return;
				if(state.dueTime(elapsed()) > elapsed())
					reschedule(state);
				else
					insert(state);
			}
		}), Math.max(0, due - elapsed()));
	}

	private void insert(RoomState state) {
		String room = state.room.toString();
		if(!flushOutcomes(publishing, room) || !writeTopic(state)) {
			state.failures++;
			backOff(state);
			return;
		}
		if(!state.failed.isEmpty()
				&& mustRenumber(state, state.failed.firstEntry().getValue())) {
			dropFailed(state);
			if(!state.failed.isEmpty()) {
				reschedule(state);
				return;
			}
		}
		InsertAttempt attempt =
			state.failed.isEmpty() ? null : state.failed.pollFirstEntry().getValue();
		if(attempt != null && isStale(attempt))
			attempt = recompose(state, attempt);
		if(attempt == null) {
			try {
				attempt = compose(state);
			} catch(IOException e) {
				Logger.error(this, "Cannot number the messages in " + room, e);
				state.failures++;
				backOff(state);
				return;
			}
		}
		try {
			attempt.edition = store.beginInsert(attempt.identity, room, attempt.edition, now());
		} catch(IOException | IllegalStateException | IllegalArgumentException e) {
			// IllegalArgumentException: the clock of the computer is not set yet, for example in
			// 1970. IllegalStateException: the store records the edition as in flight, which only
			// a bug can cause; retrying keeps the messages rather than losing them.
			Logger.error(this, "Cannot record the insert in " + room, e);
			// Without a number yet, it comes after those which have one.
			state.failed.put(attempt.edition == StateStore.NEW_EDITION ? Long.MAX_VALUE
				: attempt.edition, attempt);
			state.failures++;
			backOff(state);
			return;
		}
		state.inFlight.add(attempt);
		attempt.order = ++state.insertsStarted;
		insertHappened();
		if(attempt.presence == Presence.HERE)
			state.announced = true;
		if(attempt.edition > state.latestEdition && !attempt.followUp)
			attempt.replacedFollowUp = state.followUpDue;
		if(attempt.edition >= state.latestEdition) {
			// Otherwise, a later edition followed it already, and repeats its messages.
			state.latestEdition = attempt.edition;
			state.followUpDue = followUpTime(attempt);
		}
		final InsertAttempt inserting = attempt;
		try {
			attempt.handle = inserter.insert(identity.getInsertURI(), room, attempt.edition,
				attempt.bytes, attempt.presenceEdition, new EditionInserter.Callback() {
					@Override public void onInserted(final long timeMillis) {
						executor.execute(job(new Runnable() {
							@Override public void run() {
								insertSucceeded(inserting, timeMillis);
								settleUndecided();
							}
						}));
					}

					@Override public void onFailed(final TransportFailure failure) {
						executor.execute(job(new Runnable() {
							@Override public void run() {
								insertFailed(inserting, failure);
								settleUndecided();
							}
						}));
					}
				});
		} catch(RuntimeException e) {
			insertFailed(attempt, new TransportFailure(TransportFailure.Kind.FATAL,
				"Refused by the transport: " + e));
			return;
		}
		// The next edition may overlap this one.
		reschedule(state);
	}

	/** When the follow-up of an edition whose insert starts now is due, or {@link #NEVER}. */
	private long followUpTime(InsertAttempt attempt) {
		return attempt.messages.isEmpty() ? NEVER
			: elapsed() + randomBetween(MIN_FOLLOW_UP_DELAY, MAX_FOLLOW_UP_DELAY);
	}

	private void insertHappened() {
		inserted = true;
		lastInsertTime = elapsed();
	}

	/**
	 * After a collision, whether the messages of the next edition to insert again need new
	 * numbers: an edition of another program uses theirs, or a message sent before them, which
	 * the edition does not repeat, lost its number.
	 */
	private boolean mustRenumber(RoomState state, InsertAttempt attempt) {
		if(attempt.messages.isEmpty())
			return false;
		if(attempt.messages.get(0).number <= state.foreignNumber)
			return true;
		Set<Queued> held = new HashSet<Queued>();
		if(!isStale(attempt))
			for(Repeated repeated : attempt.repeated)
				if(repeated.number > state.foreignNumber)
					held.add(repeated.queued);
		long last = attempt.messages.get(attempt.messages.size() - 1).order;
		for(Queued queued : state.queue)
			if(queued.number < 0 && queued.order < last && !held.contains(queued))
				return true;
		return false;
	}

	/** Puts the messages of the editions to insert again back in the queue, without their
	 *  numbers. Those which collided stay: they are checked first. */
	private void dropFailed(RoomState state) {
		Iterator<InsertAttempt> iterator = state.failed.values().iterator();
		while(iterator.hasNext()) {
			InsertAttempt attempt = iterator.next();
			if(attempt.collided)
				continue;
			iterator.remove();
			state.putBack(attempt.messages);
			if(attempt.topicChanged)
				state.topicChanged = true;
		}
		state.dropNumbers();
		state.messagesDue = elapsed();
		state.updateLatestEdition();
	}

	/** Whether an edition to insert again must be composed again: it is too old, or it holds a
	 *  message which is late since (section 5). */
	private boolean isStale(InsertAttempt attempt) {
		long now = now();
		if(now - attempt.composedAt >= MAX_UNCHANGED_RETRY_AGE)
			return true;
		for(Queued queued : attempt.messages) {
			if(now - queued.time > MAX_MESSAGE_DELAY)
				return true;
		}
		return false;
	}

	/** Fills the next edition of the room and takes what it holds out of the queue. */
	private InsertAttempt compose(RoomState state) throws IOException {
		String room = state.room.toString();
		long now = now();
		boolean hasNew = !state.queue.isEmpty() || state.topicChanged;
		boolean followUp = !hasNew && !state.leaving && !state.joinPending
			&& state.followUpDue <= elapsed();
		boolean presenceEdition = !hasNew && !state.leaving && !followUp;
		boolean renumber = false;
		for(Queued queued : state.queue) {
			// The numbers always increase: one without a number is followed by new ones.
			renumber |= queued.number < 0;
			if(renumber)
				queued.number = store.takeMessageNumber(publishing, room);
		}
		EncodedEdition encoded = encode(state, now,
			state.leaving ? Presence.LEAVING : Presence.HERE, state.queue);
		List<Queued> included =
			new ArrayList<Queued>(state.queue.subList(0, encoded.getNewMessages().size()));
		state.queue.subList(0, included.size()).clear();
		boolean topicChanged = state.topicChanged;
		state.topicChanged = false;
		state.messagesDue = state.queue.isEmpty() ? NEVER : elapsed();
		InsertAttempt attempt = new InsertAttempt(state, publishing, now, now, encoded, included,
			presenceEdition, followUp, topicChanged);
		attempt.repeated = getRepeatedInFlight(state, encoded.getEdition());
		return attempt;
	}

	/** The messages of the inserts in flight which the edition repeats. */
	private static List<Repeated> getRepeatedInFlight(RoomState state, Edition edition) {
		Set<Long> numbers = new HashSet<Long>();
		for(Message message : edition.getMessages())
			numbers.add(message.getNumber());
		List<Repeated> repeated = new ArrayList<Repeated>();
		for(InsertAttempt attempt : state.inFlight)
			for(Queued queued : attempt.messages)
				if(numbers.contains(queued.number))
					repeated.add(new Repeated(queued));
		return repeated;
	}

	/**
	 * Composes again an edition whose insert failed long ago, with a fresh time and the same
	 * messages and numbers. Those which no longer fit, after a longer topic, go back to the
	 * queue. With a topic set since, it is no longer a presence edition: no date hint follows.
	 */
	private InsertAttempt recompose(RoomState state, InsertAttempt old) {
		long now = now();
		EncodedEdition encoded = encode(state, now, old.presence, old.messages);
		int fitting = encoded.getNewMessages().size();
		List<Queued> included = new ArrayList<Queued>(old.messages.subList(0, fitting));
		state.putBack(old.messages.subList(fitting, old.messages.size()));
		if(!state.queue.isEmpty() && fitting < old.messages.size()) {
			state.messagesDue = elapsed();
		} else if(state.queue.isEmpty())
			state.messagesDue = NEVER; // It was the topic, which this edition holds.
		boolean topicChanged = old.topicChanged || state.topicChanged;
		state.topicChanged = false;
		InsertAttempt attempt = new InsertAttempt(state, old.identity, old.firstComposedAt, now,
			encoded, included, old.presenceEdition && !topicChanged, old.followUp, topicChanged);
		attempt.edition = old.edition;
		attempt.replacedFollowUp = old.replacedFollowUp;
		return attempt;
	}

	/**
	 * Encodes an edition with as many of the messages as fit, oldest first. A {@code leaving}
	 * edition which cannot hold them all becomes a {@code here} one: the member leaves after
	 * its messages are published.
	 */
	private EncodedEdition encode(RoomState state, long now, Presence presence,
			List<Queued> queued) {
		List<Message> newMessages = new ArrayList<Message>(queued.size());
		for(Queued message : queued) {
			OutgoingMessage outgoing = message.message;
			message.time = now - outgoing.getTime() > MAX_MESSAGE_DELAY ? now
				: outgoing.getTime();
			newMessages.add(new Message(message.number, seconds(message.time),
				outgoing.getText(), outgoing.isAction()));
		}
		List<Message> repeated = getRepeated(state,
			newMessages.isEmpty() ? Long.MAX_VALUE : newMessages.get(0).getNumber());
		List<String> seen = orderSeen(state);
		EncodedEdition encoded = encode(state, now, presence, newMessages, repeated, seen);
		if(presence == Presence.LEAVING
				&& encoded.getNewMessages().size() < newMessages.size())
			encoded = encode(state, now, Presence.HERE, newMessages, repeated, seen);
		return encoded;
	}

	/** The last messages before the given number, published or in flight (section 4.3). */
	private List<Message> getRepeated(RoomState state, long firstNew) {
		TreeMap<Long, Message> last = new TreeMap<Long, Message>();
		for(PublishedMessage published : store.getLastMessages(publishing,
				state.room.toString()))
			last.put(published.getNumber(), new Message(published.getNumber(),
				seconds(published.getTime()), published.getText(), published.isAction()));
		for(InsertAttempt attempt : state.inFlight) {
			for(Queued queued : attempt.messages)
				last.put(queued.number, new Message(queued.number, seconds(queued.time),
					queued.message.getText(), queued.message.isAction()));
		}
		last.tailMap(firstNew, true).clear();
		while(last.size() > StateStore.KEPT_MESSAGES)
			last.pollFirstEntry();
		return new ArrayList<Message>(last.values());
	}

	private static EncodedEdition encode(RoomState state, long now, Presence presence,
			List<Message> newMessages, List<Message> repeated, List<String> seen) {
		return EditionEncoder.encode(new EditionCandidate(state.room, seconds(now), presence)
			.setTopic(state.topic)
			.setNewMessages(newMessages)
			.setRepeatedMessages(repeated)
			.setSeen(seen));
	}

	/**
	 * The {@code Seen} entries in order of preference (section 6.1): the members never listed
	 * in this room first, which are the recent arrivals, in the order of the source; then the
	 * others, the least recently listed first. Never an own identity of the node.
	 */
	private List<String> orderSeen(final RoomState state) {
		Set<String> own = new HashSet<String>(ownIdentities);
		own.add(publishing);
		own.add(store.getViewIdentity());
		PendingSwitch pending = store.getPendingSwitch();
		if(pending != null) {
			own.add(pending.getPreviousIdentity());
			own.add(pending.getTargetIdentity());
		}
		List<String> present = seenSource.getPresentMembers(state.room);
		Set<String> ids = new LinkedHashSet<String>();
		if(present != null) {
			for(String id : present) {
				if(id != null && IdentityIds.isValid(id) && !own.contains(id))
					ids.add(id);
			}
		}
		state.seenListed.keySet().retainAll(ids);
		List<String> order = new ArrayList<String>(ids);
		// A stable sort: the order of the source is kept among equals.
		Collections.sort(order, new Comparator<String>() {
			@Override public int compare(String a, String b) {
				return Long.compare(lastListed(a), lastListed(b));
			}

			private long lastListed(String id) {
				Long round = state.seenListed.get(id);
				return round == null ? -1 : round;
			}
		});
		return order;
	}

	private void insertSucceeded(InsertAttempt attempt, long timeMillis) {
		if(attempt.finished)
			return;
		attempt.finished = true;
		succeeded(attempt, timeMillis);
	}

	/** Records and reports an edition inserted, then plans the next one of the room. */
	private void succeeded(InsertAttempt attempt, long timeMillis) {
		attempt.succeeded = true;
		attempt.outcomeTime = timeMillis;
		insertHappened();
		writeOutcome(attempt);
		for(Repeated repeated : attempt.repeated) {
			Queued queued = repeated.queued;
			if(queued.published)
				continue;
			// After a collision it may be back in the queue, without its number.
			attempt.room.queue.remove(queued);
			queued.number = repeated.number;
			queued.time = repeated.time;
			notifyPublished(queued, timeMillis);
		}
		for(Queued queued : attempt.messages)
			notifyPublished(queued, timeMillis);
		if(orphans.remove(attempt)) {
			if(store.getPendingSwitch() != null)
				checkSwitch();
			return;
		}
		RoomState state = attempt.room;
		if(rooms.get(state.room) != state)
			return;
		state.inFlight.remove(attempt);
		state.lastInserted = Math.max(state.lastInserted, attempt.edition);
		if(state.failed.isEmpty()) {
			state.failures = 0;
			state.notBefore = 0;
		}
		state.seenRound++;
		for(String id : attempt.seen)
			state.seenListed.put(id, state.seenRound);
		state.presenceDue =
			elapsed() + randomBetween(MIN_PRESENCE_INTERVAL, MAX_PRESENCE_INTERVAL);
		if(attempt.presence == Presence.LEAVING) {
			finishLeaving(state);
			return;
		}
		state.joinPending = false;
		if(!state.present) {
			state.present = true;
			notifyPresence(state.room, OwnPresence.PRESENT);
		}
		reschedule(state);
	}

	private void insertFailed(InsertAttempt attempt, TransportFailure failure) {
		if(attempt.finished)
			return;
		attempt.finished = true;
		String room = attempt.room.room.toString();
		attempt.succeeded = false;
		attempt.outcomeTime = now();
		insertHappened();
		writeOutcome(attempt);
		if(orphans.remove(attempt)) {
			Logger.normal(this, "Insert in " + room + " of an identity which no longer"
				+ " publishes failed: " + failure);
			failMessages(attempt.messages, failure.isTransient()
				? FailureReason.PUBLICATION_UNCERTAIN : FailureReason.IDENTITY_SWITCHED);
			if(store.getPendingSwitch() != null)
				checkSwitch();
			return;
		}
		RoomState state = attempt.room;
		if(!state.inFlight.remove(attempt) || rooms.get(state.room) != state)
			return;
		// The inserts which were in flight together fail for the same reason: one failure.
		boolean sameFailure = state.failures > 0 && attempt.order <= state.startedAtFailure;
		if(!sameFailure) {
			state.failures++;
			state.startedAtFailure = state.insertsStarted;
			state.backedOff = false;
		}
		// A collision is checked at once: the check decides about a delay.
		if(failure.getKind() != TransportFailure.Kind.COLLISION && !state.backedOff) {
			state.backedOff = true;
			state.notBefore = elapsed() + retryDelay(state.failures);
		}
		switch(failure.getKind()) {
		case TRANSIENT:
			Logger.normal(this, "Insert of edition " + attempt.edition + " in " + room
				+ " failed, it will be retried: " + failure);
			state.failed.put(attempt.edition, attempt.copyForRetry());
			reschedule(state);
			break;
		case COLLISION:
			Logger.warning(this, "Edition " + attempt.edition + " in " + room
				+ " is used already: checking the counters");
			attempt.collided = true;
			state.failed.put(attempt.edition, attempt);
			reschedule(state);
			break;
		default:
			Logger.error(this, "Insert of edition " + attempt.edition + " in " + room
				+ " failed, it is dropped: " + failure);
			failMessages(attempt.messages, FailureReason.INSERT_FAILED);
			if(attempt.presence == Presence.LEAVING) {
				finishLeaving(state);
				return;
			}
			// The edition before it, if it had new messages, is the last one again.
			if(attempt.edition == state.latestEdition)
				state.followUpDue = attempt.replacedFollowUp;
			state.updateLatestEdition();
			reschedule(state);
		}
	}

	/** Delays the next insert in the room after a failure. */
	private void backOff(RoomState state) {
		state.notBefore = elapsed() + retryDelay(state.failures);
		reschedule(state);
	}

	private void cancelInsert(InsertAttempt attempt) {
		cancel(attempt.handle);
		attempt.finished = true;
		attempt.succeeded = false;
		attempt.outcomeTime = now();
		if(!recordOutcome(attempt))
			Logger.error(this, "The store will record the cancelled insert in "
				+ attempt.room.room + " as failed when it is loaded again");
	}

	/** Writes the outcome of an insert to the store, or keeps it to write it later. */
	private void writeOutcome(InsertAttempt attempt) {
		if(!recordOutcome(attempt))
			unrecorded.add(attempt);
	}

	/** @return Whether the store wrote the outcome. */
	private boolean recordOutcome(InsertAttempt attempt) {
		String room = attempt.room.room.toString();
		if(attempt.outcomeTimeRefused)
			attempt.outcomeTime = now();
		try {
			if(attempt.succeeded) {
				List<PublishedMessage> published = new ArrayList<PublishedMessage>();
				for(Repeated repeated : attempt.repeated) {
					OutgoingMessage message = repeated.queued.message;
					published.add(new PublishedMessage(repeated.number, repeated.time,
						message.getText(), message.isAction()));
				}
				for(Queued queued : attempt.messages) {
					OutgoingMessage message = queued.message;
					published.add(new PublishedMessage(queued.number, queued.time,
						message.getText(), message.isAction()));
				}
				store.recordEditionInserted(attempt.identity, room, attempt.edition,
					attempt.outcomeTime, published);
			} else {
				store.recordInsertFailed(attempt.identity, room, attempt.edition,
					attempt.outcomeTime);
			}
			return true;
		} catch(IOException | IllegalArgumentException e) {
			// IllegalArgumentException: the clock of the computer was wrong, for example in 1970.
			attempt.outcomeTimeRefused = e instanceof IllegalArgumentException;
			Logger.error(this, "Cannot record the outcome of edition " + attempt.edition
				+ " in " + room + ", it will be written again", e);
			return false;
		}
	}

	/**
	 * Writes again the outcomes which the store failed to write.
	 *
	 * @param identity Null for every identity and room.
	 * @return Whether none is left for the identity and room.
	 */
	private boolean flushOutcomes(String identity, String room) {
		boolean done = true;
		Iterator<InsertAttempt> iterator = unrecorded.iterator();
		while(iterator.hasNext()) {
			InsertAttempt attempt = iterator.next();
			if(recordOutcome(attempt))
				iterator.remove();
			else if(identity == null || (attempt.identity.equals(identity)
					&& attempt.room.room.toString().equals(room)))
				done = false;
		}
		return done;
	}

	// Topic -----------------------------------------------------------------------------------

	/**
	 * Writes the topic which the user set in the room, if the store did not write it yet, and
	 * then takes the topic of the editions from the store, whose time never goes back.
	 *
	 * @return Whether no topic is left to write.
	 */
	private boolean writeTopic(RoomState state) {
		OwnTopic unwritten = state.unwrittenTopic;
		if(unwritten == null)
			return true;
		String room = state.room.toString();
		try {
			store.setOwnTopic(publishing, room, unwritten.getText(), unwritten.getTime());
		} catch(IOException | IllegalStateException e) {
			// IllegalStateException: the store does not have the room as joined, which only a
			// bug can cause; failing here keeps the timers and the callers going.
			Logger.error(this, "Cannot record the topic in " + room + ", it will be written"
				+ " again", e);
			return false;
		}
		state.unwrittenTopic = null;
		state.topic = toTopic(store.getOwnTopic(publishing, room));
		return true;
	}

	/** A last try to write the topic of the room, before the identity stops publishing. */
	private void writeTopicOrLog(RoomState state) {
		if(!writeTopic(state)) {
			Logger.error(this, "The topic set in " + state.room + " by " + publishing
				+ " could not be written: it is lost");
			state.unwrittenTopic = null;
		}
	}

	/** The topic as an edition carries it: {@code TopicTime} in seconds, rounded down to the
	 *  minute by {@link Topic}. Null for null. */
	private static Topic toTopic(OwnTopic topic) {
		return topic == null ? null : new Topic(topic.getText(), seconds(topic.getTime()));
	}

	// Counter check ---------------------------------------------------------------------------

	/**
	 * Looks up the identity's own latest edition in the room from the given edition, and
	 * raises the counters past it. The room inserts nothing until it ends.
	 *
	 * @param minimumNextEdition The next edition is at least this.
	 * @param collided The attempt which collided at {@code fromEdition}, or null.
	 */
	private void startCounterCheck(RoomState state, long fromEdition, long minimumNextEdition,
			InsertAttempt collided) {
		cancelTimers(state);
		CounterCheck check = new CounterCheck(fromEdition, minimumNextEdition, collided);
		state.check = check;
		lookUp(state, check);
	}

	/** The check after a stop with several inserts in flight, see the class description. */
	private void startLaterEditionCheck(final RoomState state) {
		String room = state.room.toString();
		long next = store.getNextEdition(publishing, room);
		cancelTimers(state);
		final CounterCheck check = new CounterCheck(next, next, null);
		check.lastStarted = store.getLastEditionStarted(publishing, room);
		state.check = check;
		// At most the whole delay, should the clock of the computer have been set back.
		long wait = Math.min(LATER_EDITION_DELAY,
			store.getLastFailureTime(publishing, room) + LATER_EDITION_DELAY - now());
		check.handle = executor.schedule(job(new Runnable() {
			@Override public void run() {
				if(isCurrent(state, check))
					search(state, check);
			}
		}), Math.max(0, Math.max(wait, startupEnd - elapsed())));
	}

	/** Starts the requests of a check, or starts them again. */
	private void search(RoomState state, CounterCheck check) {
		if(check.lastStarted >= 0)
			probe(state, check, check.fromEdition, -1, null);
		else
			lookUp(state, check);
	}

	/**
	 * Requests the editions whose insert started before the stop, one by one.
	 *
	 * @param found The latest one found, or -1, and its content, null if it is invalid.
	 */
	private void probe(final RoomState state, final CounterCheck check, final long edition,
			final long found, final Edition content) {
		check.handle = null;
		long lastFound = found >= 0 ? found : check.fromEdition - 1;
		if(edition > check.lastStarted || edition - lastFound > 2) {
			endCounterCheck(state, check, found, content);
			return;
		}
		EditionFetcher.Callback callback = new EditionFetcher.Callback() {
			@Override public void onFetched(long number, final byte[] data) {
				later(state, check, new Runnable() {
					@Override public void run() {
						probe(state, check, edition + 1, edition,
							decode(state.room, edition, data));
					}
				});
			}

			@Override public void onNotFound(long number) {
				later(state, check, new Runnable() {
					@Override public void run() {
						probe(state, check, edition + 1, found, content);
					}
				});
			}

			@Override public void onFailed(long number, final TransportFailure failure) {
				later(state, check, new Runnable() {
					@Override public void run() {
						if(failure.getKind() == TransportFailure.Kind.FATAL)
							probe(state, check, edition + 1, edition, null);
						else
							counterCheckFailed(state, check, "fetch failed: " + failure);
					}
				});
			}
		};
		try {
			check.handle = fetcher.fetch(identity.getRequestURI(), state.room.toString(),
				edition, callback);
		} catch(RuntimeException e) {
			counterCheckFailed(state, check, "fetch refused: " + e);
		}
	}

	private boolean isCurrent(RoomState state, CounterCheck check) {
		return !terminated && rooms.get(state.room) == state && state.check == check;
	}

	private void lookUp(final RoomState state, final CounterCheck check) {
		check.handle = null;
		LatestEditionLookup.Callback callback = new LatestEditionLookup.Callback() {
			@Override public void onFound(final long latestEdition) {
				later(state, check, new Runnable() {
					@Override public void run() {
						checkLatest(state, check, latestEdition);
					}
				});
			}

			@Override public void onNoneFound() {
				later(state, check, new Runnable() {
					@Override public void run() {
						if(check.knownLatest >= 0)
							checkLatest(state, check, check.knownLatest);
						else
							endCounterCheck(state, check, -1, null);
					}
				});
			}

			@Override public void onFailed(final TransportFailure failure) {
				later(state, check, new Runnable() {
					@Override public void run() {
						counterCheckFailed(state, check, "lookup failed: " + failure);
					}
				});
			}

			@Override public void onTimedOut(final long latestFoundEdition) {
				later(state, check, new Runnable() {
					@Override public void run() {
						if(latestFoundEdition >= 0) {
							// It made progress: go on from the edition found, at once.
							check.knownLatest = Math.max(check.knownLatest,
								latestFoundEdition);
							check.fromEdition = latestFoundEdition + 1;
							lookUp(state, check);
						} else {
							counterCheckFailed(state, check, "lookup timed out");
						}
					}
				});
			}
		};
		try {
			check.handle = lookup.lookUp(identity.getRequestURI(), state.room.toString(),
				check.fromEdition, LOOKUP_TIMEOUT, callback);
		} catch(RuntimeException e) {
			counterCheckFailed(state, check, "lookup refused: " + e);
		}
	}

	/** The latest edition is known: reads it, after the one which collided if that one may be an
	 *  earlier attempt which a later edition of this node followed. */
	private void checkLatest(RoomState state, CounterCheck check, long latestEdition) {
		InsertAttempt collided = check.collided;
		boolean mayBeOurs = collided != null && latestEdition > collided.edition
			&& collided.composedAt > collided.firstComposedAt;
		fetchOwn(state, check, latestEdition, mayBeOurs ? collided.edition : latestEdition);
	}

	/** Reads the latest edition of the identity, or an earlier one, then the latest. */
	private void fetchOwn(final RoomState state, final CounterCheck check,
			final long latestEdition, final long edition) {
		check.handle = null;
		EditionFetcher.Callback callback = new EditionFetcher.Callback() {
			@Override public void onFetched(long number, final byte[] data) {
				later(state, check, new Runnable() {
					@Override public void run() {
						read(decode(state.room, edition, data));
					}
				});
			}

			private void read(Edition content) {
				if(edition == latestEdition)
					endCounterCheck(state, check, latestEdition, content);
				else if(content != null && holdsAttempt(content, check.collided))
					recordEarlierAttempt(state, check.collided, content);
				else
					fetchOwn(state, check, latestEdition, latestEdition);
			}

			@Override public void onNotFound(long number) {
				later(state, check, new Runnable() {
					@Override public void run() {
						counterCheckFailed(state, check, "edition " + edition + " not found");
					}
				});
			}

			@Override public void onFailed(long number, final TransportFailure failure) {
				later(state, check, new Runnable() {
					@Override public void run() {
						if(failure.getKind() == TransportFailure.Kind.FATAL) {
							Logger.warning(Publisher.this, "Own edition " + edition + " in "
								+ state.room + " is invalid: " + failure);
							read(null);
						} else {
							counterCheckFailed(state, check, "fetch failed: " + failure);
						}
					}
				});
			}
		};
		try {
			check.handle = fetcher.fetch(identity.getRequestURI(), state.room.toString(),
				edition, callback);
		} catch(RuntimeException e) {
			counterCheckFailed(state, check, "fetch refused: " + e);
		}
	}

	/** @return The edition, or null if it is invalid. */
	private Edition decode(RoomName room, long edition, byte[] data) {
		try {
			return EditionDecoder.decode(data, room, seconds(now()));
		} catch(InvalidEditionException e) {
			Logger.warning(this, "Own edition " + edition + " in " + room + " is invalid: "
				+ e.getMessage());
			return null;
		}
	}

	/** Hands a callback of the counter check to the engine's thread, unless it is stale. */
	private void later(final RoomState state, final CounterCheck check, final Runnable job) {
		executor.execute(job(new Runnable() {
			@Override public void run() {
				if(isCurrent(state, check))
					job.run();
			}
		}));
	}

	/**
	 * @param latestEdition The identity's latest edition in the room, or -1 if none was found.
	 * @param latest Its content, or null if it is unknown or invalid: then the message counter
	 *     is not raised.
	 */
	private void endCounterCheck(RoomState state, CounterCheck check, long latestEdition,
			Edition latest) {
		InsertAttempt collided = check.collided;
		if(collided != null && latest != null && latestEdition == collided.edition
				&& holdsAttempt(latest, collided) && !hasForeignNumber(state, latest)) {
			recordEarlierAttempt(state, collided, latest);
			return;
		}
		List<Message> messages = latest == null ? Collections.<Message>emptyList()
			: latest.getMessages();
		long highest = messages.isEmpty() ? -1 : messages.get(messages.size() - 1).getNumber();
		try {
			store.raiseCounters(publishing, state.room.toString(),
				Math.max(check.minimumNextEdition, latestEdition + 1), highest + 1);
		} catch(IOException e) {
			Logger.error(this, "Cannot raise the counters in " + state.room, e);
			counterCheckFailed(state, check, e.toString());
			return;
		}
		state.check = null;
		if(collided != null) {
			// The messages may have used numbers: they get new ones, except those which a later
			// edition published by repeating them.
			state.putBack(collided.messages);
			state.dropNumbers();
			if(latest != null && !isOwn(state, latestEdition, latest))
				state.foreignNumber = Math.max(state.foreignNumber, highest);
			state.updateLatestEdition();
			if(collided.topicChanged)
				state.topicChanged = true;
			if(!state.queue.isEmpty() || state.topicChanged)
				state.messagesDue = elapsed();
			if(state.failures > 1)
				state.notBefore = elapsed() + retryDelay(state.failures - 1);
		}
		reschedule(state);
	}

	/** Whether an edition found is one which this publisher inserted, maybe without knowing. */
	private static boolean isOwn(RoomState state, long edition, Edition content) {
		InsertAttempt failed = state.failed.get(edition);
		return edition == state.lastInserted || (failed != null && holdsAttempt(content, failed));
	}

	/** The edition which collided was inserted by an earlier attempt of this node: it counts as
	 *  inserted. */
	private void recordEarlierAttempt(RoomState state, InsertAttempt collided, Edition inserted) {
		Logger.normal(this, "Edition " + collided.edition + " in " + state.room
			+ " was inserted by an earlier attempt");
		state.check = null;
		for(Message message : inserted.getMessages()) {
			for(Queued queued : collided.messages) {
				if(queued.number == message.getNumber())
					queued.time = message.getTime() * 1000;
			}
		}
		if(collided.topicChanged && !Objects.equals(inserted.getTopic(), collided.topic)) {
			// The topic was set after the earlier attempt: it is not published yet.
			state.topicChanged = true;
			state.messagesDue = elapsed();
		}
		succeeded(collided, now());
	}

	/** Whether the edition holds the presence, the new messages of the attempt and those which it
	 *  repeats and would publish, and is not older than its first composition: an edition from
	 *  before a crash of the node does not make the member present now. */
	private static boolean holdsAttempt(Edition edition, InsertAttempt attempt) {
		if(edition.getPresence() != attempt.presence || edition.getTime()
				< Edition.roundDownToMinute(seconds(attempt.firstComposedAt)))
			return false;
		for(Queued queued : attempt.messages)
			if(!holds(edition, queued.number, queued.message))
				return false;
		for(Repeated repeated : attempt.repeated)
			if(!holds(edition, repeated.number, repeated.queued.message))
				return false;
		return true;
	}

	/** Whether the edition uses a message number which this node never gave, or gave to another
	 *  message which is still to insert: then it is not one of this node, even if the attempt,
	 *  without any message, looks the same. */
	private boolean hasForeignNumber(RoomState state, Edition edition) {
		for(Message message : edition.getMessages())
			if(message.getNumber()
					>= store.getNextMessageNumber(publishing, state.room.toString()))
				return true;
		for(InsertAttempt failed : state.failed.values())
			for(Queued queued : failed.messages)
				for(Message message : edition.getMessages())
					if(message.getNumber() == queued.number
							&& !holds(edition, queued.number, queued.message))
						return true;
		return false;
	}

	private static boolean holds(Edition edition, long number, OutgoingMessage sent) {
		for(Message message : edition.getMessages())
			if(message.getNumber() == number && message.getText().equals(sent.getText())
					&& message.isAction() == sent.isAction())
				return true;
		return false;
	}

	private void counterCheckFailed(final RoomState state, final CounterCheck check,
			String reason) {
		check.failures++;
		Logger.normal(this, "The check of the counters in " + state.room + " failed, it will"
			+ " be retried: " + reason);
		check.handle = executor.schedule(job(new Runnable() {
			@Override public void run() {
				if(isCurrent(state, check))
					search(state, check);
			}
		}), retryDelay(check.failures));
	}

	// Helpers ---------------------------------------------------------------------------------

	private void cancelTimers(RoomState state) {
		cancel(state.timer);
		state.timer = null;
		if(state.check != null) {
			cancel(state.check.handle);
			state.check = null;
		}
	}

	/**
	 * Fails the messages of the room which are not in an insert in flight. Those of an insert
	 * which failed for a transient reason or collided may have reached the network.
	 */
	private void failQueued(RoomState state, FailureReason reason) {
		List<Queued> uncertain = new ArrayList<Queued>();
		for(InsertAttempt attempt : state.failed.values())
			uncertain.addAll(attempt.messages);
		if(state.check != null && state.check.collided != null)
			uncertain.addAll(state.check.collided.messages);
		List<Queued> failed = new ArrayList<Queued>(state.queue);
		state.failed.clear();
		state.queue.clear();
		failMessages(uncertain, FailureReason.PUBLICATION_UNCERTAIN);
		failMessages(failed, reason);
	}

	/** Reports the messages failed, once no edition which may still be inserted repeats them. */
	private void failMessages(List<Queued> messages, FailureReason reason) {
		for(Queued queued : messages) {
			if(queued.published)
				continue;
			queued.failure = reason;
			undecided.add(queued);
		}
		settleUndecided();
	}

	/** Forgets the failed messages which another edition published meanwhile, and reports those
	 *  which none can publish any more. */
	private void settleUndecided() {
		if(undecided.isEmpty())
			return;
		List<Queued> failed = new ArrayList<Queued>();
		Iterator<Queued> iterator = undecided.iterator();
		while(iterator.hasNext()) {
			Queued queued = iterator.next();
			if(!queued.published && mayBePublished(queued))
				continue;
			iterator.remove();
			if(!queued.published)
				failed.add(queued);
		}
		for(Queued queued : failed) {
			try {
				listener.messageFailed(queued.message, queued.failure);
			} catch(RuntimeException e) {
				Logger.error(this, "The listener failed", e);
			}
		}
	}

	/** Whether an edition in flight, or to insert again or check, repeats the message. */
	private boolean mayBePublished(Queued queued) {
		if(isRepeated(queued, orphans))
			return true;
		for(RoomState state : rooms.values()) {
			if(isRepeated(queued, state.inFlight) || isRepeated(queued, state.failed.values()))
				return true;
			if(state.check != null && state.check.collided != null
					&& isRepeated(queued, Collections.singleton(state.check.collided)))
				return true;
		}
		return false;
	}

	private static boolean isRepeated(Queued queued, Collection<InsertAttempt> attempts) {
		for(InsertAttempt attempt : attempts)
			for(Repeated repeated : attempt.repeated)
				if(repeated.queued == queued)
					return true;
		return false;
	}

	private void notifyQueued(OutgoingMessage message) {
		try {
			listener.messageQueued(message);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	/** Reports the message published, unless an edition which repeats it did it already. */
	private void notifyPublished(Queued queued, long insertTime) {
		if(queued.published)
			return;
		queued.published = true;
		try {
			listener.messagePublished(queued.message, queued.number,
				Edition.roundDownToMinute(seconds(queued.time)) * 1000, insertTime);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	/** Reports the presence in the room, if it changed. */
	private void notifyPresence(RoomName room, OwnPresence presence) {
		if(reportedPresence.put(room, presence) == presence)
			return;
		try {
			listener.ownPresenceChanged(room, presence);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	/** A job which does nothing once the publisher is terminated. */
	private Runnable job(final Runnable job) {
		return new Runnable() {
			@Override public void run() {
				if(!terminated)
					job.run();
			}
		};
	}

	private void checkThread() {
		if(!executor.isEngineThread())
			throw new IllegalStateException("Not called on the engine's thread");
	}

	private void checkStarted() {
		checkThread();
		if(!started)
			throw new IllegalStateException("Not started");
	}

	/** The clock of the computer: for the times published and stored. */
	private long now() {
		return executor.currentTimeMillis();
	}

	/** The clock of the delays: for what is due, see the class description. */
	private long elapsed() {
		return executor.elapsedMillis();
	}

	/** Uniformly from min to max, inclusive. */
	private long randomBetween(long min, long max) {
		return min + random.nextInt((int) (max - min) + 1);
	}

	/** {@link #baseRetryDelay(int)} with a jitter of ± 20 %. */
	private long retryDelay(int failures) {
		long base = baseRetryDelay(failures);
		return randomBetween(base - base / 5, base + base / 5);
	}

	/** {@link #FIRST_RETRY_DELAY} after the first failure, doubled after each other, up to
	 *  {@link #MAX_RETRY_DELAY}. */
	static long baseRetryDelay(int failures) {
		int doublings = Math.min(Math.max(failures, 1) - 1, 20);
		return Math.min(MAX_RETRY_DELAY, FIRST_RETRY_DELAY << doublings);
	}

	private static long seconds(long millis) {
		return Math.floorDiv(millis, 1000L);
	}

	private static void cancel(Cancellable cancellable) {
		if(cancellable != null)
			cancellable.cancel();
	}

	// State -----------------------------------------------------------------------------------

	/** A message waiting for an edition, and its number once it has one. */
	private static final class Queued {
		final OutgoingMessage message;
		/** The rank of the message among those sent. */
		final long order;
		long number = -1;
		/** The time in its last edition, in milliseconds, see {@link #MAX_MESSAGE_DELAY}. */
		long time;
		/** Why it failed, unless an edition which repeats it publishes it. */
		FailureReason failure;
		/** Whether an edition which holds it was inserted. */
		boolean published = false;

		Queued(OutgoingMessage message, long order) {
			this.message = message;
			this.order = order;
			this.time = message.getTime();
		}
	}

	/** A message of an insert in flight, as a later edition repeats it: its number and its time may
	 *  change since. */
	private static final class Repeated {
		final Queued queued;
		final long number;
		final long time;

		Repeated(Queued queued) {
			this.queued = queued;
			this.number = queued.number;
			this.time = queued.time;
		}
	}

	/** An edition to insert, and its insert. */
	private static final class InsertAttempt {
		/** The room; replaced when the identity takes the insert over after switching back. */
		RoomState room;
		final String identity;
		/** When its content was first composed: no earlier attempt of it is older. */
		final long firstComposedAt;
		/** When it was composed: the time which it carries. */
		final long composedAt;
		final byte[] bytes;
		/** The topic which it holds, or null. */
		final Topic topic;
		/** The new messages which it holds. */
		final List<Queued> messages;
		final Presence presence;
		/** The {@code Seen} entries which it holds. */
		final List<String> seen;
		/** Whether it is a presence edition, which date hints may follow. */
		final boolean presenceEdition;
		final boolean followUp;
		final boolean topicChanged;
		long edition = StateStore.NEW_EDITION;
		Cancellable handle;
		/** The rank of its insert among those started in the room. */
		long order;
		/** When the follow-up which it made useless was due, or {@link #NEVER}. */
		long replacedFollowUp = NEVER;
		/** The messages which it repeats and which were in flight when it was composed. */
		List<Repeated> repeated = Collections.emptyList();
		/** Whether its insert failed because the edition number was used. */
		boolean collided = false;
		boolean finished = false;
		/** The outcome, once finished. */
		boolean succeeded = false;
		long outcomeTime;
		/** Whether the store refused that time: the one of the next try replaces it. */
		boolean outcomeTimeRefused = false;

		InsertAttempt(RoomState room, String identity, long firstComposedAt, long composedAt,
				EncodedEdition encoded, List<Queued> messages, boolean presenceEdition,
				boolean followUp, boolean topicChanged) {
			this(room, identity, firstComposedAt, composedAt, encoded.getBytes(),
				encoded.getEdition().getTopic(), messages, encoded.getEdition().getPresence(),
				encoded.getSeen(), presenceEdition, followUp, topicChanged);
		}

		private InsertAttempt(RoomState room, String identity, long firstComposedAt,
				long composedAt, byte[] bytes, Topic topic, List<Queued> messages,
				Presence presence, List<String> seen, boolean presenceEdition, boolean followUp,
				boolean topicChanged) {
			this.room = room;
			this.identity = identity;
			this.firstComposedAt = firstComposedAt;
			this.composedAt = composedAt;
			this.bytes = bytes;
			this.topic = topic;
			this.messages = messages;
			this.presence = presence;
			this.seen = seen;
			this.presenceEdition = presenceEdition;
			this.followUp = followUp;
			this.topicChanged = topicChanged;
		}

		InsertAttempt copyForRetry() {
			InsertAttempt copy = new InsertAttempt(room, identity, firstComposedAt, composedAt, bytes,
				topic, messages, presence, seen, presenceEdition, followUp, topicChanged);
			copy.edition = edition;
			copy.replacedFollowUp = replacedFollowUp;
			copy.repeated = repeated;
			return copy;
		}
	}

	/** The check of the counters of a room, see the class description. */
	private static final class CounterCheck {
		/** The edition from which the next lookup searches. */
		long fromEdition;
		/** After a stop, the last edition whose insert started: those up to it are requested one
		 *  by one. -1 for a lookup. */
		long lastStarted = -1;
		final long minimumNextEdition;
		final InsertAttempt collided;
		/** The latest edition found by a lookup which timed out, or -1. */
		long knownLatest = -1;
		/** The lookup, the fetch or the timer of the retry. */
		Cancellable handle;
		int failures = 0;

		CounterCheck(long fromEdition, long minimumNextEdition, InsertAttempt collided) {
			this.fromEdition = fromEdition;
			this.minimumNextEdition = minimumNextEdition;
			this.collided = collided;
		}
	}

	/** What the publisher keeps for the identity which publishes in one room. */
	private static final class RoomState {
		final RoomName room;
		final List<Queued> queue = new ArrayList<Queued>();
		/** The topic which the editions repeat, or null: the one of the identity in the room as
		 *  the store holds it, or, once the room is left, the last one which it had there. */
		Topic topic;
		/** A topic which the user set and the store did not write yet, or null: the next insert
		 *  in the room waits until it is written. */
		OwnTopic unwrittenTopic;
		/** Whether the topic changed since the last edition. */
		boolean topicChanged = false;
		/** Whether the edition which joins the room is still to insert. */
		boolean joinPending = true;
		/** Whether the user left the room and the {@code leaving} edition is still to insert. */
		boolean leaving = false;
		/** Whether the user joined again after the insert of the {@code leaving} started. */
		boolean rejoin = false;
		/** Whether an insert with {@code Presence=here} started in the room. */
		boolean announced = false;
		/** Whether an insert with {@code Presence=here} succeeded in the room. */
		boolean present = false;
		long messagesDue = NEVER;
		long followUpDue = NEVER;
		long presenceDue = NEVER;
		/** No insert before this time, after a failure. */
		long notBefore = 0;
		/** The failures of inserts in a row, and of writes to the store. */
		int failures = 0;
		/** How many inserts started in the room. */
		long insertsStarted = 0;
		/** {@link #insertsStarted} when {@link #failures} last grew for an insert: a failure of an
		 *  insert which was in flight then is the same one. */
		long startedAtFailure = 0;
		/** Whether that failure delayed the next insert. */
		boolean backedOff = false;
		/** The inserts in flight, in the order of their starts. */
		final List<InsertAttempt> inFlight = new ArrayList<InsertAttempt>();
		/** The latest edition whose insert succeeded, or -1. */
		long lastInserted = -1;
		/** The highest message number known to be used by an edition of another program or of
		 *  another run, which collided, or -1. */
		long foreignNumber = -1;
		/** The latest edition whose insert started, or -1. */
		long latestEdition = -1;
		/** The editions whose insert failed for a transient reason, to insert again, or collided,
		 *  to check, by number. {@link Long#MAX_VALUE} if the store could not begin its first
		 *  insert: its number is then chosen after the others are settled. */
		final TreeMap<Long, InsertAttempt> failed = new TreeMap<Long, InsertAttempt>();
		CounterCheck check;
		Cancellable timer;
		/** The members listed in {@code Seen}, with the round of their last listing. */
		final Map<String, Long> seenListed = new HashMap<String, Long>();
		long seenRound = 0;

		RoomState(RoomName room) {
			this.room = room;
		}

		boolean isLeavingInsertStarted() {
			for(InsertAttempt attempt : inFlight)
				if(attempt.presence == Presence.LEAVING)
					return true;
			for(InsertAttempt attempt : failed.values())
				if(attempt.presence == Presence.LEAVING)
					return true;
			return check != null && check.collided != null
				&& check.collided.presence == Presence.LEAVING;
		}

		/** Whether an edition may be inserted beside those in flight, see the class description. */
		boolean mayOverlap() {
			return present && !leaving && failures == 0 && failed.isEmpty()
				&& inFlight.size() < MAX_INSERTS_IN_FLIGHT;
		}

		/** Puts messages which no edition published back in the queue, in the order in which they
		 *  were sent: those of another edition may be there already. */
		void putBack(List<Queued> messages) {
			for(Queued message : messages) {
				if(message.published)
					continue;
				int index = 0;
				while(index < queue.size() && queue.get(index).order < message.order)
					index++;
				queue.add(index, message);
			}
		}

		/** Forgets the numbers of the messages queued: they get new ones. */
		void dropNumbers() {
			for(Queued queued : queue)
				queued.number = -1;
		}

		/** Finds the latest edition again after one was dropped: its number may be used again. */
		void updateLatestEdition() {
			latestEdition = lastInserted;
			for(InsertAttempt attempt : inFlight)
				latestEdition = Math.max(latestEdition, attempt.edition);
			for(InsertAttempt attempt : failed.values())
				latestEdition = Math.max(latestEdition, attempt.edition);
		}

		/** When the next edition is due, given what is pending, or {@link #NEVER}. */
		long dueTime(long now) {
			if(!inFlight.isEmpty() && !mayOverlap())
				return NEVER;
			long due;
			if(leaving || joinPending)
				due = now;
			else if(!failed.isEmpty())
				// Composed again, it holds a topic set since, which keeps its own delay.
				due = topicChanged ? Math.max(messagesDue, now) : now;
			else if(messagesDue != NEVER)
				// Another edition due before would hold the messages, without their delay.
				due = messagesDue;
			else
				due = Math.min(followUpDue, inFlight.isEmpty() ? presenceDue : NEVER);
			return due == NEVER ? NEVER : Math.max(due, notBefore);
		}
	}
}
