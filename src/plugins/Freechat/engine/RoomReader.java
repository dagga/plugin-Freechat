/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import freenet.keys.FreenetURI;
import freenet.support.Logger;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.IdentityIds;
import plugins.Freechat.protocol.InvalidEditionException;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.Topic;
import plugins.Freechat.store.KnownMember;
import plugins.Freechat.store.PendingSwitch;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.LatestEditionLookup;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.OwnIdentity;
import plugins.Freechat.wot.WoTException;

/**
 * The reading side of the room engine: it follows the other members of the rooms which the user
 * is in, as doc/protocol.md sections 6 and 6.1 say, and tells a {@link ReaderListener} what it
 * reads. It never publishes anything: reading needs no presence (section 6).
 *
 * <h3>Whom it reads</h3>
 * The members which the view identity of the {@link StateStore} accepts: WoT's list of the
 * identities with the context Freechat and a Score of 0 or more (section 2), refreshed every
 * {@link #MEMBER_LIST_REFRESH}, plus those read in {@code Seen} entries which WoT accepts. No own
 * identity of the node is ever read (section 7.2). Each member is read in every room, at a rate
 * which depends on what the node knows of it there:
 * <ul>
 * <li>present (section 6): every {@link #PRESENT_ACTIVE_MIN} to {@link #PRESENT_ACTIVE_MAX}
 *     while the room is active, a message received or sent in the last
 *     {@link #ACTIVE_ROOM_WINDOW}, else every {@link #PRESENT_IDLE_MIN} to
 *     {@link #PRESENT_IDLE_MAX};</li>
 * <li>known in the room, an edition with a Time in the last 30 days (section 6.1): every
 *     {@link #KNOWN_INTERVAL} &plusmn; {@link #KNOWN_JITTER};</li>
 * <li>the others: every {@link #OTHER_INTERVAL} &plusmn; {@link #OTHER_JITTER}.</li>
 * </ul>
 * When the reader starts or joins a room, the first requests of the known members are spread
 * over {@link #FIRST_KNOWN_POLL_SPREAD}, and those of the others at a random phase of their
 * interval. Members added later, for example after a switch of view identity, start at a random
 * phase of their interval: the switch must not show in the requests (section 7.2).
 *
 * <h3>Editions</h3>
 * An edition found is followed at once by a request of the next one: the reader catches up. The
 * first request of a member never read in a room is a {@link LatestEditionLookup}, and so is the
 * first one after a restart if the last edition read is older than {@link #MAX_AGE}, or after an
 * old edition found while catching up: the reader jumps to the latest edition rather than
 * reading every edition it missed. A member which is not present is looked up again once per
 * {@link #LOOKUP_REFRESH}.
 *
 * <h3>Across restarts</h3>
 * The store keeps, for each member known in a room, the last edition read and the highest
 * message number read: after a restart, the reader goes on from the edition after it, and the
 * messages which the next editions repeat are not shown again (section 4.3). The number is
 * passed to {@link StateStore#recordHighestMessageRead(String, String, long)} after the edition
 * which raised it was passed to {@link StateStore#recordMemberEdition}, at most once per
 * edition, and only when it grew: an edition which only repeats messages costs nothing. The
 * editions skipped are not kept: a message which was still missing when the node stopped is lost.
 *
 * The store keeps too when a lookup from edition 0 found nothing. {@link #LOOKUP_REFRESH} is the
 * freshness bound of that time: a member never read in the room whose lookup found nothing less
 * than {@link #LOOKUP_REFRESH} before is requested at its edition 0 after a restart, as it would
 * have been without the restart, and looked up again {@link #LOOKUP_REFRESH} after that lookup.
 * An older entry is ignored and the member looked up at once, since it may have published many
 * editions since.
 *
 * <h3>Rounds of a present member</h3>
 * A present member may insert several editions at the same time, which arrive in any order. So
 * each round of requests asks for the edition awaited, and if it is not found, for the one after
 * it too. This also makes ULPR offer both. An edition found is followed at once by a request of
 * the next one; when the later one is found first, the one awaited is skipped. It may only be
 * late: as long as a missing message number may be in it, it is requested again at the end of
 * every round, newest first, for {@link #SKIPPED_RETRY}. This goes on at the rate of the room if
 * the member leaves meanwhile, since its last messages may be there. An edition read after a later
 * one counts for its messages and its topic, not for the presence nor for its {@code Seen}
 * entries.
 *
 * An edition which cannot be read does not make the reader skip the ones before it. The next
 * rounds look further ahead, past it, at most {@link #MAX_AHEAD} editions. This adds no
 * request to a round, whatever the member publishes.
 *
 * A request which fails for a transient reason, such as an overloaded node, ends the round. The
 * next one then comes after the delay of an active room, whatever the room, at most
 * {@link #MAX_FAST_RETRIES} times until a round ends without such a failure: without it, a room
 * which wakes up could wait 2 min.
 *
 * <h3>Local checks</h3>
 * The network often brings an edition between two requests: fred's ULPR offers it after a request
 * which did not find it. So the reader looks for the editions of the next round of a present
 * member in the datastore of the node every {@link #LOCAL_CHECK_MIN} to {@link #LOCAL_CHECK_MAX},
 * also while a request of the member runs, which may last a minute. It leaves out the edition
 * which that request asks for: fred ends the request itself when it arrives. This sends nothing to
 * the network. An edition found so is read at once, but the next poll stays where it was, and so
 * does the request which runs. The requests after them ask for the editions which are then
 * awaited.
 *
 * <h3>Lost editions</h3>
 * A lost edition must not hide a member (section 6, "Lost editions"). The rounds of a present
 * member skip it, as above. When a request started by a {@code Seen} entry finds nothing, the
 * edition after the awaited one is requested too, at most once per {@link #PROBE_MIN_GAP}. When a
 * member expires, it is looked up from that edition. After a jump to the edition which a lookup
 * found, the editions in between are read newest first, at once, at most {@link #MAX_GAP_FILL},
 * while they are current and message numbers are missing.
 *
 * <h3>Threads</h3>
 * Every change of the state happens in a job of the {@link EngineExecutor}; the callbacks of
 * the transport and of WoT only queue jobs. The methods which change something queue a job too,
 * and may be called from any thread. {@link #presentMembers(RoomName)} must be called on the
 * executor's thread, as the publishing side does. {@link #getRoomState(RoomName)} may be called
 * from any thread. The known members are written to the disk on another thread, see
 * {@link #terminate()}.
 *
 * <h3>Anonymity</h3>
 * Reading publishes nothing. The polls of the members not present start at random phases, and
 * all the delays are random. A message sent by the user makes the room active, but does not
 * move the polls already scheduled: the faster rate only starts with the next ones, so that the
 * requests do not follow the user's own action. A message received makes the polls of the
 * present members faster at once: every node of the room receives it at about the same time. A
 * local check sends nothing, and an edition which it finds neither starts nor moves a request:
 * otherwise the time of a request would tell the peers when this edition arrived. There is one
 * exception: when the awaited edition is found between two rounds and its message makes the room
 * active, the polls of the present members become faster at once. An edition found during a
 * request, or out of order, leaves this to the next message received otherwise. An edition found
 * locally still changes which editions the next requests are for, and so the length of a round.
 */
public final class RoomReader {

	public static final long PRESENT_ACTIVE_MIN = TimeUnit.SECONDS.toMillis(20);
	public static final long PRESENT_ACTIVE_MAX = TimeUnit.SECONDS.toMillis(30);
	public static final long PRESENT_IDLE_MIN = TimeUnit.MINUTES.toMillis(1);
	public static final long PRESENT_IDLE_MAX = TimeUnit.MINUTES.toMillis(2);

	/** The next editions of a present member are looked for in the datastore after a delay drawn
	 *  from this... */
	public static final long LOCAL_CHECK_MIN = TimeUnit.SECONDS.toMillis(3);
	/** ...to this, inclusive, again and again. */
	public static final long LOCAL_CHECK_MAX = TimeUnit.SECONDS.toMillis(5);

	public static final long KNOWN_INTERVAL = TimeUnit.MINUTES.toMillis(10);
	public static final long KNOWN_JITTER = TimeUnit.MINUTES.toMillis(1);
	public static final long OTHER_INTERVAL = TimeUnit.MINUTES.toMillis(60);
	public static final long OTHER_JITTER = TimeUnit.MINUTES.toMillis(6);

	/** When the reader starts or joins a room, the first requests of the members known there
	 *  are spread over this delay. */
	public static final long FIRST_KNOWN_POLL_SPREAD = TimeUnit.MINUTES.toMillis(1);

	/** A room is active while a message was received or sent in it within this delay. */
	public static final long ACTIVE_ROOM_WINDOW = TimeUnit.MINUTES.toMillis(5);

