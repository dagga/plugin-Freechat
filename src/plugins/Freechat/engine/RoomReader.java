/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import freenet.keys.FreenetURI;
import freenet.support.Logger;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.IdentityIds;
import plugins.Freechat.protocol.InvalidEditionException;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.store.KnownMember;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.LatestEditionLookup;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.WoTException;

/**
 * The reading side of the room engine: it follows the other members of the rooms which the user
 * is in, as doc/protocol.md sections 6 and 6.1 say, and tells a {@link ReaderListener} what it
 * reads. It never publishes anything: reading needs no presence (section 6).
 *
 * <h3>Whom it reads</h3>
 * The members which the view identity of the {@link StateStore} accepts: WoT's list of the
 * identities with the context Freechat and a Score of 0 or more (section 2), refreshed every
 * {@link #MEMBER_LIST_REFRESH}, plus those read in {@code Seen} entries which WoT accepts. Each
 * of them is read in every room, at a rate which depends on what the node knows of it there:
 * <ul>
 * <li>present (section 6): every {@link #PRESENT_ACTIVE_MIN} to {@link #PRESENT_ACTIVE_MAX}
 *     while the room is active, a message received or sent in the last
 *     {@link #ACTIVE_ROOM_WINDOW}, else every {@link #PRESENT_IDLE_MIN} to
 *     {@link #PRESENT_IDLE_MAX};</li>
 * <li>known in the room, an edition with a Time in the last 30 days (section 6.1): every
 *     {@link #KNOWN_INTERVAL} &plusmn; {@link #KNOWN_JITTER}; the first request within
 *     {@link #FIRST_KNOWN_POLL_SPREAD} after the member list arrives;</li>
 * <li>the others: every {@link #OTHER_INTERVAL} &plusmn; {@link #OTHER_JITTER}, the first one at
 *     a random phase within {@link #OTHER_INTERVAL}.</li>
 * </ul>
 * A request finds the next edition, which is requested again at once: the reader catches up
 * with all the editions it missed. Otherwise, the next request waits for the interval. The first
 * request of a member never read in a room is a {@link LatestEditionLookup}. A member which is
 * not present is also looked up again, from its next edition, once per {@link #LOOKUP_REFRESH}:
 * if that edition is lost, the date hints still find its later ones.
 *
 * <h3>Threads</h3>
 * Every change of the state happens in a job of the {@link EngineExecutor}; the callbacks of
 * the transport and of WoT only queue jobs. The methods which change something queue a job too,
 * and may be called from any thread. {@link #presentMembers(RoomName)} and
 * {@link #recentArrivals(RoomName)} must be called on the executor's thread, as the publishing
 * side does. {@link #getRoomState(RoomName)} may be called from any thread.
 *
 * <h3>Anonymity</h3>
 * Reading publishes nothing. The polls of the members not present start at random phases, and
 * all the delays are random. A message sent by the user makes the room active, but does not
 * move the polls already scheduled: the faster rate only starts with the next ones, so that the
 * requests do not follow the user's own action. A message received makes the polls of the
 * present members faster at once: every node of the room receives it at about the same time.
 */
public final class RoomReader {

	public static final long PRESENT_ACTIVE_MIN = TimeUnit.SECONDS.toMillis(20);
	public static final long PRESENT_ACTIVE_MAX = TimeUnit.SECONDS.toMillis(30);
	public static final long PRESENT_IDLE_MIN = TimeUnit.MINUTES.toMillis(1);
	public static final long PRESENT_IDLE_MAX = TimeUnit.MINUTES.toMillis(2);
	public static final long KNOWN_INTERVAL = TimeUnit.MINUTES.toMillis(10);
	public static final long KNOWN_JITTER = TimeUnit.MINUTES.toMillis(1);
	public static final long OTHER_INTERVAL = TimeUnit.MINUTES.toMillis(60);
	public static final long OTHER_JITTER = TimeUnit.MINUTES.toMillis(6);

	/** The first requests of the members known in a room are spread over this delay, so that
	 *  joining a room or starting does not send them all at the same moment. */
	public static final long FIRST_KNOWN_POLL_SPREAD = TimeUnit.MINUTES.toMillis(1);