	/** A member is present until this long after the Time of its last edition, or after its
	 *  reception if earlier (section 6). */
	public static final long MEMBER_EXPIRY = StateStore.MEMBER_EXPIRY;

	/** An edition or a message whose Time is older than this at its reception is old: it does
	 *  not make its author present, nor is the message shown (section 6, "Old editions"). */
	public static final long MAX_AGE = TimeUnit.MINUTES.toMillis(25);

	/** An edition which was skipped, since a later one was found first, is requested again in the
	 *  rounds of this delay while message numbers are missing. An insert which failed is tried
	 *  again for about as long. */
	public static final long SKIPPED_RETRY = TimeUnit.MINUTES.toMillis(10);

	/** At most this many skipped editions are requested again per member: the latest ones. */
	public static final int MAX_SKIPPED = 8;

	/** A round looks at most this many editions after the awaited one, past those which cannot be
	 *  read. */
	public static final int MAX_AHEAD = 8;

	/** After a round of a present member which ended with a transient failure, the next one comes
	 *  as soon as in an active room, at most this many times in a row. */
	public static final int MAX_FAST_RETRIES = 3;

	/** A request started by a Seen entry which finds nothing probes the next edition at most
	 *  once per this delay. */
	public static final long PROBE_MIN_GAP = TimeUnit.MINUTES.toMillis(10);

	/** At most this many editions skipped by a jump are read back. */
	public static final int MAX_GAP_FILL = 8;

	/** At most this many missing message numbers are remembered per member. */
	public static final int MAX_MISSING = 64;

	/** How often the list of members is asked to WoT. The members which are not present are
	 *  polled every 10 to 60 min, so a fresher list would not be read sooner. */
	public static final long MEMBER_LIST_REFRESH = TimeUnit.MINUTES.toMillis(15);

	/** How soon the list of members is asked again after WoT failed to give it. */
	public static final long MEMBER_LIST_RETRY = TimeUnit.MINUTES.toMillis(2);

	/** How soon the list is asked again when WoT does not know the view identity. */
	public static final long VIEW_UNKNOWN_RETRY = TimeUnit.MINUTES.toMillis(10);

	/** WoT busy or timing out is a problem only once it lasts this long, or for
	 *  {@link #WOT_GRACE_TRIES} requests in a row: WoT is busy while it computes scores. */
	public static final long WOT_GRACE = TimeUnit.MINUTES.toMillis(5);
	public static final int WOT_GRACE_TRIES = 3;

	/** A lookup which did not end by then is stopped. The publishing side uses the same. */
	public static final long LOOKUP_TIMEOUT = TimeUnit.MINUTES.toMillis(5);

	/** A member which is not present is looked up again after this delay, see the class. It is
	 *  also how long a lookup which found nothing is trusted after a restart. */
	public static final long LOOKUP_REFRESH = TimeUnit.DAYS.toMillis(1);

	/** A {@code Seen} entry requests a member at once, but at most once per this delay
	 *  (section 6.1): every edition of every member present repeats the list. */
	public static final long SEEN_MIN_GAP = TimeUnit.SECONDS.toMillis(20);

	/** At most this many Seen entries of an edition start a request (section 6.1). */
	public static final int MAX_SEEN_PER_EDITION = 2;

	/** At most this many Seen entries start a request per room and minute (section 6.1). */
	public static final int MAX_SEEN_PER_ROOM_MINUTE = 8;

	/** An ID of a {@code Seen} entry which WoT does not accept, or does not know, is not asked
	 *  again before this delay. */
	public static final long SEEN_REJECTED_RETRY = TimeUnit.HOURS.toMillis(1);

	/** An ID of a {@code Seen} entry is asked again after this delay if WoT failed. */
	public static final long SEEN_FAILED_RETRY = TimeUnit.MINUTES.toMillis(5);

	/** At most this many IDs of Seen entries are remembered as not to be asked again: the
	 *  oldest are forgotten first. */
	public static final int MAX_SEEN_RETRY_ENTRIES = 1024;

	/** How often the members known for more than 30 days are removed from the store. */
	public static final long PRUNE_INTERVAL = TimeUnit.DAYS.toMillis(1);

	/** How many messages are kept per room, for {@link #getRoomState(RoomName)}. */
	public static final int MAX_KEPT_MESSAGES = 200;

	/** After this many failures in a row which may be transient, the problem
	 *  {@link ReaderListener.Problem#NETWORK_UNREACHABLE} starts. */
	public static final int NETWORK_FAILURE_THRESHOLD = 20;

	private static final long NONE = ReaderMember.NONE;

	private static final Cancellable NOTHING = new Cancellable() {
		@Override public void cancel() {
		}
	};

	/** What a fetch is for. */
	private enum Step {
		/** The edition after the last one read. */
		NEXT,
		/** An edition skipped by a jump, read back. */
		GAP,
		/** The edition after the awaited one, in case that one is late or lost. */
		AHEAD,
		/** An edition skipped by a round, requested again at the end of a round. */
		SKIPPED
	}

	/** How an edition was found, which tells what to request after it. */
	private enum Source {
		/** By a request which goes forward: the next one is requested at once. */
		FORWARD,
		/** By reading back an edition skipped by a jump: the one before it may be requested. */
		GAP,
		/** In the datastore, before the next poll: nothing is requested until that poll. */
		LOCAL
	}

	private final EngineExecutor executor;
	private final EditionFetcher fetcher;
	private final LatestEditionLookup lookup;
	private final MemberDirectory directory;
	private final StateStore store;
	private final Random random;
	private final ReaderListener listener;
	private final Executor flushExecutor;

	/** Set by {@link #terminate()}, on any thread: the jobs then do nothing. */
	private volatile boolean terminated = false;

	/** Whether a write of the known members runs. */
	private final AtomicBoolean flushing = new AtomicBoolean(false);

	private boolean started = false;

	/** The view identity whose members are read, or null. */
	private String viewIdentity;

	/** Grows at each change of view identity: a reply of WoT for an older one is dropped. */
	private int generation = 0;

	/** The identities accepted by the view identity, by ID. */
	private final Map<String, Accepted> accepted = new HashMap<String, Accepted>();

	/** The IDs of the own identities of the node, as WoT gave them in the session. */
	private final Set<String> ownIdentities = new HashSet<String>();

	/** Whether WoT gave the own identities once: until then, no Seen entry is followed. */
	private boolean ownIdentitiesKnown = false;

	private final Map<RoomName, ReaderRoom> rooms = new TreeMap<RoomName, ReaderRoom>();

	/** The IDs of {@code Seen} entries asked to WoT, with the rooms where they were seen. */
	private final Map<String, Set<RoomName>> seenRequests = new HashMap<String, Set<RoomName>>();