	/** A room is active while a message was received or sent in it within this delay. */
	public static final long ACTIVE_ROOM_WINDOW = TimeUnit.MINUTES.toMillis(5);

	/** A member without a new edition for this long is no longer present (section 6). */
	public static final long MEMBER_EXPIRY = StateStore.MEMBER_EXPIRY;

	/** An edition or a message whose Time is older than this at its reception is old: it does
	 *  not make its author present, nor is the message shown (section 6, "Old editions"). */
	public static final long MAX_AGE = TimeUnit.MINUTES.toMillis(25);

	/** How often the list of members is asked to WoT. The members which are not present are
	 *  polled every 10 to 60 min, so a fresher list would not be read sooner. */
	public static final long MEMBER_LIST_REFRESH = TimeUnit.MINUTES.toMillis(15);

	/** How soon the list of members is asked again after WoT failed to give it. */
	public static final long MEMBER_LIST_RETRY = TimeUnit.MINUTES.toMillis(2);

	/** A lookup which did not end by then is stopped. */
	public static final long LOOKUP_TIMEOUT = TimeUnit.MINUTES.toMillis(5);

	/** A member which is not present is looked up again after this delay, see the class. */
	public static final long LOOKUP_REFRESH = TimeUnit.DAYS.toMillis(1);

	/** A {@code Seen} entry requests a member at once, but at most once per this delay
	 *  (section 6.1): every edition of every member present repeats the list. */
	public static final long SEEN_MIN_GAP = TimeUnit.SECONDS.toMillis(20);

	/** An ID of a {@code Seen} entry which WoT does not accept, or does not know, is not asked
	 *  again before this delay. */
	public static final long SEEN_REJECTED_RETRY = TimeUnit.HOURS.toMillis(1);

	/** An ID of a {@code Seen} entry is asked again after this delay if WoT failed. */
	public static final long SEEN_FAILED_RETRY = TimeUnit.MINUTES.toMillis(5);

	/** How often the members known for more than 30 days are removed from the store. */
	public static final long PRUNE_INTERVAL = TimeUnit.DAYS.toMillis(1);

	/** How many messages are kept per room, for {@link #getRoomState(RoomName)}. */
	public static final int MAX_KEPT_MESSAGES = 200;

	/** At most this many IDs are returned by {@link #recentArrivals(RoomName)}. */
	public static final int MAX_RECENT_ARRIVALS = Edition.MAX_SEEN;

	/** After this many failures in a row which may be transient, the problem
	 *  {@link ReaderListener.Problem#NETWORK_UNREACHABLE} starts. */
	public static final int NETWORK_FAILURE_THRESHOLD = 20;

	private static final long NONE = ReaderMember.NONE;

	private final EngineExecutor executor;
	private final EditionFetcher fetcher;
	private final LatestEditionLookup lookup;
	private final MemberDirectory directory;
	private final StateStore store;
	private final Random random;
	private final ReaderListener listener;

	/** Set by {@link #terminate()}, on any thread: the jobs then do nothing. */
	private volatile boolean terminated = false;

	private boolean started = false;

	/** The view identity whose members are read, or null. */
	private String viewIdentity;

	/** Grows at each change of view identity: a reply of WoT for an older one is dropped. */
	private int generation = 0;

	/** The identities accepted by the view identity, by ID. */
	private final Map<String, Accepted> accepted = new HashMap<String, Accepted>();

	private final Map<RoomName, ReaderRoom> rooms = new TreeMap<RoomName, ReaderRoom>();

	/** The IDs of {@code Seen} entries asked to WoT, with the rooms where they were seen. */
	private final Map<String, Set<RoomName>> seenRequests = new HashMap<String, Set<RoomName>>();

	/** The IDs of {@code Seen} entries not to ask WoT again before the given time. */
	private final Map<String, Long> seenRetryTimes = new HashMap<String, Long>();

	private Cancellable memberListTimer;
	private Cancellable flushTimer;
	private Cancellable pruneTimer;