	/** The IDs of {@code Seen} entries not to ask WoT again before the given time. */
	private final Map<String, Long> seenRetryTimes = new LinkedHashMap<String, Long>() {
		private static final long serialVersionUID = 1L;

		@Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
			return size() > MAX_SEEN_RETRY_ENTRIES;
		}
	};

	private Cancellable memberListTimer;
	private Cancellable flushTimer;
	private Cancellable pruneTimer;

	private final Set<ReaderListener.Problem> problems =
		EnumSet.noneOf(ReaderListener.Problem.class);
	private int transientFailures = 0;
	private int wotBusyFailures = 0;
	private long wotBusySince = NONE;

	/** The order of the messages, topics and arrivals received. */
	private long nextSequence = 0;

	/** An identity accepted by the view identity, and when WoT last said so. */
	private static final class Accepted {
		Identity identity;
		long confirmedTime;

		Accepted(Identity identity, long confirmedTime) {
			this.identity = identity;
			this.confirmedTime = confirmedTime;
		}
	}

	/**
	 * @param random The source of every random delay: a {@link java.security.SecureRandom} in a
	 *     running node, since the delays hide the schedule of the user (section 7).
	 */
	public RoomReader(EngineExecutor executor, EditionFetcher fetcher,
			LatestEditionLookup lookup, MemberDirectory directory, StateStore store, Random random,
			ReaderListener listener) {
		this(executor, fetcher, lookup, directory, store, random, listener, new Executor() {
			@Override public void execute(Runnable command) {
				Thread thread = new Thread(command, "Freechat members flush");
				thread.setDaemon(true);
				thread.start();
			}
		});
	}

	/** @param flushExecutor Runs the writes of the known members, off the engine's thread. */
	RoomReader(EngineExecutor executor, EditionFetcher fetcher, LatestEditionLookup lookup,
			MemberDirectory directory, StateStore store, Random random, ReaderListener listener,
			Executor flushExecutor) {
		this.executor = Objects.requireNonNull(executor);
		this.fetcher = Objects.requireNonNull(fetcher);
		this.lookup = Objects.requireNonNull(lookup);
		this.directory = Objects.requireNonNull(directory);
		this.store = Objects.requireNonNull(store);
		this.random = Objects.requireNonNull(random);
		this.listener = Objects.requireNonNull(listener);
		this.flushExecutor = Objects.requireNonNull(flushExecutor);
	}

	// Entry points ---------------------------------------------------------------------------

	/**
	 * Starts reading the rooms of {@link StateStore#getRooms()} with the view identity of the
	 * store, at once. Prunes the known members of the store now and every
	 * {@link #PRUNE_INTERVAL}, and writes them every {@link StateStore#MEMBERS_FLUSH_INTERVAL}.
	 * Any thread. Calls after the first one do nothing.
	 */
	public void start() {
		post(new Runnable() {
			@Override public void run() {
				if(started)
					return;
				started = true;
				for(String name : store.getRooms()) {
					try {
						addRoom(RoomName.parse(name));
					} catch(IllegalArgumentException e) {
						Logger.error(RoomReader.this, "Invalid room in the store: " + name, e);
					}
				}
				viewIdentity = store.getViewIdentity();
				prune();
				flushTimer = later(new Runnable() {
					@Override public void run() {
						flush();
					}
				}, StateStore.MEMBERS_FLUSH_INTERVAL);
				requestMemberList();
			}

			@Override public String toString() {
				return "Start the room reader";
			}
		});
	}

	/**
	 * Cancels every request and timer, and stops calling the listener. Any thread.
	 *
	 * Called on the executor's thread, for example from a call of the listener, it cancels them
	 * before it returns: the rest of the current job may still update what the reader keeps in
	 * memory, but it starts no request, no timer and no write, and calls the listener no more.
	 * Called on another thread, a job cancels them, and the listener is not called after the
	 * job which may run at that moment.
	 *
	 * The reader owns neither the transport, nor the executor, nor the store. The plugin
	 * terminates them after it: {@code reader.terminate()}, then the transport's
	 * {@code terminate()}, which cancels the requests too if the job could not run, then
	 * {@link EngineExecutor#shutdown()}, which drops the timers, then {@link StateStore#close()}.
	 * A write of the known members which runs at that moment may finish: the store serializes
	 * its writes, so close() waits for it, then writes what changed since.
	 */
	public void terminate() {
		terminated = true;
		Runnable cancel = new Runnable() {
			@Override public void run() {
				cancelEverything();
			}

			@Override public String toString() {
				return "Terminate the room reader";
			}
		};
		if(executor.isEngineThread())
			cancel.run();
		else
			executor.execute(cancel);
	}

	/** The user joined a room: it is read at once. Any thread. */
	public void roomJoined(final RoomName room) {
		Objects.requireNonNull(room);
		post(new Runnable() {
			@Override public void run() {
				if(started && !rooms.containsKey(room))
					addRoom(room);
			}
		});
	}

	/** The user left a room: its requests are cancelled and what was read of it is dropped,
	 *  without events. Any thread. */
	public void roomLeft(final RoomName room) {
		Objects.requireNonNull(room);
		post(new Runnable() {
			@Override public void run() {
				ReaderRoom removed = rooms.remove(room);
				if(removed != null)
					removed.cancelAll();
			}
		});
	}

	/**
	 * The view identity of the store may have changed, by a switch (section 7.2). If it did,
	 * the list of members of the new one is asked to WoT. Meanwhile, the reader goes on reading
	 * as before; then it stops reading the members which the new one does not accept
	 * ({@link ReaderListener.Departure#NOT_ACCEPTED}), and starts reading the new ones at a
	 * random phase. Nothing else changes: no burst of requests shows the moment of the switch.
	 * Any thread. The reader also notices a change at its next refresh of the member list.
	 */
	public void viewIdentityChanged() {
		post(new Runnable() {
			@Override public void run() {
				if(started && !Objects.equals(viewIdentity, store.getViewIdentity()))
					requestMemberList();
			}
		});
	}

	/**
	 * The user sent a message in a room: the room is active (section 6). The polls already
	 * scheduled do not move, see the class. Any thread.
	 */
	public void messageSent(final RoomName room) {
		Objects.requireNonNull(room);
		post(new Runnable() {
			@Override public void run() {
				ReaderRoom state = rooms.get(room);
				if(state == null)
					return;
				if(!isActive(state))
					state.speedUpDue = false;
				state.lastActivity = elapsed();
			}
		});
	}

	/**
	 * The ignore list of the store changed: the topic of each room is chosen again among the
	 * members not ignored, and the listener told if it changed. The messages of a member are
	 * checked against the list when they arrive, and when a state is read. Any thread.
	 */
	public void ignoreListChanged() {
		post(new Runnable() {
			@Override public void run() {
				for(ReaderRoom room : rooms.values())
					updateTopic(room);
			}
		});
	}

	// Accessors ------------------------------------------------------------------------------

	/**
	 * The other members present in a room, the latest arrival first: everyone the node sees
	 * present, ignored members included, since the ignore list is local and must not change
	 * what the node publishes. Never an own identity of the node. Empty if the user is not in
	 * the room. Executor's thread only.
	 */
	public List<String> presentMembers(RoomName room) {
		checkEngineThread();
		ReaderRoom state = rooms.get(room);
		if(state == null)
			return Collections.emptyList();
		List<String> ids = new ArrayList<String>();
		for(ReaderMember member : state.presentMembers()) {
			if(!isOwnIdentity(member.id))
				ids.add(member.id);
		}
		return ids;
	}

	/**
	 * The state of a room, read by a job of the executor: it is exact with respect to the
	 * events of the listener, which are told before or after it, never during it. Any thread;
	 * on the executor's thread, the future is complete when this returns. A caller on another
	 * thread should wait with a timeout: the future never completes once the executor is shut
	 * down. Its continuations run on the executor's thread unless they are given with the
	 * {@code *Async} methods of {@link CompletableFuture}: they must not block it.
	 *
	 * @return Completes with null if the user is not in the room.
	 */
	public CompletableFuture<ReadRoomState> getRoomState(final RoomName room) {
		final CompletableFuture<ReadRoomState> result = new CompletableFuture<ReadRoomState>();
		Runnable read = new Runnable() {
			@Override public void run() {
				ReaderRoom state = rooms.get(room);
				result.complete(state == null || terminated ? null : snapshot(state));
			}
		};
		if(executor.isEngineThread())
			read.run();
		else
			executor.execute(read);
		return result;
	}

	private ReadRoomState snapshot(ReaderRoom room) {
		List<IncomingMessage> messages = new ArrayList<IncomingMessage>();
		for(IncomingMessage message : room.messages) {
			if(!store.isIgnored(message.getAuthor()))
				messages.add(message);
		}
		return new ReadRoomState(room.name, presentMembers(room.name), messages,
			chooseTopic(room), isActive(room));
	}

	// Members and rooms ----------------------------------------------------------------------

	private void addRoom(RoomName name) {
		ReaderRoom room = new ReaderRoom(name);
		rooms.put(name, room);
		for(Accepted identity : accepted.values())
			addMember(room, identity.identity.getID());
		room.populated = !accepted.isEmpty();
	}

	/** Starts reading a member in a room, with a first poll as the class says. */
	private ReaderMember addMember(ReaderRoom room, String id) {
		ReaderMember member = room.members.get(id);
		if(member != null)
			return member;
		member = room.former.remove(id);
		if(member == null) {
			member = new ReaderMember(id);
			KnownMember known = store.getKnownMember(room.name.toString(), id);
			if(known != null) {
				if(known.getLastEdition() <= EditionFetcher.MAX_EDITION)
					member.nextEdition = known.getLastEdition() + 1;
				member.lastActive = known.getLastReceivedTime();
				member.lastLookupTime = now();
				// The messages which its next editions repeat are not shown again.
				member.highestNumber = known.getHighestMessageRead();
				member.recordedNumber = member.highestNumber;
				// Old: jump to the latest edition rather than read every one missed.
				if(now() - known.getLastReceivedTime() > MAX_AGE)
					member.lookupFrom = member.nextEdition;
			} else {
				long noneFound = store.getNoEditionFoundTime(room.name.toString(), id);
				if(noneFound != StateStore.NO_TIME && now() - noneFound < LOOKUP_REFRESH) {
					// A lookup found nothing recently: edition 0 rather than a lookup, until
					// the refresh of that lookup.
					member.nextEdition = 0;
					member.lastLookupTime = Math.min(noneFound, now());
				}
			}
		}
		member.removed = false;
		room.members.put(id, member);
		long delay;
		if(!room.populated && isKnown(member))
			delay = randomDelay(0, FIRST_KNOWN_POLL_SPREAD);
		else
			delay = randomDelay(0, isKnown(member) ? KNOWN_INTERVAL : OTHER_INTERVAL);
		schedulePoll(room, member, delay);
		return member;
	}

	/** Stops reading a member in a room. What it read is kept for the session, in case it
	 *  comes back. */
	private void removeMember(ReaderRoom room, ReaderMember member,
			ReaderListener.Departure departure) {
		room.members.remove(member.id);
		room.former.put(member.id, member);
		member.removed = true;
		member.cancelAll();
		member.endGap();
		member.forgetSkipped();
		member.pendingSeen = null;
		member.fromLookup = false;
		if(member.present) {
			member.present = false;
			notifyLeft(room, member, departure);
		}
		if(room.topics.remove(member.id) != null)
			updateTopic(room);
	}

	/** Accepts an identity in every room, or updates it if it is accepted already. */
	private void accept(Identity identity, long confirmedTime) {
		Accepted known = accepted.get(identity.getID());
		if(known != null) {
			known.identity = identity;
			known.confirmedTime = Math.max(known.confirmedTime, confirmedTime);
			return;
		}
		accepted.put(identity.getID(), new Accepted(identity, confirmedTime));
		for(ReaderRoom room : rooms.values())
			addMember(room, identity.getID());
	}

	private void reject(String id) {
		accepted.remove(id);
		for(ReaderRoom room : rooms.values()) {
			ReaderMember member = room.members.get(id);
			if(member != null)
				removeMember(room, member, ReaderListener.Departure.NOT_ACCEPTED);
		}
	}

	/**
	 * Whether an ID is an own identity of the node, which must never be read: the view
	 * identity, the identities of a pending switch, or one which WoT said is own (section 7.2).
	 */
	private boolean isOwnIdentity(String id) {
		if(id.equals(viewIdentity) || ownIdentities.contains(id))
			return true;
		PendingSwitch pending = store.getPendingSwitch();
		return pending != null && (id.equals(pending.getPreviousIdentity())
			|| id.equals(pending.getTargetIdentity()));
	}

	private void requestMemberList() {
		cancel(memberListTimer);
		memberListTimer = null;
		if(terminated)
			return;
		String view = store.getViewIdentity();
		if(!Objects.equals(view, viewIdentity))
			changeView(view);
		requestOwnIdentities();
		if(view == null)
			return; // viewIdentityChanged() will start.
		final int requestGeneration = generation;
		final long requestTime = elapsed();
		CompletableFuture<List<Identity>> reply;
		try {
			reply = directory.getMembers(view);
		} catch(RuntimeException e) {
			reply = new CompletableFuture<List<Identity>>();
			reply.completeExceptionally(e);
		}
		reply.whenComplete((list, failure) -> post(new Runnable() {
			@Override public void run() {
				if(requestGeneration == generation)
					onMemberList(requestTime, list, failure);
			}

			@Override public String toString() {
				return "Member list from WoT";
			}
		}));
	}

	private void requestOwnIdentities() {
		CompletableFuture<List<OwnIdentity>> reply;
		try {
			reply = directory.getOwnIdentities();
		} catch(RuntimeException e) {
			reply = new CompletableFuture<List<OwnIdentity>>();
			reply.completeExceptionally(e);
		}
		reply.whenComplete((list, failure) -> post(new Runnable() {
			@Override public void run() {
				onOwnIdentities(list, failure);
			}

			@Override public String toString() {
				return "Own identities from WoT";
			}
		}));
	}

	private void onOwnIdentities(List<OwnIdentity> list, Throwable failure) {
		if(failure != null) {
			// Asked again with the list of members. Until then, in doubt, no Seen entry is
			// followed.
			Logger.minor(this, "Cannot get the own identities from WoT: " + unwrap(failure));
			return;
		}
		ownIdentitiesKnown = true;
		// Only added: an identity which was own on this node stays so for the session.
		for(OwnIdentity identity : list)
			ownIdentities.add(identity.getID());
		for(String id : new ArrayList<String>(accepted.keySet())) {
			if(isOwnIdentity(id))
				reject(id);
		}
	}

	private void onMemberList(long requestTime, List<Identity> list, Throwable failure) {
		if(failure != null) {
			onMemberListFailure(unwrap(failure));
			return;
		}
		wotBusyFailures = 0;
		wotBusySince = NONE;
		endProblem(ReaderListener.Problem.WOT_UNAVAILABLE);
		endProblem(ReaderListener.Problem.VIEW_IDENTITY_UNKNOWN);
		Set<String> listed = new HashSet<String>();
		for(Identity identity : list) {
			if(!isAcceptable(identity))
				continue;
			listed.add(identity.getID());
			accept(identity, requestTime);
		}
		// Those which WoT accepted through a Seen entry since the request stay.
		List<String> rejected = new ArrayList<String>();
		for(Map.Entry<String, Accepted> entry : accepted.entrySet()) {
			if(!listed.contains(entry.getKey()) && entry.getValue().confirmedTime < requestTime)
				rejected.add(entry.getKey());
		}
		for(String id : rejected)
			reject(id);
		for(ReaderRoom room : rooms.values())
			room.populated = true;
		Iterator<Long> retryTimes = seenRetryTimes.values().iterator();
		while(retryTimes.hasNext()) {
			if(retryTimes.next() <= elapsed())
				retryTimes.remove();
		}
		scheduleMemberList(MEMBER_LIST_REFRESH);
	}

	private void onMemberListFailure(Throwable cause) {
		WoTException.Kind kind = cause instanceof WoTException
			? ((WoTException)cause).getKind() : WoTException.Kind.ERROR;
		if(kind == WoTException.Kind.TERMINATED)
			return;
		Logger.warning(this, "Cannot get the members from WoT: " + cause);
		if(kind == WoTException.Kind.UNKNOWN_OWN_IDENTITY) {
			startProblem(ReaderListener.Problem.VIEW_IDENTITY_UNKNOWN, cause.toString());
			scheduleMemberList(VIEW_UNKNOWN_RETRY);
			return;
		}
		boolean busy = kind == WoTException.Kind.BUSY || kind == WoTException.Kind.TIMEOUT;
		if(busy) {
			wotBusyFailures++;
			if(wotBusySince == NONE)
				wotBusySince = elapsed();
		}
		if(!busy || wotBusyFailures >= WOT_GRACE_TRIES || elapsed() - wotBusySince >= WOT_GRACE)
			startProblem(ReaderListener.Problem.WOT_UNAVAILABLE, cause.toString());
		scheduleMemberList(MEMBER_LIST_RETRY);
	}

	private boolean isAcceptable(Identity identity) {
		return identity.isAcceptedMember() && !isOwnIdentity(identity.getID())
			&& IdentityIds.isValid(identity.getID()) && identity.getRequestURI() != null;
	}

	private void scheduleMemberList(long delay) {
		cancel(memberListTimer);
		memberListTimer = later(new Runnable() {
			@Override public void run() {
				memberListTimer = null;
				requestMemberList();
			}

			@Override public String toString() {
				return "Refresh the member list";
			}
		}, delay);
	}

	/**
	 * A new view identity: the replies of WoT for the previous one are dropped, and the
	 * decisions about Seen entries forgotten. The members are kept until the list of the new
	 * one arrives.
	 */
	private void changeView(String view) {
		generation++;
		viewIdentity = view;
		seenRequests.clear();
		seenRetryTimes.clear();
		if(view != null && accepted.containsKey(view))
			reject(view);
	}

	private void cancelEverything() {
		for(ReaderRoom room : rooms.values())
			room.cancelAll();
		rooms.clear();
		accepted.clear();
		seenRequests.clear();
		cancel(memberListTimer);
		cancel(flushTimer);
		cancel(pruneTimer);
		memberListTimer = flushTimer = pruneTimer = null;
	}

	// Requests -------------------------------------------------------------------------------

	private void schedulePoll(final ReaderRoom room, final ReaderMember member, long delay) {
		member.cancelPoll();
		member.skippedCursor = Long.MAX_VALUE; // The next poll starts a new round.
		member.pollDue = elapsed() + delay;
		member.pollTimer = later(new Runnable() {
			@Override public void run() {
				member.pollTimer = null;
				if(!member.removed && member.request == null)
					requestNext(room, member, false);
			}

			@Override public String toString() {
				return "Poll " + member.id + " in #" + room.name;
			}
		}, delay);
		scheduleLocalCheck(room, member);
	}

	/** Whether the next editions of a member may be looked for in the datastore now: it is present,
	 *  and waits for its next poll or for the result of a request of one of them. */
	private boolean mayCheckLocally(ReaderMember member) {
		return !terminated && !member.removed && member.present && member.nextEdition >= 0
			&& member.lookupFrom < 0 && (member.pollTimer != null
				|| (member.requestedEdition >= 0 && !member.fromLookup && !member.hasGap()))
			&& accepted.containsKey(member.id);
	}

	/** Plans the next look in the datastore, unless one is planned or runs already. */
	private void scheduleLocalCheck(final ReaderRoom room, final ReaderMember member) {
		if(!mayCheckLocally(member)) {
			member.cancelLocalCheck();
			return;
		}
		if(member.localCheck != null || member.localCheckToken != null)
			return;
		member.localCheck = later(new Runnable() {
			@Override public void run() {
				member.localCheck = null;
				checkLocally(room, member);
			}

			@Override public String toString() {
				return "Local check of " + member.id + " in #" + room.name;
			}
		}, randomDelay(LOCAL_CHECK_MIN, LOCAL_CHECK_MAX));
	}

	/** Looks for the next editions of a member in the datastore, one after the other. No request
	 *  starts nor moves. */
	private void checkLocally(ReaderRoom room, ReaderMember member) {
		member.cancelLocalCheck();
		if(!mayCheckLocally(member))
			return;
		Deque<Long> editions = new ArrayDeque<Long>();
		editions.add(member.nextEdition);
		editions.add(member.editionAhead());
		editions.addAll(member.wantedSkipped(elapsed()));
		lookLocally(room, member, editions);
	}

	/** Looks for the first of the editions which may be there, or plans the next check. */
	private void lookLocally(ReaderRoom room, ReaderMember member, Deque<Long> editions) {
		while(!editions.isEmpty() && (editions.peekFirst() == member.requestedEdition
				|| member.unreadable.contains(editions.peekFirst())))
			editions.pollFirst();
		if(editions.isEmpty()) {
			scheduleLocalCheck(room, member);
			return;
		}
		Object token = new Object();
		member.localCheckToken = token;
		try {
			member.localCheck = fetcher.fetchLocally(requestURI(member), roomName(room),
				editions.pollFirst(), new LocalCallback(room, member, token, editions));
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot look for " + member.id + " in #" + room.name, e);
			member.cancelLocalCheck();
			scheduleLocalCheck(room, member);
		}
	}

	private void scheduleNormalPoll(ReaderRoom room, ReaderMember member) {
		schedulePoll(room, member, pollInterval(room, member));
	}

	/** A request failed for a transient reason: a present member is not left for the long delay of
	 *  an idle room, see the class. */
	private void schedulePollAfterFailure(ReaderRoom room, ReaderMember member) {
		member.failures++;
		if(member.present && member.failures <= MAX_FAST_RETRIES)
			schedulePoll(room, member, randomDelay(PRESENT_ACTIVE_MIN, PRESENT_ACTIVE_MAX));
		else
			scheduleNormalPoll(room, member);
	}

	/** The delay until the next poll of a member, after a request which found nothing new. */
	private long pollInterval(ReaderRoom room, ReaderMember member) {
		// A member who left may have messages in the editions skipped.
		if(member.present || !member.wantedSkipped(elapsed()).isEmpty()) {
			return isActive(room) ? randomDelay(PRESENT_ACTIVE_MIN, PRESENT_ACTIVE_MAX)
				: randomDelay(PRESENT_IDLE_MIN, PRESENT_IDLE_MAX);
		}
		if(isKnown(member))
			return randomDelay(KNOWN_INTERVAL - KNOWN_JITTER, KNOWN_INTERVAL + KNOWN_JITTER);
		return randomDelay(OTHER_INTERVAL - OTHER_JITTER, OTHER_INTERVAL + OTHER_JITTER);
	}

	/** Requests the next edition of a member, or looks it up, see the class. */
	private void requestNext(ReaderRoom room, ReaderMember member, boolean accelerated) {
		boolean refresh = !member.present && member.lastLookupTime != NONE
			&& now() - member.lastLookupTime >= LOOKUP_REFRESH;
		if(member.nextEdition < 0)
			startLookup(room, member, 0);
		else if(member.lookupFrom >= 0)
			startLookup(room, member, member.lookupFrom);
		else if(refresh)
			startLookup(room, member, member.nextEdition);
		else
			startFetch(room, member, member.nextEdition, Step.NEXT, accelerated);
	}

	private void startLookup(final ReaderRoom room, final ReaderMember member, final long from) {
		start(room, member, -1, false, token -> lookup.lookUp(requestURI(member), roomName(room),
			from, LOOKUP_TIMEOUT, new LookupCallback(room, member, token, from)));
	}

	private void startFetch(final ReaderRoom room, final ReaderMember member,
			final long edition, final Step step, boolean accelerated) {
		start(room, member, edition, accelerated, token -> fetcher.fetch(requestURI(member),
			roomName(room), edition, new FetchCallback(room, member, token, step)));
	}

	/**
	 * Starts a request of a member, unless the reader is terminated.
	 *
	 * @param edition The edition requested, or -1 for a lookup.
	 */
	private void start(ReaderRoom room, ReaderMember member, long edition, boolean accelerated,
			Function<Object, Cancellable> request) {
		member.cancelPoll();
		member.cancelRequest();
		if(terminated || member.removed || !accepted.containsKey(member.id)) {
			member.cancelLocalCheck();
			return;
		}
		Object token = new Object();
		member.requestToken = token;
		member.requestedEdition = edition;
		member.accelerated = accelerated;
		member.lastRequestStart = elapsed();
		try {
			member.request = request.apply(token);
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot request " + member.id + " in #" + room.name, e);
			member.cancelRequest();
			scheduleNormalPoll(room, member);
			return;
		}
		scheduleLocalCheck(room, member);
	}

	private FreenetURI requestURI(ReaderMember member) {
		return accepted.get(member.id).identity.getRequestURI();
	}

	private static String roomName(ReaderRoom room) {
		return room.name.toString();
	}

	/** Runs a job for the result of a request, unless the request was replaced or dropped. */
	private void onResult(final ReaderMember member, final Object token,
			final Function<Boolean, Void> job) {
		post(new Runnable() {
			@Override public void run() {
				if(member.removed || member.requestToken != token)
					return;
				boolean accelerated = member.accelerated;
				member.request = null;
				member.requestToken = null;
				member.requestedEdition = -1;
				member.accelerated = false;
				job.apply(accelerated);
			}

			@Override public String toString() {
				return "Result of a request of " + member.id;
			}
		});
	}

	private final class FetchCallback implements EditionFetcher.Callback {
		private final ReaderRoom room;
		private final ReaderMember member;
		private final Object token;
		private final Step step;

		FetchCallback(ReaderRoom room, ReaderMember member, Object token, Step step) {
			this.room = room;
			this.member = member;
			this.token = token;
			this.step = step;
		}

		@Override public void onFetched(final long edition, final byte[] data) {
			onResult(member, token, accelerated -> {
				networkAnswered();
				if(step == Step.GAP)
					onEditionFetched(room, member, edition, data, Source.GAP);
				else if(step == Step.SKIPPED) {
					readSkipped(room, member, edition, data, true);
					endRound(room, member);
				} else if(edition < member.nextEdition) {
					// A later one was found in the datastore meanwhile.
					readSkipped(room, member, edition, data, true);
					requestNext(room, member, false);
				} else
					onEditionFetched(room, member, edition, data, Source.FORWARD);
				return null;
			});
		}

		@Override public void onNotFound(final long edition) {
			onResult(member, token, accelerated -> {
				networkAnswered();
				if(step == Step.GAP) {
					member.gapHigh = edition - 1;
					continueGap(room, member, true);
				} else if(step == Step.SKIPPED || edition > member.nextEdition)
					endRound(room, member);
				else if(edition < member.nextEdition)
					requestNext(room, member, false); // Skipped meanwhile, by a local check.
				else
					onCaughtUp(room, member, accelerated);
				return null;
			});
		}

		@Override public void onFailed(final long edition, final TransportFailure failure) {
			onResult(member, token, accelerated -> {
				if(failure.getKind() != TransportFailure.Kind.FATAL) {
					// A collision cannot happen to a fetch: retried as a transient failure.
					networkFailed(failure);
					member.endGap();
					schedulePollAfterFailure(room, member);
					return null;
				}
				// Invalid or too large: the edition is dropped (section 6). The next one is not
				// requested at once, in case every edition fails so.
				networkAnswered();
				Logger.normal(RoomReader.this, "Dropped edition " + edition + " of "
					+ member.id + " in #" + room.name + ": " + failure);
				if(step == Step.GAP) {
					member.gapHigh = edition - 1;
					continueGap(room, member, true);
					return null;
				}
				dropUnreadable(member, edition);
				member.endGap();
				endRound(room, member);
				return null;
			});
		}
	}

	/** An edition of a member which goes forward cannot be read. If it is the one awaited, the
	 *  next one is awaited; a later one does not make the reader skip those before it. */
	private static void dropUnreadable(ReaderMember member, long edition) {
		if(edition == member.nextEdition)
			member.advanceTo(edition + 1);
		else if(edition > member.nextEdition)
			member.unreadable.add(edition);
		else
			member.skipped.remove(edition);
	}

	/** The result of a look in the datastore. It tells nothing about the network. */
	private final class LocalCallback implements EditionFetcher.Callback {
		private final ReaderRoom room;
		private final ReaderMember member;
		private final Object token;
		/** The editions to look for after this one. */
		private final Deque<Long> others;

		LocalCallback(ReaderRoom room, ReaderMember member, Object token, Deque<Long> others) {
			this.room = room;
			this.member = member;
			this.token = token;
			this.others = others;
		}

		private void onLocalResult(final Runnable job) {
			post(new Runnable() {
				@Override public void run() {
					if(member.removed || member.localCheckToken != token)
						return;
					member.localCheck = null;
					member.localCheckToken = null;
					if(mayCheckLocally(member))
						job.run();
				}

				@Override public String toString() {
					return "Result of a local check of " + member.id;
				}
			});
		}

		@Override public void onFetched(final long edition, final byte[] data) {
			onLocalResult(() -> {
				if(edition >= member.nextEdition)
					onEditionFetched(room, member, edition, data, Source.LOCAL);
				else
					readSkipped(room, member, edition, data, false);
				// The editions after it may be there too.
				checkLocally(room, member);
			});
		}

		@Override public void onNotFound(long edition) {
			onLocalResult(() -> lookLocally(room, member, others));
		}

		@Override public void onFailed(long edition, TransportFailure failure) {
			onLocalResult(() -> {
				// Left to the next request of this edition, which drops it.
				if(failure.getKind() == TransportFailure.Kind.FATAL)
					member.unreadable.add(edition);
				lookLocally(room, member, others);
			});
		}
	}

	private final class LookupCallback implements LatestEditionLookup.Callback {
		private final ReaderRoom room;
		private final ReaderMember member;
		private final Object token;
		/** The edition from which the lookup searches. */
		private final long from;

		LookupCallback(ReaderRoom room, ReaderMember member, Object token, long from) {
			this.room = room;
			this.member = member;
			this.token = token;
			this.from = from;
		}

		@Override public void onFound(final long latestEdition) {
			onResult(member, token, accelerated -> {
				networkAnswered();
				found(latestEdition);
				return null;
			});
		}

		@Override public void onNoneFound() {
			onResult(member, token, accelerated -> {
				networkAnswered();
				member.lastLookupTime = now();
				member.lookupFrom = -1;
				if(member.nextEdition < 0)
					member.nextEdition = 0;
				if(from == 0) {
					// The member never published in the room: remembered across a restart.
					try {
						store.recordNoEditionFound(roomName(room), member.id, now());
					} catch(RuntimeException e) {
						Logger.error(RoomReader.this, "Cannot record the lookup of "
							+ member.id + " in #" + room.name, e);
					}
				}
				scheduleNormalPoll(room, member);
				return null;
			});
		}

		@Override public void onFailed(final TransportFailure failure) {
			onResult(member, token, accelerated -> {
				if(failure.getKind() != TransportFailure.Kind.FATAL) {
					networkFailed(failure);
					schedulePollAfterFailure(room, member);
					return null;
				}
				// Retrying cannot help soon: no lookup before the next refresh.
				networkAnswered();
				Logger.normal(RoomReader.this, "Lookup of " + member.id + " in #" + room.name
					+ " failed: " + failure);
				member.lastLookupTime = now();
				member.lookupFrom = -1;
				schedulePoll(room, member, member.nextEdition < 0 ? LOOKUP_REFRESH
					: pollInterval(room, member));
				return null;
			});
		}

		@Override public void onTimedOut(final long latestFoundEdition) {
			onResult(member, token, accelerated -> {
				if(latestFoundEdition >= 0)
					found(latestFoundEdition);
				else
					scheduleNormalPoll(room, member);
				return null;
			});
		}

		/** Reads the edition found; the editions skipped are read back afterwards if needed. */
		private void found(long latestEdition) {
			member.lastLookupTime = now();
			member.lookupFrom = -1;
			if(latestEdition > EditionFetcher.MAX_EDITION) {
				// Nothing could follow it: as if nothing was found.
				if(member.nextEdition < 0)
					member.nextEdition = 0;
				scheduleNormalPoll(room, member);
				return;
			}
			long next = Math.max(0, member.nextEdition);
			if(latestEdition < next) {
				requestNext(room, member, false);
				return;
			}
			if(latestEdition > next) {
				member.gapLow = next;
				member.gapHigh = latestEdition - 1;
				member.gapFills = 0;
			}
			member.advanceTo(latestEdition);
			member.fromLookup = true;
			startFetch(room, member, latestEdition, Step.NEXT, false);
		}
	}

	/**
	 * The next edition of a member was not found: the reader caught up. It acts on the Seen
	 * entries of the latest edition (section 6.1), and looks ahead: always for a present member,
	 * and sometimes after a Seen entry, see the class.
	 */
	private void onCaughtUp(ReaderRoom room, ReaderMember member, boolean accelerated) {
		List<String> seen = member.pendingSeen;
		member.pendingSeen = null;
		if(seen != null)
			onSeenList(room, seen);
		if(member.removed || member.request != null)
			return;
		boolean ahead = member.present;
		if(!ahead && accelerated) {
			long now = elapsed();
			ahead = member.probedAt == NONE || now - member.probedAt >= PROBE_MIN_GAP;
			if(ahead)
				member.probedAt = now;
		}
		if(ahead)
			startFetch(room, member, member.editionAhead(), Step.AHEAD, false);
		else
			endRound(room, member);
	}

	/** Nothing is left to find forward: requests each edition skipped once, if it may hold a
	 *  missing message, then plans the next round. */
	private void endRound(ReaderRoom room, ReaderMember member) {
		for(long edition : member.wantedSkipped(elapsed())) {
			if(edition < member.skippedCursor) {
				member.skippedCursor = edition;
				startFetch(room, member, edition, Step.SKIPPED, false);
				return;
			}
		}
		member.failures = 0;
		scheduleNormalPoll(room, member);
	}

	/** Goes on reading back the editions skipped by a jump, or ends and goes forward. */
	private void continueGap(ReaderRoom room, ReaderMember member, boolean lastWasCurrent) {
		member.gapFills++;
		if(member.hasGap() && member.gapFills < MAX_GAP_FILL && lastWasCurrent
				&& !member.missing.isEmpty()) {
			startFetch(room, member, member.gapHigh, Step.GAP, false);
			return;
		}
		member.endGap();
		requestNext(room, member, false);
	}

	// Editions -------------------------------------------------------------------------------

	private void onEditionFetched(ReaderRoom room, ReaderMember member, long number,
			byte[] data, Source source) {
		boolean gap = source == Source.GAP;
		long now = now();
		long nowSeconds = TimeUnit.MILLISECONDS.toSeconds(now);
		boolean fromLookup = member.fromLookup;
		member.fromLookup = false;
		Edition edition;
		try {
			edition = EditionDecoder.decode(data, room.name, nowSeconds);
		} catch(InvalidEditionException e) {
			Logger.normal(this, "Dropped edition " + number + " of " + member.id + " in #"
				+ room.name + ": " + e.getMessage());
			if(gap) {
				member.gapHigh = number - 1;
				continueGap(room, member, true);
				return;
			}
			boolean awaited = number == member.nextEdition;
			dropUnreadable(member, number);
			if(source == Source.LOCAL)
				return;
			if(awaited)
				requestNext(room, member, false);
			else
				endRound(room, member);
			return;
		}
		long oldest = nowSeconds - TimeUnit.MILLISECONDS.toSeconds(MAX_AGE);
		boolean current = edition.getTime() >= oldest;
		recordEdition(room, member, number, edition, now);
		if(gap) {
			receiveContent(room, member, number, edition, oldest, now, true);
			member.gapHigh = number - 1;
			continueGap(room, member, current);
			return;
		}

		// See "Anonymity" in the class for the one local find which makes the polls faster.
		boolean mayMovePolls = source != Source.LOCAL
			|| (number == member.nextEdition && member.request == null);
		// More than one only after a look ahead: the editions in between may be late.
		member.skip(number, elapsed() + SKIPPED_RETRY);
		member.advanceTo(number + 1);
		if(current && edition.getPresence() == Presence.HERE)
			markPresent(room, member, edition, now);
		receiveContent(room, member, number, edition, oldest, now, mayMovePolls);
		if(edition.getPresence() == Presence.LEAVING && member.present) {
			member.present = false;
			member.cancelExpiry();
			notifyLeft(room, member, ReaderListener.Departure.LEAVING);
		}
		if(terminated || member.removed)
			return;
		member.pendingSeen = current && !edition.getSeen().isEmpty() ? edition.getSeen() : null;
		if(!current && !fromLookup && !member.hasGap()) {
			// Catching up with old editions: jump to the latest one.
			member.lookupFrom = member.nextEdition;
		}
		if(source == Source.LOCAL)
			return; // The next poll, or the request which runs, goes on.
		if(member.hasGap()) {
			if(current && !member.missing.isEmpty()) {
				startFetch(room, member, member.gapHigh, Step.GAP, false);
				return;
			}
			member.endGap();
		}
		requestNext(room, member, false);
	}

	/** Reads an edition found after a later one, unless it was read already. Its presence and its
	 *  Seen entries are out of date. */
	private void readSkipped(ReaderRoom room, ReaderMember member, long number, byte[] data,
			boolean mayMovePolls) {
		if(member.skipped.remove(number) == null)
			return;
		long now = now();
		long nowSeconds = TimeUnit.MILLISECONDS.toSeconds(now);
		Edition edition;
		try {
			edition = EditionDecoder.decode(data, room.name, nowSeconds);
		} catch(InvalidEditionException e) {
			Logger.normal(this, "Dropped edition " + number + " of " + member.id + " in #"
				+ room.name + ": " + e.getMessage());
			return;
		}
		recordEdition(room, member, number, edition, now);
		receiveContent(room, member, number, edition,
			nowSeconds - TimeUnit.MILLISECONDS.toSeconds(MAX_AGE), now, mayMovePolls);
	}

	/** The topic of an edition, if it is newer than the one known, and its messages.
	 *
	 *  @param mayMovePolls See {@link #receiveMessages}. */
	private void receiveContent(ReaderRoom room, ReaderMember member, long number,
			Edition edition, long oldest, long now, boolean mayMovePolls) {
		if(edition.getTopic() != null)
			receiveTopic(room, member, number, edition.getTopic());
		member.lowestEdition = Math.min(member.lowestEdition, number);
		List<Message> messages = edition.getMessages();
		if(!messages.isEmpty())
			member.narrowSkipped(number, messages.get(0).getNumber());
		receiveMessages(room, member, edition, oldest, now, mayMovePolls);
		recordHighestRead(room, member);
	}

	/**
	 * Records the edition in the store, with the time which makes the member known in the room:
	 * the time of the edition, or of its reception if earlier. An edition older than
	 * {@link StateStore#KNOWN_MEMBER_RETENTION} is not recorded: the next prune would drop it.
	 */
	private void recordEdition(ReaderRoom room, ReaderMember member, long number,
			Edition edition, long now) {
		long active = Math.min(now, TimeUnit.SECONDS.toMillis(edition.getTime()));
		if(active < now - StateStore.KNOWN_MEMBER_RETENTION)
			return;
		member.lastActive = member.lastActive == NONE ? active
			: Math.max(member.lastActive, active);
		try {
			store.recordMemberEdition(room.name.toString(), member.id, number, active);
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot record edition " + number + " of " + member.id, e);
		}
	}

	/**
	 * Records in the store the highest message number read of a member, if it grew since it was
	 * last recorded, so that the messages which its next editions repeat are not shown again
	 * after a restart (section 4.3). It follows {@link #recordEdition}, since the store keeps the
	 * number on the known member. An edition which repeats only messages already read records
	 * nothing. If the store does not know the member, for example after an edition too old to be
	 * recorded, nothing is recorded, and the number is passed again with the next edition.
	 */
	private void recordHighestRead(ReaderRoom room, ReaderMember member) {
		if(member.highestNumber <= member.recordedNumber)
			return;
		try {
			if(store.recordHighestMessageRead(roomName(room), member.id, member.highestNumber))
				member.recordedNumber = member.highestNumber;
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot record the messages read of " + member.id, e);
		}
	}

	/** A current edition with {@code here}: present until {@link #MEMBER_EXPIRY} after its
	 *  Time, or after its reception if earlier (section 6). */
	private void markPresent(ReaderRoom room, ReaderMember member, Edition edition, long now) {
		if(isOwnIdentity(member.id))
			return;
		long until = Math.min(now, TimeUnit.SECONDS.toMillis(edition.getTime()))
			+ MEMBER_EXPIRY;
		if(until <= now)
			return;
		// On the clock of the delays: a change of the wall clock does not make it present longer.
		long elapsed = elapsed();
		member.presentUntil = Math.max(member.presentUntil, elapsed + until - now);
		scheduleExpiry(room, member, member.presentUntil - elapsed);
		if(!member.present) {
			member.present = true;
			member.arrivalSequence = nextSequence++;
			notifyJoined(room, member);
		}
	}

	private void scheduleExpiry(final ReaderRoom room, final ReaderMember member, long delay) {
		member.cancelExpiry();
		member.expiryTimer = later(new Runnable() {
			@Override public void run() {
				member.expiryTimer = null;
				if(member.removed || !member.present)
					return;
				if(elapsed() < member.presentUntil) {
					scheduleExpiry(room, member, member.presentUntil - elapsed());
					return;
				}
				member.present = false;
				notifyLeft(room, member, ReaderListener.Departure.EXPIRED);
				// Its next edition may be lost: look up from the one after it.
				if(!member.removed && member.nextEdition >= 0) {
					member.lookupFrom = member.nextEdition + 1;
					requestNext(room, member, false);
				}
			}

			@Override public String toString() {
				return "Expiry of " + member.id + " in #" + room.name;
			}
		}, delay);
	}

	/**
	 * Keeps the latest topic of a member. A topic repeated by its later editions keeps the time
	 * and the order of its first reception (section 6), see {@link Topic#repeats(Topic)}. The
	 * editions skipped by a jump are read after a later one, whose topic is newer.
	 *
	 * @param number The edition which holds the topic.
	 */
	private void receiveTopic(ReaderRoom room, ReaderMember member, long number, Topic topic) {
		if(number < member.topicEdition)
			return;
		member.topicEdition = number;
		IncomingTopic previous = member.topic;
		if(previous == null || !(topic.repeats(previous.getTopic())
				|| (!previous.isTimeUnknown() && topic.getTime() < previous.getTime()))) {
			// Without an earlier edition read, it may be a topic set long ago and repeated.
			member.topic = new IncomingTopic(room.name, member.id, topic, nextSequence++,
				topic.isTimeReplaced() && member.lowestEdition > number);
		}
		room.topics.put(member.id, member.topic);
		updateTopic(room);
	}

	/** The topic of the room among the members not ignored now, or null. */
	private IncomingTopic chooseTopic(ReaderRoom room) {
		IncomingTopic best = null;
		for(IncomingTopic topic : room.topics.values()) {
			if(!store.isIgnored(topic.getAuthor()) && (best == null || topic.isAfter(best)))
				best = topic;
		}
		return best;
	}

	private void updateTopic(ReaderRoom room) {
		IncomingTopic topic = chooseTopic(room);
		if(topic != room.topic) {
			room.topic = topic;
			notifyTopic(room, topic);
		}
	}

	/** Shows the new messages, which are neither repeated nor old (section 6).
	 *
	 *  @param mayMovePolls Whether the polls may become faster at once if the room becomes
	 *  		active, rather than at the next message for which they may. */
	private void receiveMessages(ReaderRoom room, ReaderMember member, Edition edition,
			long oldest, long now, boolean mayMovePolls) {
		boolean ignored = store.isIgnored(member.id);
		for(Message message : edition.getMessages()) {
			if(!member.takeNumber(message.getNumber()))
				continue; // Repeated (section 4.3), or a number which went back.
			if(message.getTime() < oldest)
				continue;
			if(!isActive(room))
				room.speedUpDue = true;
			room.lastActivity = elapsed();
			if(room.speedUpDue && mayMovePolls) {
				room.speedUpDue = false;
				speedUp(room);
			}
			if(ignored)
				continue;
			IncomingMessage incoming = new IncomingMessage(room.name, member.id, message, now,
				nextSequence++);
			room.addMessage(incoming, MAX_KEPT_MESSAGES);
			notifyMessage(incoming);
		}
	}

	/** The room became active: the present members are polled at the faster rate at once. */
	private void speedUp(ReaderRoom room) {
		for(ReaderMember member : room.members.values()) {
			if(member.present && member.pollTimer != null
					&& member.pollDue > elapsed() + PRESENT_ACTIVE_MAX)
				schedulePoll(room, member, randomDelay(PRESENT_ACTIVE_MIN, PRESENT_ACTIVE_MAX));
		}
	}

	// Seen entries ---------------------------------------------------------------------------

	/**
	 * The Seen entries of the latest edition of a member, once the node caught up with it
	 * (section 6.1): at most {@link #MAX_SEEN_PER_EDITION} of them start a request, and at most
	 * {@link #MAX_SEEN_PER_ROOM_MINUTE} per room and minute.
	 */
	private void onSeenList(ReaderRoom room, List<String> seen) {
		long now = elapsed();
		while(!room.seenActions.isEmpty()
				&& room.seenActions.peekFirst() <= now - TimeUnit.MINUTES.toMillis(1))
			room.seenActions.pollFirst();
		int acted = 0;
		for(String id : seen) {
			if(acted >= MAX_SEEN_PER_EDITION
					|| room.seenActions.size() >= MAX_SEEN_PER_ROOM_MINUTE)
				return;
			if(onSeen(room, id)) {
				acted++;
				room.seenActions.addLast(now);
			}
		}
	}

	/** @return Whether the entry started a request, to the network or to WoT. */
	private boolean onSeen(ReaderRoom room, String id) {
		// In doubt, until WoT told the own identities, an ID may be one of them.
		if(!ownIdentitiesKnown || isOwnIdentity(id))
			return false;
		ReaderMember member = room.members.get(id);
		if(member != null)
			return accelerate(room, member);
		Set<RoomName> waiting = seenRequests.get(id);
		if(waiting != null) {
			waiting.add(room.name);
			return false;
		}
		Long retryTime = seenRetryTimes.get(id);
		if(retryTime != null && elapsed() < retryTime)
			return false;
		seenRetryTimes.remove(id);
		waiting = new HashSet<RoomName>();
		waiting.add(room.name);
		seenRequests.put(id, waiting);
		final int requestGeneration = generation;
		final String seenId = id;
		CompletableFuture<Identity> reply;
		try {
			reply = directory.getIdentity(id, viewIdentity);
		} catch(RuntimeException e) {
			reply = new CompletableFuture<Identity>();
			reply.completeExceptionally(e);
		}
		reply.whenComplete((identity, failure) -> post(new Runnable() {
			@Override public void run() {
				if(requestGeneration == generation)
					onSeenIdentity(seenId, identity, failure);
			}

			@Override public String toString() {
				return "Identity of a Seen entry from WoT";
			}
		}));
		return true;
	}

	private void onSeenIdentity(String id, Identity identity, Throwable failure) {
		Set<RoomName> waiting = seenRequests.remove(id);
		if(waiting == null)
			return;
		if(failure != null) {
			Throwable cause = unwrap(failure);
			boolean unknown = cause instanceof WoTException
				&& ((WoTException)cause).getKind() == WoTException.Kind.UNKNOWN_IDENTITY;
			Logger.minor(this, "WoT did not give the identity of a Seen entry: " + cause);
			seenRetryTimes.put(id, elapsed() + (unknown ? SEEN_REJECTED_RETRY
				: SEEN_FAILED_RETRY));
			return;
		}
		if(identity.isOwnIdentity())
			ownIdentities.add(id);
		if(!id.equals(identity.getID()) || !isAcceptable(identity)) {
			seenRetryTimes.put(id, elapsed() + SEEN_REJECTED_RETRY);
			return;
		}
		accept(identity, elapsed());
		for(RoomName name : waiting) {
			ReaderRoom room = rooms.get(name);
			ReaderMember member = room == null ? null : room.members.get(id);
			if(member != null)
				accelerate(room, member);
		}
	}

	/** Requests the next edition of a member which is not present at once, unless it was
	 *  requested in the last {@link #SEEN_MIN_GAP}. @return Whether it did. */
	private boolean accelerate(ReaderRoom room, ReaderMember member) {
		if(member.present || member.request != null)
			return false;
		if(member.lastRequestStart != NONE && elapsed() - member.lastRequestStart < SEEN_MIN_GAP)
			return false;
		requestNext(room, member, true);
		return member.request != null;
	}

	// Store ----------------------------------------------------------------------------------

	/** Writes the known members on the flush executor, unless a write still runs. */
	private void flush() {
		if(flushing.compareAndSet(false, true)) {
			try {
				flushExecutor.execute(new Runnable() {
					@Override public void run() {
						try {
							store.flushMembers();
						} catch(IOException e) {
							Logger.error(RoomReader.this, "Cannot write the known members", e);
						} finally {
							flushing.set(false);
						}
					}
				});
			} catch(RuntimeException e) {
				flushing.set(false);
				Logger.error(this, "Cannot start writing the known members", e);
			}
		}
		flushTimer = later(new Runnable() {
			@Override public void run() {
				flush();
			}

			@Override public String toString() {
				return "Flush the known members";
			}
		}, StateStore.MEMBERS_FLUSH_INTERVAL);
	}

	private void prune() {
		try {
			store.pruneKnownMembers(now());
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot prune the known members", e);
		}
		pruneTimer = later(new Runnable() {
			@Override public void run() {
				prune();
			}

			@Override public String toString() {
				return "Prune the known members";
			}
		}, PRUNE_INTERVAL);
	}

	// Problems -------------------------------------------------------------------------------

	private void networkFailed(TransportFailure failure) {
		Logger.minor(this, "Request failed: " + failure);
		transientFailures++;
		if(transientFailures >= NETWORK_FAILURE_THRESHOLD) {
			startProblem(ReaderListener.Problem.NETWORK_UNREACHABLE,
				failure.getDescription());
		}
	}

	private void networkAnswered() {
		transientFailures = 0;
		endProblem(ReaderListener.Problem.NETWORK_UNREACHABLE);
	}

	private void startProblem(ReaderListener.Problem problem, String detail) {
		if(!problems.add(problem) || terminated)
			return;
		try {
			listener.problemStarted(problem, detail);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void endProblem(ReaderListener.Problem problem) {
		if(!problems.remove(problem) || terminated)
			return;
		try {
			listener.problemEnded(problem);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	// Listener -------------------------------------------------------------------------------

	private void notifyJoined(ReaderRoom room, ReaderMember member) {
		if(terminated)
			return;
		try {
			listener.memberJoined(room.name, member.id);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyLeft(ReaderRoom room, ReaderMember member,
			ReaderListener.Departure departure) {
		member.cancelExpiry();
		if(terminated)
			return;
		try {
			listener.memberLeft(room.name, member.id, departure);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyMessage(IncomingMessage message) {
		if(terminated)
			return;
		try {
			listener.messageReceived(message);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyTopic(ReaderRoom room, IncomingTopic topic) {
		if(terminated)
			return;
		try {
			listener.topicChanged(room.name, topic);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	// Helpers --------------------------------------------------------------------------------

	private boolean isActive(ReaderRoom room) {
		return room.lastActivity != NONE && elapsed() - room.lastActivity < ACTIVE_ROOM_WINDOW;
	}

	private boolean isKnown(ReaderMember member) {
		return member.lastActive != NONE
			&& now() - member.lastActive <= StateStore.KNOWN_MEMBER_RETENTION;
	}

	/** A delay from min to max inclusive, both at most a few hours. */
	private long randomDelay(long min, long max) {
		return min + random.nextInt((int)(max - min) + 1);
	}

	/** The wall clock: for the times of the editions and of the store. */
	private long now() {
		return executor.currentTimeMillis();
	}

	/** For what happened or is due in the session, see {@link EngineExecutor#elapsedMillis()}. */
	private long elapsed() {
		return executor.elapsedMillis();
	}

	private void checkEngineThread() {
		if(!executor.isEngineThread())
			throw new IllegalStateException("Not on the thread of the engine");
	}

	/** Queues a job which does nothing once the reader is terminated. */
	private void post(final Runnable job) {
		executor.execute(guard(job));
	}

	/** Schedules a job which does nothing once the reader is terminated; nothing is scheduled
	 *  if it already is. */
	private Cancellable later(Runnable job, long delay) {
		if(terminated)
			return NOTHING;
		return executor.schedule(guard(job), delay);
	}

	private Runnable guard(final Runnable job) {
		return new Runnable() {
			@Override public void run() {
				if(!terminated)
					job.run();
			}

			@Override public String toString() {
				return job.toString();
			}
		};
	}

	private static void cancel(Cancellable cancellable) {
		if(cancellable != null)
			cancellable.cancel();
	}

	private static Throwable unwrap(Throwable failure) {
		while(failure instanceof CompletionException && failure.getCause() != null)
			failure = failure.getCause();
		return failure;
	}

	/** The number of IDs of Seen entries not to ask again, for the tests. */
	int seenRetryEntries() {
		return seenRetryTimes.size();
	}
}