	private boolean wotProblem = false;
	private boolean networkProblem = false;
	private int transientFailures = 0;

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
		this.executor = Objects.requireNonNull(executor);
		this.fetcher = Objects.requireNonNull(fetcher);
		this.lookup = Objects.requireNonNull(lookup);
		this.directory = Objects.requireNonNull(directory);
		this.store = Objects.requireNonNull(store);
		this.random = Objects.requireNonNull(random);
		this.listener = Objects.requireNonNull(listener);
	}

	// Entry points ---------------------------------------------------------------------------

	/**
	 * Starts reading the rooms of {@link StateStore#getRooms()} with the view identity of the
	 * store, at once. Prunes the known members of the store now and every
	 * {@link #PRUNE_INTERVAL}, and flushes them every {@link StateStore#MEMBERS_FLUSH_INTERVAL}.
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
	 * Cancels every request and timer, and stops calling the listener. Any thread. Called on
	 * the executor's thread, it cancels them before it returns; else a job does, and the
	 * listener is not called once the job which may run now ends.
	 *
	 * The reader owns neither the transport, nor the executor, nor the store. The plugin
	 * terminates them after it: {@code reader.terminate()}, then the transport's
	 * {@code terminate()}, which cancels the requests too if the job could not run, then
	 * {@link EngineExecutor#shutdown()}, which drops the timers, then {@link StateStore#close()},
	 * which writes the known members.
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
	 * reading restarts from nothing with the trust view of the new one: every member present is
	 * left with {@link ReaderListener.Departure#NOT_ACCEPTED}, the topics are cleared, and the
	 * messages kept are dropped. Any thread. The reader also notices a change at its next
	 * refresh of the member list.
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
				if(state != null)
					state.lastActivity = now();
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
	 * what the node publishes. Empty if the user is not in the room. Executor's thread only.
	 */
	public List<String> presentMembers(RoomName room) {
		checkEngineThread();
		ReaderRoom state = rooms.get(room);
		if(state == null)
			return Collections.emptyList();
		List<String> ids = new ArrayList<String>();
		for(ReaderMember member : state.presentMembers())
			ids.add(member.id);
		return ids;
	}

	/**
	 * The latest arrivals in a room, for the {@code Seen} entries of the next edition (section
	 * 6.1): the first {@link #MAX_RECENT_ARRIVALS} of {@link #presentMembers(RoomName)}, the
	 * latest arrival first. The publishing side lists them first, then the others in turn.
	 * Executor's thread only.
	 */
	public List<String> recentArrivals(RoomName room) {
		List<String> present = presentMembers(room);
		return present.size() <= MAX_RECENT_ARRIVALS ? present
			: new ArrayList<String>(present.subList(0, MAX_RECENT_ARRIVALS));
	}

	/**
	 * The state of a room, read by a job of the executor: it is exact with respect to the
	 * events of the listener, which are told before or after it, never during it. Any thread;
	 * on the executor's thread, the future is complete when this returns. A caller on another
	 * thread should wait with a timeout: the future never completes once the executor is shut
	 * down.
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
		List<String> present = new ArrayList<String>();
		for(ReaderMember member : room.presentMembers())
			present.add(member.id);
		return new ReadRoomState(room.name, present, messages, chooseTopic(room),
			isActive(room));
	}

	// Members and rooms ----------------------------------------------------------------------

	private void addRoom(RoomName name) {
		ReaderRoom room = new ReaderRoom(name);
		rooms.put(name, room);
		for(Accepted identity : accepted.values())
			addMember(room, identity.identity.getID());
	}

	/** Starts reading a member in a room, with a first poll as the class says. */
	private ReaderMember addMember(ReaderRoom room, String id) {
		ReaderMember member = room.members.get(id);
		if(member != null)
			return member;
		member = new ReaderMember(id);
		KnownMember known = store.getKnownMember(room.name.toString(), id);
		if(known != null) {
			member.nextEdition = known.getLastEdition() + 1;
			member.lastActive = known.getLastReceivedTime();
			member.lastLookupTime = now();
		}
		room.members.put(id, member);
		long delay = isKnown(member) ? randomDelay(0, FIRST_KNOWN_POLL_SPREAD)
			: randomDelay(0, OTHER_INTERVAL);
		schedulePoll(room, member, delay);
		return member;
	}

	private void removeMember(ReaderRoom room, ReaderMember member,
			ReaderListener.Departure departure) {
		room.members.remove(member.id);
		member.removed = true;
		member.cancelAll();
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

	private void requestMemberList() {
		cancel(memberListTimer);
		memberListTimer = null;
		String view = store.getViewIdentity();
		if(!Objects.equals(view, viewIdentity))
			resetView(view);
		if(view == null)
			return; // viewIdentityChanged() will start.
		final int requestGeneration = generation;
		final long requestTime = now();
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

	private void onMemberList(long requestTime, List<Identity> list, Throwable failure) {
		if(failure != null) {
			Throwable cause = unwrap(failure);
			if(cause instanceof WoTException
					&& ((WoTException)cause).getKind() == WoTException.Kind.TERMINATED)
				return;
			Logger.warning(this, "Cannot get the members from WoT: " + cause);
			if(!wotProblem) {
				wotProblem = true;
				notifyProblemStarted(ReaderListener.Problem.WOT_UNAVAILABLE, cause.toString());
			}
			scheduleMemberList(MEMBER_LIST_RETRY);
			return;
		}
		if(wotProblem) {
			wotProblem = false;
			notifyProblemEnded(ReaderListener.Problem.WOT_UNAVAILABLE);
		}
		Set<String> listed = new HashSet<String>();
		for(Identity identity : list) {
			if(!isAcceptable(identity))
				continue;
			listed.add(identity.getID());
			accept(identity, requestTime);
		}
		// Those which WoT accepted through a Seen entry since the request stay.
		Iterator<Map.Entry<String, Accepted>> entries = accepted.entrySet().iterator();
		List<String> rejected = new ArrayList<String>();
		while(entries.hasNext()) {
			Map.Entry<String, Accepted> entry = entries.next();
			if(!listed.contains(entry.getKey()) && entry.getValue().confirmedTime < requestTime) {
				entries.remove();
				rejected.add(entry.getKey());
			}
		}
		for(String id : rejected) {
			for(ReaderRoom room : rooms.values()) {
				ReaderMember member = room.members.get(id);
				if(member != null)
					removeMember(room, member, ReaderListener.Departure.NOT_ACCEPTED);
			}
		}
		Iterator<Long> retryTimes = seenRetryTimes.values().iterator();
		while(retryTimes.hasNext()) {
			if(retryTimes.next() <= now())
				retryTimes.remove();
		}
		scheduleMemberList(MEMBER_LIST_REFRESH);
	}

	private boolean isAcceptable(Identity identity) {
		return identity.isAcceptedMember() && !identity.getID().equals(viewIdentity)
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

	/** Drops everything read with the previous view identity. */
	private void resetView(String view) {
		generation++;
		viewIdentity = view;
		accepted.clear();
		seenRequests.clear();
		seenRetryTimes.clear();
		for(ReaderRoom room : rooms.values()) {
			for(ReaderMember member : new ArrayList<ReaderMember>(room.members.values()))
				removeMember(room, member, ReaderListener.Departure.NOT_ACCEPTED);
			room.messages.clear();
			room.topics.clear();
			updateTopic(room);
			room.lastActivity = NONE;
		}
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
		member.pollDue = now() + delay;
		member.pollTimer = later(new Runnable() {
			@Override public void run() {
				member.pollTimer = null;
				if(!member.removed && member.request == null)
					startRequest(room, member);
			}

			@Override public String toString() {
				return "Poll " + member.id + " in #" + room.name;
			}
		}, delay);
	}

	/** The delay until the next poll of a member, after a request which found nothing new. */
	private long pollInterval(ReaderRoom room, ReaderMember member) {
		if(member.present) {
			return isActive(room) ? randomDelay(PRESENT_ACTIVE_MIN, PRESENT_ACTIVE_MAX)
				: randomDelay(PRESENT_IDLE_MIN, PRESENT_IDLE_MAX);
		}
		if(isKnown(member))
			return randomDelay(KNOWN_INTERVAL - KNOWN_JITTER, KNOWN_INTERVAL + KNOWN_JITTER);
		return randomDelay(OTHER_INTERVAL - OTHER_JITTER, OTHER_INTERVAL + OTHER_JITTER);
	}

	/** Starts the next request of a member: a lookup or a fetch, see the class. */
	private void startRequest(final ReaderRoom room, final ReaderMember member) {
		member.cancelPoll();
		member.cancelRequest();
		Accepted identity = accepted.get(member.id);
		if(identity == null)
			return;
		FreenetURI uri = identity.identity.getRequestURI();
		String roomName = room.name.toString();
		final Object token = new Object();
		member.requestToken = token;
		member.lastRequestStart = now();
		boolean refresh = !member.present && member.lastLookupTime != NONE
			&& now() - member.lastLookupTime >= LOOKUP_REFRESH;
		try {
			if(member.nextEdition < 0 || refresh) {
				member.request = lookup.lookUp(uri, roomName, Math.max(0, member.nextEdition),
					LOOKUP_TIMEOUT, new LookupCallback(room, member, token));
			} else {
				member.request = fetcher.fetch(uri, roomName, member.nextEdition,
					new FetchCallback(room, member, token));
			}
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot request " + member.id + " in #" + room.name, e);
			member.request = null;
			member.requestToken = null;
			schedulePoll(room, member, pollInterval(room, member));
		}
	}

	/** Runs a job for the result of a request, unless the request was replaced or dropped. */
	private void onResult(final ReaderMember member, final Object token, final Runnable job) {
		post(new Runnable() {
			@Override public void run() {
				if(member.removed || member.requestToken != token)
					return;
				member.request = null;
				member.requestToken = null;
				job.run();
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

		FetchCallback(ReaderRoom room, ReaderMember member, Object token) {
			this.room = room;
			this.member = member;
			this.token = token;
		}

		@Override public void onFetched(final long edition, final byte[] data) {
			onResult(member, token, () -> onEditionFetched(room, member, edition, data));
		}

		@Override public void onNotFound(final long edition) {
			onResult(member, token, () -> {
				networkAnswered();
				if(member.skipTo > edition) {
					// The lookup found a later edition: this one is lost.
					member.nextEdition = member.skipTo;
					member.skipTo = -1;
					startRequest(room, member);
				} else
					schedulePoll(room, member, pollInterval(room, member));
			});
		}

		@Override public void onFailed(final long edition, final TransportFailure failure) {
			onResult(member, token, () -> {
				if(failure.isTransient()) {
					networkFailed(failure);
				} else {
					// Invalid or too large: the edition is dropped (section 6). Not requested at
					// once, in case every edition fails so.
					networkAnswered();
					Logger.normal(RoomReader.this, "Dropped edition " + edition + " of "
						+ member.id + " in #" + room.name + ": " + failure);
					member.nextEdition = Math.max(member.nextEdition, edition + 1);
				}
				schedulePoll(room, member, pollInterval(room, member));
			});
		}
	}

	private final class LookupCallback implements LatestEditionLookup.Callback {
		private final ReaderRoom room;
		private final ReaderMember member;
		private final Object token;

		LookupCallback(ReaderRoom room, ReaderMember member, Object token) {
			this.room = room;
			this.member = member;
			this.token = token;
		}

		@Override public void onFound(final long latestEdition) {
			onResult(member, token, () -> {
				networkAnswered();
				found(latestEdition);
			});
		}

		@Override public void onNoneFound() {
			onResult(member, token, () -> {
				networkAnswered();
				member.lastLookupTime = now();
				if(member.nextEdition < 0)
					member.nextEdition = 0;
				schedulePoll(room, member, pollInterval(room, member));
			});
		}

		@Override public void onFailed(final TransportFailure failure) {
			onResult(member, token, () -> {
				if(failure.isTransient())
					networkFailed(failure);
				else
					Logger.normal(RoomReader.this, "Lookup of " + member.id + " in #" + room.name
						+ " failed: " + failure);
				schedulePoll(room, member, pollInterval(room, member));
			});
		}

		@Override public void onTimedOut(final long latestFoundEdition) {
			onResult(member, token, () -> {
				if(latestFoundEdition >= 0)
					found(latestFoundEdition);
				else
					schedulePoll(room, member, pollInterval(room, member));
			});
		}

		/** Requests the edition found, or the editions before it which the node did not read
		 *  yet: section 4.3, "Gaps". */
		private void found(long latestEdition) {
			member.lastLookupTime = now();
			if(member.nextEdition < 0 || latestEdition <= member.nextEdition)
				member.nextEdition = Math.max(member.nextEdition, latestEdition);
			else
				member.skipTo = latestEdition;
			startRequest(room, member);
		}
	}

	// Editions -------------------------------------------------------------------------------

	private void onEditionFetched(ReaderRoom room, ReaderMember member, long number,
			byte[] data) {
		networkAnswered();
		member.nextEdition = Math.max(member.nextEdition, number + 1);
		if(member.skipTo >= 0 && member.skipTo < member.nextEdition)
			member.skipTo = -1;
		long now = now();
		long nowSeconds = TimeUnit.MILLISECONDS.toSeconds(now);
		Edition edition;
		try {
			edition = EditionDecoder.decode(data, room.name, nowSeconds);
		} catch(InvalidEditionException e) {
			Logger.normal(this, "Dropped edition " + number + " of " + member.id + " in #"
				+ room.name + ": " + e.getMessage());
			startRequest(room, member);
			return;
		}
		long oldest = nowSeconds - TimeUnit.MILLISECONDS.toSeconds(MAX_AGE);
		boolean current = edition.getTime() >= oldest;
		recordEdition(room, member, number, edition, now);

		if(current && edition.getPresence() == Presence.HERE)
			markPresent(room, member, now);
		if(edition.getTopic() != null)
			receiveTopic(room, member, edition);
		receiveMessages(room, member, edition, oldest, now);
		if(edition.getPresence() == Presence.LEAVING && member.present) {
			member.present = false;
			member.cancelExpiry();
			notifyLeft(room, member, ReaderListener.Departure.LEAVING);
		}
		if(current) {
			for(String seen : edition.getSeen())
				onSeen(room, seen);
		}
		if(!member.removed)
			startRequest(room, member);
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

	private void markPresent(final ReaderRoom room, final ReaderMember member, long now) {
		member.presentUntil = now + MEMBER_EXPIRY;
		scheduleExpiry(room, member, MEMBER_EXPIRY);
		if(!member.present) {
			member.present = true;
			member.arrivalTime = now;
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
				// The delay may be longer than it says if the computer slept: compare times.
				if(now() < member.presentUntil) {
					scheduleExpiry(room, member, member.presentUntil - now());
					return;
				}
				member.present = false;
				notifyLeft(room, member, ReaderListener.Departure.EXPIRED);
			}

			@Override public String toString() {
				return "Expiry of " + member.id + " in #" + room.name;
			}
		}, delay);
	}

	/**
	 * Keeps the latest topic of a member. A topic repeated by its later editions keeps the
	 * order of its first reception (section 6).
	 */
	private void receiveTopic(ReaderRoom room, ReaderMember member, Edition edition) {
		IncomingTopic previous = room.topics.get(member.id);
		if(previous != null && (edition.getTopic().getTime() < previous.getTime()
				|| edition.getTopic().equals(previous.getTopic())))
			return;
		room.topics.put(member.id, new IncomingTopic(room.name, member.id, edition.getTopic(),
			nextSequence++));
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

	/** Shows the new messages, which are neither repeated nor old (section 6). */
	private void receiveMessages(ReaderRoom room, ReaderMember member, Edition edition,
			long oldest, long now) {
		boolean ignored = store.isIgnored(member.id);
		for(Message message : edition.getMessages()) {
			if(message.getNumber() <= member.highestNumber)
				continue; // Repeated (section 4.3), or a number which went back.
			member.highestNumber = message.getNumber();
			if(message.getTime() < oldest)
				continue;
			boolean wasActive = isActive(room);
			room.lastActivity = now;
			if(!wasActive)
				speedUp(room);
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
					&& member.pollDue > now() + PRESENT_ACTIVE_MAX)
				schedulePoll(room, member, randomDelay(PRESENT_ACTIVE_MIN, PRESENT_ACTIVE_MAX));
		}
	}

	/** A {@code Seen} entry of a current edition: section 6.1, "Members seen by the others". */
	private void onSeen(ReaderRoom room, String id) {
		if(id.equals(viewIdentity))
			return;
		ReaderMember member = room.members.get(id);
		if(member != null) {
			accelerate(room, member);
			return;
		}
		Set<RoomName> waiting = seenRequests.get(id);
		if(waiting != null) {
			waiting.add(room.name);
			return;
		}
		Long retryTime = seenRetryTimes.get(id);
		if(retryTime != null && now() < retryTime)
			return;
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
			seenRetryTimes.put(id, now() + (unknown ? SEEN_REJECTED_RETRY : SEEN_FAILED_RETRY));
			return;
		}
		if(!id.equals(identity.getID()) || !isAcceptable(identity)) {
			seenRetryTimes.put(id, now() + SEEN_REJECTED_RETRY);
			return;
		}
		accept(identity, now());
		for(RoomName name : waiting) {
			ReaderRoom room = rooms.get(name);
			ReaderMember member = room == null ? null : room.members.get(id);
			if(member != null)
				accelerate(room, member);
		}
	}

	/** Requests the next edition of a member which is not present at once, unless it was
	 *  requested in the last {@link #SEEN_MIN_GAP}. */
	private void accelerate(ReaderRoom room, ReaderMember member) {
		if(member.present || member.request != null)
			return;
		if(member.lastRequestStart != NONE && now() - member.lastRequestStart < SEEN_MIN_GAP)
			return;
		startRequest(room, member);
	}

	// Store ----------------------------------------------------------------------------------

	private void flush() {
		try {
			store.flushMembers();
		} catch(IOException e) {
			Logger.error(this, "Cannot write the known members", e);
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
		if(!networkProblem && transientFailures >= NETWORK_FAILURE_THRESHOLD) {
			networkProblem = true;
			notifyProblemStarted(ReaderListener.Problem.NETWORK_UNREACHABLE,
				failure.getDescription());
		}
	}

	private void networkAnswered() {
		transientFailures = 0;
		if(networkProblem) {
			networkProblem = false;
			notifyProblemEnded(ReaderListener.Problem.NETWORK_UNREACHABLE);
		}
	}

	// Listener -------------------------------------------------------------------------------

	private void notifyJoined(ReaderRoom room, ReaderMember member) {
		try {
			listener.memberJoined(room.name, member.id);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyLeft(ReaderRoom room, ReaderMember member,
			ReaderListener.Departure departure) {
		member.cancelExpiry();
		try {
			listener.memberLeft(room.name, member.id, departure);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyMessage(IncomingMessage message) {
		try {
			listener.messageReceived(message);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyTopic(ReaderRoom room, IncomingTopic topic) {
		try {
			listener.topicChanged(room.name, topic);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyProblemStarted(ReaderListener.Problem problem, String detail) {
		try {
			listener.problemStarted(problem, detail);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	private void notifyProblemEnded(ReaderListener.Problem problem) {
		try {
			listener.problemEnded(problem);
		} catch(RuntimeException e) {
			Logger.error(this, "The listener failed", e);
		}
	}

	// Helpers --------------------------------------------------------------------------------

	private boolean isActive(ReaderRoom room) {
		return room.lastActivity != NONE && now() - room.lastActivity < ACTIVE_ROOM_WINDOW;
	}

	private boolean isKnown(ReaderMember member) {
		return member.lastActive != NONE
			&& now() - member.lastActive <= StateStore.KNOWN_MEMBER_RETENTION;
	}

	/** A delay from min to max inclusive, both at most a few hours. */
	private long randomDelay(long min, long max) {
		return min + random.nextInt((int)(max - min) + 1);
	}

	private long now() {
		return executor.currentTimeMillis();
	}

	private void checkEngineThread() {
		if(!executor.isEngineThread())
			throw new IllegalStateException("Not on the thread of the engine");
	}

	/** Queues a job which does nothing once the reader is terminated. */
	private void post(final Runnable job) {
		executor.execute(guard(job));
	}

	private Cancellable later(Runnable job, long delay) {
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
}
