/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import freenet.support.Logger;
import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.engine.IncomingMessage;
import plugins.Freechat.engine.IncomingTopic;
import plugins.Freechat.engine.MemberDirectory;
import plugins.Freechat.engine.OutgoingMessage;
import plugins.Freechat.engine.Publisher;
import plugins.Freechat.engine.PublisherListener;
import plugins.Freechat.engine.ReadRoomState;
import plugins.Freechat.engine.ReaderListener;
import plugins.Freechat.engine.RoomReader;
import plugins.Freechat.engine.SeenSource;
import plugins.Freechat.protocol.IdentityIds;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.TextRules;
import plugins.Freechat.store.OwnTopic;
import plugins.Freechat.store.PendingSwitch;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.EditionInserter;
import plugins.Freechat.transport.LatestEditionLookup;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.OwnIdentity;
import plugins.Freechat.wot.WoTException;

/**
 * The {@link ChatService} of a node: it owns the room engine, a {@link RoomReader} and a
 * {@link Publisher}, wires them together, and turns what they tell into what the user
 * interfaces show.
 *
 * <h2>Threads</h2>
 * Every method of the service queues a job on the {@link EngineExecutor}, even when called from
 * a listener. The state is touched only by these jobs, which also give each event its seq at the
 * moment its change happens, and take the snapshots. The events and the completions of the
 * futures are handed, in that order, to the event executor, a single thread of its own which
 * is not the engine's: a future thus completes after the events which its call caused. What a
 * listener throws is logged and ignored.
 *
 * <h2>Identities</h2>
 * The store names the view identity, whose trust view the rooms are read with. At
 * {@link #start()}, if it names none, the publisher starts at once without identity, so that
 * its random delay at startup runs from the start of the node (doc/protocol.md section 7.1),
 * and the first choice of the user publishes at once, as
 * {@link StateStore#switchIdentity(String, Random)} allows when no identity was in use. If it
 * names one, the engine asks WoT for its keys, and starts the publisher once it has them, or
 * once the user chose an identity again. Until then the service is not ready: the rooms of the
 * store are read, but the calls which need the publisher fail with NOT_READY. The status shows
 * that only through its problems, if WoT fails or does not know the identity: it names the view
 * identity as the one which publishes, since ChatStatus allows no other value outside a
 * switch, while it does not publish yet. A choice made meanwhile follows the rules of a switch
 * all the same, see {@link StateStore#switchIdentity(String, Random)}.
 *
 * Every own identity which WoT lists is given to the publisher, and left out of the
 * {@code Seen} entries and of the members shown, whenever WoT lists them: when the reader asks,
 * at the start and at each choice.
 *
 * <h2>Members</h2>
 * A member is shown with its nickname, from the lists which the reader asks WoT for anyway, or
 * from requests of single identities, bounded, see {@link Nicknames}, and with a name to show
 * from {@link DisplayNames}, which keeps every member shown during the session.
 *
 * <h2>Messages</h2>
 * Every message gets an ID from one counter, which grows in the order the engine learns of the
 * messages: those received when the reader tells them, the user's when the publisher queues
 * them. {@link #getRoomView(RoomName)} merges the messages which the reader keeps with the last
 * {@link #MAX_OWN_MESSAGES} of the user's in {@link ChatMessage#DISPLAY_ORDER}.
 *
 * <h2>Memory</h2>
 * Most of the state is bounded: the reader's, the user's last messages per room, the IDs of the
 * messages received, and {@link Nicknames}. What grows during a session, by design: the names
 * of every member shown (the ID part of a name never gets shorter, so {@link DisplayNames}
 * forgets no one) with its {@link ChatMember}, and the own identities which WoT listed. A few
 * hundred bytes per member, for the members shown in the joined rooms and asked for.
 *
 * <h2>Termination</h2>
 * See {@link #terminate(Runnable)}: the engine owns the executor and the store which it was
 * given, and stops them in the order which the reader and the publisher require.
 */
public final class ChatEngine implements ChatService {

	/** How many of the user's own messages are kept per room for the views. */
	public static final int MAX_OWN_MESSAGES = RoomView.MAX_MESSAGES;

	/** How soon WoT is asked again for the keys of the view identity, at startup, after it
	 *  failed to give them. */
	public static final long VIEW_RETRY = TimeUnit.SECONDS.toMillis(30);

	/** How soon WoT is asked again when it does not know the view identity. */
	public static final long VIEW_UNKNOWN_RETRY = TimeUnit.MINUTES.toMillis(10);

	/** How often the status is checked while a switch is pending: the publisher completes it
	 *  without an event, and its time moves when an insert of the previous identity ends. */
	public static final long SWITCH_WATCH_INTERVAL = Publisher.SWITCH_CHECK_INTERVAL;

	private final EngineExecutor executor;
	private final Executor events;
	private final StateStore store;
	private final ChatDirectory directory;
	private final Random random;
	private final RoomReader reader;
	private final Publisher publisher;
	private final Nicknames nicknames;
	private final long session;

	private final List<ChatListener> listeners = new CopyOnWriteArrayList<ChatListener>();

	/** The futures of the service which are not complete yet: failed at termination. */
	private final Set<CompletableFuture<?>> pending =
		Collections.newSetFromMap(new ConcurrentHashMap<CompletableFuture<?>, Boolean>());

	private final AtomicBoolean started = new AtomicBoolean(false);
	private final AtomicBoolean terminating = new AtomicBoolean(false);
	private volatile boolean terminated = false;

	/** The Scores of the members from the view identity, by ID, as WoT last gave them. Written
	 *  on the engine's thread, read from any. */
	private final Map<String, Integer> scores = new ConcurrentHashMap<String, Integer>();

	// Engine's thread only ---------------------------------------------------------------------

	/** The seq of the last event, 0 before the first. */
	private long lastSeq = 0;

	/** Set once serviceStopping was given: no event follows. */
	private boolean eventsClosed = false;

	/** While set, the events wait in {@link #deferred}: a join or part tells roomJoined or
	 *  roomLeft before what the publisher told during the call. */
	private boolean deferring = false;
	private final List<Event> deferred = new ArrayList<Event>();

	/** While set, no statusChanged is given: a switch starts. */
	private boolean statusHeld = false;

	private boolean publisherStarted = false;

	/** Every own identity of the node which WoT listed, and the ones the store named. */
	private final Set<String> ownIdentities = new HashSet<String>();

	private final DisplayNames displayNames = new DisplayNames();

	/** Every member shown, as last told to the listeners, by ID. */
	private final Map<String, ChatMember> displayed = new HashMap<String, ChatMember>();

	private long nextMessageID = 0;

	private final Map<RoomName, RoomData> rooms = new TreeMap<RoomName, RoomData>();

	/** The user's messages which are neither published nor failed yet. Identity keys: an
	 *  OutgoingMessage does not override equals(). */
	private final Map<OutgoingMessage, ChatMessage> outgoing =
		new HashMap<OutgoingMessage, ChatMessage>();

	private final Set<ChatStatus.Problem> readerProblems =
		EnumSet.noneOf(ChatStatus.Problem.class);
	private final Set<ChatStatus.Problem> engineProblems =
		EnumSet.noneOf(ChatStatus.Problem.class);

	/** The status as last told, null before the start: only its identities, switch and
	 *  problems are compared. */
	private ChatStatus lastStatus;

	/** The failures in a row of the request of the view identity's keys at startup. */
	private int viewFailures = 0;
	private Cancellable viewTimer;
	private Cancellable switchTimer;

	/** What the engine keeps of a joined room besides what the reader keeps. */
	private static final class RoomData {
		/** Whether the reader handled the join of this membership of the room: its events
		 *  before that belong to the previous one, if the user left and rejoined. */
		boolean readerCurrent;
		/** The messages received which the reader may still keep, with their IDs. Identity
		 *  keys: an IncomingMessage does not override equals(). */
		final Map<IncomingMessage, ChatMessage> received =
			new HashMap<IncomingMessage, ChatMessage>();
		/** The last messages of the user, in the order of their IDs. */
		final List<ChatMessage> own = new ArrayList<ChatMessage>();
		/** The topic of the other members, as the reader last told it. */
		IncomingTopic readerTopic;
		/** The topic which the user set, with the identity which set it, or null: the store
		 *  keeps it too once the publisher writes it there. */
		String ownTopicIdentity;
		OwnTopic ownTopic;
		/** The topic as last told to the listeners. */
		ChatTopic shownTopic;
	}

	/** An event for the listeners. */
	private interface Event {
		void give(ChatListener listener, long seq);
	}

	/** A job of the service, which completes its reply. */
	private interface Operation<T> {
		void run(Reply<T> reply) throws ChatException, IOException;
	}

	/**
	 * The future of a call. Completed on the engine's thread, it is handed to the event
	 * executor after the events which the call caused, the status first.
	 */
	private final class Reply<T> {
		final CompletableFuture<T> future = new CompletableFuture<T>();

		void complete(final T value) {
			beforeReply();
			dispatch(new Runnable() {
				@Override public void run() {
					future.complete(value);
				}
			}, true);
		}

		void fail(final Throwable failure) {
			beforeReply();
			dispatch(new Runnable() {
				@Override public void run() {
					future.completeExceptionally(failure);
				}
			}, true);
		}

		private void beforeReply() {
			if(executor.isEngineThread() && !terminated)
				refreshStatus();
		}
	}

	/**
	 * @param executor The engine's thread: a {@link plugins.Freechat.engine.SingleThreadExecutor}
	 *     in a running node.
	 * @param events Runs the events and the completions of the futures, one at a time, in the
	 *     order given, on a thread which is not the engine's: a single thread of its own, named
	 *     "Freechat events", in a running node. The plugin shuts it down after
	 *     {@link #terminate(Runnable)}.
	 * @param inserter, fetcher, lookup The transport, see
	 *     {@link plugins.Freechat.transport.FredTransport}.
	 * @param random The source of every random delay and of the session: a
	 *     {@link java.security.SecureRandom} in a running node, since the delays hide the
	 *     schedule of the user (protocol, section 7).
	 */
	public ChatEngine(EngineExecutor executor, Executor events, StateStore store,
			EditionInserter inserter, EditionFetcher fetcher, LatestEditionLookup lookup,
			ChatDirectory directory, Random random) {
		this.executor = Objects.requireNonNull(executor);
		this.events = Objects.requireNonNull(events);
		this.store = Objects.requireNonNull(store);
		this.directory = Objects.requireNonNull(directory);
		this.random = Objects.requireNonNull(random);
		Objects.requireNonNull(inserter);
		Objects.requireNonNull(fetcher);
		Objects.requireNonNull(lookup);
		session = random.nextLong();
		nicknames = new Nicknames(executor, new Nicknames.Requester() {
			@Override public boolean canRequest() {
				return store.getViewIdentity() != null;
			}

			@Override public CompletableFuture<Identity> request(String identityID) {
				return directory.getIdentity(identityID, store.getViewIdentity());
			}
		}, new Nicknames.Learner() {
			@Override public void learned(String id, String nickname) {
				ChatMember shown = displayed.get(id);
				if(shown != null && !nickname.equals(shown.getNickname()))
					rename(id, nickname);
			}
		});
		reader = new RoomReader(executor, fetcher, lookup, new LearningDirectory(), store,
			random, new ReaderEvents());
		SeenSource seen = new SeenSource() {
			@Override public List<String> getPresentMembers(RoomName room) {
				List<String> ids = new ArrayList<String>();
				for(String id : reader.presentMembers(room)) {
					if(!ownIdentities.contains(id))
						ids.add(id);
				}
				return ids;
			}
		};
		publisher = new Publisher(executor, store, inserter, lookup, fetcher, seen,
			new PublisherEvents(), random);
	}

	// Life cycle -------------------------------------------------------------------------------

	/**
	 * Starts reading the rooms of the store, and publishing with the identity it names, see the
	 * class. Any thread; calls after the first one do nothing.
	 */
	public void start() {
		if(!started.compareAndSet(false, true))
			return;
		post("Start the chat engine", new Runnable() {
			@Override public void run() {
				for(String name : store.getRooms()) {
					try {
						RoomData data = new RoomData();
						data.readerCurrent = true; // The reader starts below.
						rooms.put(RoomName.parse(name), data);
					} catch(IllegalArgumentException e) {
						Logger.error(ChatEngine.this, "Invalid room in the store: " + name, e);
					}
				}
				String view = store.getViewIdentity();
				if(view != null)
					ownIdentities.add(view);
				PendingSwitch pendingSwitch = store.getPendingSwitch();
				if(pendingSwitch != null)
					ownIdentities.add(pendingSwitch.getPreviousIdentity());
				reader.start();
				lastStatus = status(0);
				if(view == null)
					startPublisher(null);
				else
					requestViewIdentity();
			}
		});
	}

	/**
	 * Stops Freechat for good, in this order:
	 * <ol>
	 * <li>in a job, which this waits for up to {@link EngineExecutor#SHUTDOWN_WAIT}: the
	 *     publisher and the reader are terminated, the listeners get serviceStopping, then the
	 *     futures not complete yet fail with {@link ChatException.Kind#TERMINATED};</li>
	 * <li>{@code stopTransport} runs: it terminates the transport and the client of WoT, so
	 *     that no callback queues a job any more;</li>
	 * <li>the executor is shut down;</li>
	 * <li>the store is closed.</li>
	 * </ol>
	 * The later calls fail with TERMINATED. To be called from the plugin's {@code terminate()},
	 * on any thread; the event executor is shut down after it, which lets it give what was
	 * queued. Calls after the first one do nothing.
	 */
	public void terminate(Runnable stopTransport) {
		if(!terminating.compareAndSet(false, true))
			return;
		terminated = true;
		final Runnable stop = new Runnable() {
			@Override public void run() {
				try {
					publisher.terminate();
				} catch(RuntimeException e) {
					Logger.error(ChatEngine.this, "Cannot terminate the publisher", e);
				}
				reader.terminate();
				nicknames.stop();
				cancel(viewTimer);
				cancel(switchTimer);
				viewTimer = switchTimer = null;
				deferring = false;
				deferred.clear();
				emit(new Event() {
					@Override public void give(ChatListener listener, long seq) {
						listener.serviceStopping(seq);
					}
				});
				eventsClosed = true;
				failPending();
			}

			@Override public String toString() {
				return "Terminate the chat engine";
			}
		};
		if(executor.isEngineThread()) {
			stop.run();
		} else {
			final CountDownLatch done = new CountDownLatch(1);
			executor.execute(new Runnable() {
				@Override public void run() {
					try {
						stop.run();
					} finally {
						done.countDown();
					}
				}

				@Override public String toString() {
					return stop.toString();
				}
			});
			await(done);
		}
		failPending(); // Those whose jobs never ran.
		try {
			stopTransport.run();
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot terminate the transport", e);
		}
		executor.shutdown();
		try {
			store.close();
		} catch(IOException e) {
			Logger.error(this, "Cannot write the state of Freechat", e);
		}
	}

	private void await(CountDownLatch done) {
		boolean interrupted = false;
		long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(
			EngineExecutor.SHUTDOWN_WAIT);
		while(true) {
			try {
				if(!done.await(end - System.nanoTime(), TimeUnit.NANOSECONDS))
					Logger.error(this, "The engine did not stop within "
						+ EngineExecutor.SHUTDOWN_WAIT + " ms");
				break;
			} catch(InterruptedException e) {
				interrupted = true; // Wait anyway: the state files are at stake.
			}
		}
		if(interrupted)
			Thread.currentThread().interrupt();
	}

	// The service ------------------------------------------------------------------------------

	@Override public CompletableFuture<ChatStatus> getStatus() {
		return submit("getStatus", new Operation<ChatStatus>() {
			@Override public void run(Reply<ChatStatus> reply) {
				refreshStatus();
				reply.complete(status(0));
			}
		});
	}

	@Override public CompletableFuture<List<ChatOwnIdentity>> getOwnIdentities() {
		return submit("getOwnIdentities", new Operation<List<ChatOwnIdentity>>() {
			@Override public void run(final Reply<List<ChatOwnIdentity>> reply) {
				askOwnIdentities(new OwnIdentitiesHandler() {
					@Override public void handle(List<OwnIdentity> list) {
						List<ChatOwnIdentity> result = new ArrayList<ChatOwnIdentity>();
						for(OwnIdentity identity : list) {
							result.add(new ChatOwnIdentity(member(identity.getID()),
								identity.hasFreechatContext()));
						}
						reply.complete(result);
					}
				}, reply);
			}
		});
	}

	@Override public CompletableFuture<Void> addFreechatContext(final String identityID) {
		if(!isValidID(identityID))
			return invalidID(identityID);
		return submit("addFreechatContext", new Operation<Void>() {
			@Override public void run(final Reply<Void> reply) {
				CompletableFuture<Void> answer;
				try {
					answer = directory.addFreechatContext(identityID);
				} catch(RuntimeException e) {
					answer = failedFuture(e);
				}
				answer.whenComplete((v, failure) -> post("Context added in WoT",
						new Runnable() {
					@Override public void run() {
						if(failure == null) {
							reply.complete(null);
							return;
						}
						Throwable cause = unwrap(failure);
						boolean unknown = cause instanceof WoTException
							&& ((WoTException) cause).getKind()
								== WoTException.Kind.UNKNOWN_OWN_IDENTITY;
						reply.fail(new ChatException(unknown
							? ChatException.Kind.UNKNOWN_IDENTITY
							: ChatException.Kind.WOT_UNAVAILABLE,
							"Cannot add the Freechat context: " + cause.getMessage(), cause));
					}
				}));
			}
		});
	}

	@Override public CompletableFuture<ChatStatus> setActiveIdentity(final String identityID) {
		if(!isValidID(identityID))
			return invalidID(identityID);
		return submit("setActiveIdentity", new Operation<ChatStatus>() {
			@Override public void run(final Reply<ChatStatus> reply) {
				askOwnIdentities(new OwnIdentitiesHandler() {
					@Override public void handle(List<OwnIdentity> list)
							throws ChatException, IOException {
						OwnIdentity chosen = null;
						for(OwnIdentity identity : list) {
							if(identity.getID().equals(identityID))
								chosen = identity;
						}
						if(chosen == null)
							throw new ChatException(ChatException.Kind.UNKNOWN_IDENTITY,
								"Not an own identity of the Web of Trust: " + identityID);
						if(!chosen.hasFreechatContext())
							throw new ChatException(ChatException.Kind.NO_FREECHAT_CONTEXT,
								"The identity lacks the Freechat context: " + identityID);
						choose(chosen);
						refreshStatus();
						reply.complete(status(0));
					}
				}, reply);
			}
		});
	}

	/** See the interface. Fails with NOT_READY too: the publisher keeps the rooms joined. */
	@Override public CompletableFuture<Void> join(final RoomName room) {
		Objects.requireNonNull(room);
		return submit("join", new Operation<Void>() {
			@Override public void run(Reply<Void> reply) throws ChatException, IOException {
				checkReady();
				boolean joined = false;
				boolean done = false;
				deferring = true;
				try {
					joined = publisher.join(room);
					done = true;
				} finally {
					deferring = false;
					if(!done)
						deferred.clear(); // Not told: no roomJoined or roomLeft precedes them.
				}
				if(joined) {
					final RoomData data = new RoomData();
					rooms.put(room, data);
					reader.roomJoined(room);
					// After the reader's job of the join: what it tells then is of this
					// membership.
					post("The reader joined " + room, new Runnable() {
						@Override public void run() {
							data.readerCurrent = true;
						}
					});
					emit(new Event() {
						@Override public void give(ChatListener listener, long seq) {
							listener.roomJoined(seq, room);
						}
					});
				}
				emitDeferred();
				reply.complete(null);
			}
		});
	}

	/** See the interface. Fails with NOT_READY too: only the publisher leaves rooms. */
	@Override public CompletableFuture<Void> part(final RoomName room) {
		Objects.requireNonNull(room);
		return submit("part", new Operation<Void>() {
			@Override public void run(Reply<Void> reply) throws ChatException, IOException {
				checkReady();
				boolean left = false;
				boolean done = false;
				deferring = true;
				try {
					left = publisher.part(room);
					done = true;
				} finally {
					deferring = false;
					if(!done)
						deferred.clear(); // Not told: no roomJoined or roomLeft precedes them.
				}
				if(left) {
					rooms.remove(room);
					reader.roomLeft(room);
					emit(new Event() {
						@Override public void give(ChatListener listener, long seq) {
							listener.roomLeft(seq, room);
						}
					});
				}
				emitDeferred();
				reply.complete(null);
			}
		});
	}

	/** See the interface: the publisher sanitizes and splits the text. */
	@Override public CompletableFuture<List<ChatMessage>> sendMessage(final RoomName room,
			final String text, final boolean action) {
		Objects.requireNonNull(room);
		Objects.requireNonNull(text);
		if(text.indexOf('\u0001') >= 0)
			return invalid("CTCP in the text: the interface decodes it");
		return submit("sendMessage", new Operation<List<ChatMessage>>() {
			@Override public void run(Reply<List<ChatMessage>> reply) throws ChatException {
				checkSendable(room);
				List<OutgoingMessage> queued = publisher.sendMessage(room, text, action);
				if(queued == null)
					throw refusal(room);
				List<ChatMessage> sent = new ArrayList<ChatMessage>();
				for(OutgoingMessage message : queued) {
					ChatMessage chat = outgoing.get(message);
					if(chat != null)
						sent.add(chat);
				}
				if(!sent.isEmpty())
					reader.messageSent(room);
				reply.complete(sent);
			}
		});
	}

	/**
	 * See the interface: the publisher sanitizes and cuts the text. It never fails with
	 * STORAGE_FAILURE here: the publisher writes the topic to the store at once and, if that
	 * fails, logs it and writes it again before its next insert, which waits for it. The topic
	 * shows at once all the same.
	 */
	@Override public CompletableFuture<Void> setTopic(final RoomName room, final String text) {
		Objects.requireNonNull(room);
		Objects.requireNonNull(text);
		return submit("setTopic", new Operation<Void>() {
			@Override public void run(Reply<Void> reply) throws ChatException {
				checkSendable(room);
				String identity = store.getPublishingIdentity();
				if(!publisher.setTopic(room, text))
					throw refusal(room);
				RoomData data = rooms.get(room);
				data.ownTopicIdentity = identity;
				data.ownTopic = new OwnTopic(TextRules.truncate(TextRules.sanitize(text),
					TextRules.MAX_TOPIC_BYTES), executor.currentTimeMillis());
				updateTopic(room, data);
				reply.complete(null);
			}
		});
	}

	@Override public CompletableFuture<RoomView> getRoomView(final RoomName room) {
		Objects.requireNonNull(room);
		return submit("getRoomView", new Operation<RoomView>() {
			@Override public void run(Reply<RoomView> reply) throws ChatException {
				if(!rooms.containsKey(room))
					throw new ChatException(ChatException.Kind.NOT_JOINED, room.toString());
				reply.complete(view(room));
			}
		});
	}

	@Override public CompletableFuture<Void> ignore(String identityID) {
		return changeIgnored(identityID, true);
	}

	@Override public CompletableFuture<Void> unignore(String identityID) {
		return changeIgnored(identityID, false);
	}

	private CompletableFuture<Void> changeIgnored(final String identityID, final boolean ignore) {
		if(!isValidID(identityID))
			return invalidID(identityID);
		return submit(ignore ? "ignore" : "unignore", new Operation<Void>() {
			@Override public void run(final Reply<Void> reply) throws IOException {
				boolean changed = ignore ? store.ignore(identityID)
					: store.unignore(identityID);
				if(!changed) {
					reply.complete(null);
					return;
				}
				final Set<ChatMember> ignored = ignoredMembers();
				emit(new Event() {
					@Override public void give(ChatListener listener, long seq) {
						listener.ignoreListChanged(seq, ignored);
					}
				});
				// The reader chooses the topics again in a job: the reply follows it.
				reader.ignoreListChanged();
				post("Reply to " + (ignore ? "ignore" : "unignore"), new Runnable() {
					@Override public void run() {
						reply.complete(null);
					}
				});
			}
		});
	}

	@Override public CompletableFuture<ChatMember> getMember(final String identityID) {
		if(!isValidID(identityID))
			return invalidID(identityID);
		return submit("getMember", new Operation<ChatMember>() {
			@Override public void run(final Reply<ChatMember> reply) {
				nicknames.resolve(identityID).thenRun(new Runnable() {
					@Override public void run() {
						reply.complete(member(identityID));
					}
				});
			}
		});
	}

	@Override public void addListener(ChatListener listener) {
		listeners.add(Objects.requireNonNull(listener));
	}

	@Override public void removeListener(ChatListener listener) {
		listeners.remove(listener);
	}

	// Identities -------------------------------------------------------------------------------

	private interface OwnIdentitiesHandler {
		/** On the engine's thread, with the own identities which WoT gave. */
		void handle(List<OwnIdentity> list) throws ChatException, IOException;
	}

	/** Asks WoT for the own identities, then runs the handler in a job, or fails the reply with
	 *  WOT_UNAVAILABLE. */
	private void askOwnIdentities(final OwnIdentitiesHandler handler, final Reply<?> reply) {
		CompletableFuture<List<OwnIdentity>> answer;
		try {
			answer = directory.getOwnIdentities();
		} catch(RuntimeException e) {
			answer = failedFuture(e);
		}
		answer.whenComplete((list, failure) -> post("Own identities from WoT", new Runnable() {
			@Override public void run() {
				if(failure != null) {
					Throwable cause = unwrap(failure);
					reply.fail(new ChatException(ChatException.Kind.WOT_UNAVAILABLE,
						"The Web of Trust does not answer: " + cause.getMessage(), cause));
					return;
				}
				onOwnIdentities(list);
				try {
					handler.handle(list);
				} catch(ChatException e) {
					reply.fail(e);
				} catch(IOException e) {
					reply.fail(storageFailure(e));
				} catch(RuntimeException e) {
					Logger.error(ChatEngine.this, "Failed to handle the own identities", e);
					reply.fail(new ChatException(ChatException.Kind.WOT_UNAVAILABLE,
						"Cannot use the own identities of WoT: " + e, e));
				}
			}
		}));
	}

	/** The own identities of the node, as WoT listed them: never shown as members, never in
	 *  the Seen entries. */
	private void onOwnIdentities(List<OwnIdentity> list) {
		for(OwnIdentity identity : list) {
			ownIdentities.add(identity.getID());
			nicknames.learn(identity.getID(), identity.getNickname());
		}
		publisher.addOwnIdentities(ownIdentities);
	}

	/** Makes the identity the one in use: see the class and the interface. */
	private void choose(OwnIdentity chosen) throws IOException {
		String previous = store.getViewIdentity();
		if(publisherStarted && chosen.getID().equals(previous))
			return; // Changes nothing, the interface says.
		// The status follows what the publisher tells of the switch: failures, then presences.
		statusHeld = true;
		try {
			if(publisherStarted) {
				publisher.switchIdentity(chosen);
			} else {
				// The keys of the view identity are not known yet: start with the chosen one.
				if(!chosen.getID().equals(previous))
					store.switchIdentity(chosen.getID(), random);
				startPublisher(chosen);
			}
		} finally {
			statusHeld = false;
		}
		refreshStatus();
		if(previous != null)
			ownIdentities.add(previous);
		ownIdentities.add(chosen.getID());
		publisher.addOwnIdentities(ownIdentities);
		reader.viewIdentityChanged();
		nicknames.pump();
		if(!chosen.getID().equals(previous)) {
			scores.clear(); // They were those of the previous identity.
			// The topic which an identity set is not repeated by another one.
			for(RoomData data : rooms.values()) {
				data.ownTopic = null;
				data.ownTopicIdentity = null;
			}
			for(Map.Entry<RoomName, RoomData> entry : rooms.entrySet())
				updateTopic(entry.getKey(), entry.getValue());
		}
		watchSwitch();
	}

	/** Starts the publisher with the view identity, or null if the store names none. */
	private void startPublisher(OwnIdentity identity) {
		publisher.start(identity);
		publisherStarted = true;
		publisher.addOwnIdentities(ownIdentities);
		cancel(viewTimer);
		viewTimer = null;
		engineProblems.clear();
		watchSwitch();
		refreshStatus();
	}

	/** Asks WoT for the keys of the view identity which the store names, at startup. */
	private void requestViewIdentity() {
		viewTimer = null;
		if(publisherStarted)
			return;
		CompletableFuture<List<OwnIdentity>> answer;
		try {
			answer = directory.getOwnIdentities();
		} catch(RuntimeException e) {
			answer = failedFuture(e);
		}
		answer.whenComplete((list, failure) -> post("View identity from WoT", new Runnable() {
			@Override public void run() {
				onViewIdentity(list, failure);
			}
		}));
	}

	private void onViewIdentity(List<OwnIdentity> list, Throwable failure) {
		if(publisherStarted)
			return;
		if(failure != null) {
			viewFailures++;
			Logger.warning(this, "Cannot get the identity in use from WoT: " + unwrap(failure));
			// WoT is often not loaded yet when the node starts.
			if(viewFailures >= RoomReader.WOT_GRACE_TRIES)
				engineProblems.add(ChatStatus.Problem.WOT_UNAVAILABLE);
			scheduleViewRequest(VIEW_RETRY);
			refreshStatus();
			return;
		}
		viewFailures = 0;
		engineProblems.remove(ChatStatus.Problem.WOT_UNAVAILABLE);
		onOwnIdentities(list);
		String view = store.getViewIdentity();
		for(OwnIdentity identity : list) {
			if(identity.getID().equals(view)) {
				if(!identity.hasFreechatContext())
					Logger.warning(this, "The identity in use lost the Freechat context");
				startPublisher(identity);
				return;
			}
		}
		Logger.error(this, "WoT does not know the identity in use any more: " + view);
		engineProblems.add(ChatStatus.Problem.IDENTITY_UNKNOWN);
		scheduleViewRequest(VIEW_UNKNOWN_RETRY);
		refreshStatus();
	}

	private void scheduleViewRequest(long delay) {
		cancel(viewTimer);
		viewTimer = later("Ask WoT for the identity in use", new Runnable() {
			@Override public void run() {
				requestViewIdentity();
			}
		}, delay);
	}

	/**
	 * While a switch is pending, checks the status at the time of the switch, then every
	 * {@link #SWITCH_WATCH_INTERVAL}: the publisher completes the switch without an event, in a
	 * job at that time which runs before this check, scheduled after it, or else in one of its
	 * own checks every {@link Publisher#SWITCH_CHECK_INTERVAL} while an insert of the previous
	 * identity runs. The status may thus lag the switch by up to that interval.
	 */
	private void watchSwitch() {
		if(switchTimer != null)
			return;
		PendingSwitch pendingSwitch = store.getPendingSwitch();
		if(pendingSwitch == null)
			return;
		long wait = pendingSwitch.getEarliestPublishTime() - executor.currentTimeMillis();
		switchTimer = later("Watch the switch of identity", new Runnable() {
			@Override public void run() {
				switchTimer = null;
				refreshStatus();
				watchSwitch();
			}
		}, wait > 0 ? Math.min(wait, Publisher.MAX_SWITCH_WAIT) : SWITCH_WATCH_INTERVAL);
	}

	private void checkReady() throws ChatException {
		if(!publisherStarted)
			throw new ChatException(ChatException.Kind.NOT_READY,
				"The Web of Trust did not give the keys of the identity in use yet");
	}

	/** Fails with the reason why the user cannot write in the room now. */
	private void checkSendable(RoomName room) throws ChatException {
		if(store.getViewIdentity() == null)
			throw new ChatException(ChatException.Kind.NO_ACTIVE_IDENTITY,
				"Choose an identity first");
		if(store.getPendingSwitch() != null)
			throw new ChatException(ChatException.Kind.SWITCH_PENDING,
				"No identity may write until the switch completes");
		if(!rooms.containsKey(room))
			throw new ChatException(ChatException.Kind.NOT_JOINED, room.toString());
		checkReady();
	}

	/** Why the publisher refused, after {@link #checkSendable(RoomName)} passed. */
	private ChatException refusal(RoomName room) {
		if(store.getPendingSwitch() != null)
			return new ChatException(ChatException.Kind.SWITCH_PENDING,
				"No identity may write until the switch completes");
		return new ChatException(ChatException.Kind.NOT_JOINED, room.toString());
	}

	/**
	 * The Score which the view identity gives a member, as WoT last told it: at most as old as
	 * the last refresh of the members. May be called from any thread, and answers at once.
	 *
	 * @return Null if it is not known.
	 */
	public Integer getScore(String identityID) {
		return scores.get(identityID);
	}

	private void learnScore(Identity identity, String viewIdentityID) {
		if(!viewIdentityID.equals(store.getViewIdentity()))
			return; // The user switched meanwhile.
		if(identity.hasScore())
			scores.put(identity.getID(), identity.getScore());
		else
			scores.remove(identity.getID());
	}

	// Members and names ------------------------------------------------------------------------

	/**
	 * The member as shown: added to the names shown if it is new, which may rename others. Its
	 * nickname is asked again if it is old, see {@link Nicknames#want(String)}: a check of its
	 * age when it is fresh.
	 */
	private ChatMember member(String id) {
		nicknames.want(id);
		ChatMember member = displayed.get(id);
		if(member != null)
			return member;
		rename(id, nicknames.nickname(id));
		return displayed.get(id);
	}

	/** Gives a member its nickname, and tells the members whose name to show changed. */
	private void rename(String id, String nickname) {
		Map<String, String> changed = displayNames.put(id, nickname);
		if(!changed.containsKey(id))
			changed.put(id, displayNames.get(id)); // A new nickname with the same safe name.
		boolean renamedAny = false;
		for(Map.Entry<String, String> entry : changed.entrySet()) {
			String changedID = entry.getKey();
			final ChatMember previous = displayed.get(changedID);
			String newNickname = changedID.equals(id) ? nickname
				: previous != null ? previous.getNickname() : nicknames.nickname(changedID);
			final ChatMember renamed = new ChatMember(changedID, newNickname, entry.getValue());
			displayed.put(changedID, renamed);
			if(previous == null)
				continue; // New: no rename.
			renamedAny = true;
			emit(new Event() {
				@Override public void give(ChatListener listener, long seq) {
					listener.memberRenamed(seq, previous, renamed);
				}
			});
		}
		if(renamedAny) {
			for(Map.Entry<RoomName, RoomData> entry : rooms.entrySet())
				updateTopic(entry.getKey(), entry.getValue());
		}
	}

	private Set<ChatMember> ignoredMembers() {
		Set<ChatMember> ignored = new LinkedHashSet<ChatMember>();
		for(String id : store.getIgnoredIdentities())
			ignored.add(member(id));
		return Collections.unmodifiableSet(ignored);
	}

	// Views ------------------------------------------------------------------------------------

	/**
	 * The status as of now.
	 *
	 * @param ahead 0 for a snapshot after the last event, 1 for the status of the next event.
	 */
	private ChatStatus status(int ahead) {
		String view = store.getViewIdentity();
		PendingSwitch pendingSwitch = store.getPendingSwitch();
		Set<ChatStatus.Problem> problems = EnumSet.noneOf(ChatStatus.Problem.class);
		problems.addAll(readerProblems);
		problems.addAll(engineProblems);
		// The members first: a member new to the names may rename others, with events.
		ChatMember viewMember = view == null ? null : member(view);
		ChatMember previous = pendingSwitch == null ? null
			: member(pendingSwitch.getPreviousIdentity());
		Set<ChatMember> ignored = ignoredMembers();
		// Outside a switch, the view identity is the one which publishes.
		return new ChatStatus(session, lastSeq + ahead, viewMember,
			pendingSwitch == null ? viewMember : null, previous,
			pendingSwitch == null ? -1 : pendingSwitch.getEarliestPublishTime(), problems,
			new ArrayList<RoomName>(rooms.keySet()), ignored);
	}

	/**
	 * Tells the listeners with statusChanged if the identities, the switch or the problems
	 * changed since they were last told; the rooms and the ignored members have their own
	 * events. Not while the events of a join or part are held, nor while a switch starts.
	 */
	private void refreshStatus() {
		if(lastStatus == null || deferring || statusHeld || eventsClosed)
			return;
		final ChatStatus status = status(1);
		if(sameIdentitiesAndProblems(status, lastStatus))
			return;
		lastStatus = status;
		emit(new Event() {
			@Override public void give(ChatListener listener, long seq) {
				listener.statusChanged(seq, status);
			}
		});
	}

	private static boolean sameIdentitiesAndProblems(ChatStatus a, ChatStatus b) {
		return Objects.equals(a.getViewIdentity(), b.getViewIdentity())
			&& Objects.equals(a.getPublishingIdentity(), b.getPublishingIdentity())
			&& Objects.equals(a.getPreviousIdentity(), b.getPreviousIdentity())
			&& a.getSwitchTime() == b.getSwitchTime() && a.getProblems().equals(b.getProblems());
	}

	/** A snapshot of the room, taken after the events up to {@link #lastSeq}. */
	private RoomView view(RoomName room) {
		RoomData data = rooms.get(room);
		// Until the reader handled the join, what it keeps is of the previous membership.
		ReadRoomState state = data.readerCurrent ? reader.getRoomState(room).getNow(null)
			: null;
		List<ChatMember> members = new ArrayList<ChatMember>();
		List<ChatMessage> messages = new ArrayList<ChatMessage>();
		if(state != null) {
			for(String id : state.getPresentMembers()) {
				if(!ownIdentities.contains(id))
					members.add(member(id));
			}
			for(IncomingMessage message : state.getMessages()) {
				ChatMessage chat = data.received.get(message);
				if(chat == null) {
					// Forgotten by the bound of received: shown with a new ID.
					chat = toChatMessage(message);
					data.received.put(message, chat);
				}
				messages.add(chat);
			}
		}
		messages.addAll(data.own);
		for(int i = 0; i < messages.size(); i++) {
			ChatMessage message = messages.get(i);
			messages.set(i, message.withAuthor(member(message.getAuthor().getID())));
		}
		Collections.sort(messages, ChatMessage.DISPLAY_ORDER);
		if(messages.size() > RoomView.MAX_MESSAGES)
			messages = messages.subList(messages.size() - RoomView.MAX_MESSAGES,
				messages.size());
		ChatTopic topic = topic(room, data);
		RoomView.OwnPresence presence = ownPresence(room);
		// Last: member() above may have given events.
		return new RoomView(session, lastSeq, room, presence, members, messages, topic);
	}

	private RoomView.OwnPresence ownPresence(RoomName room) {
		if(publisherStarted)
			return convert(publisher.getOwnPresence(room));
		return RoomView.OwnPresence.WAITING;
	}

	/** The topic of the room: the user's own, unless another member set one later. */
	private ChatTopic topic(RoomName room, RoomData data) {
		String view = store.getViewIdentity();
		OwnTopic own = null;
		if(view != null) {
			own = store.getOwnTopic(view, room.toString());
			if(own == null && view.equals(data.ownTopicIdentity))
				own = data.ownTopic;
		}
		IncomingTopic other = data.readerTopic;
		if(own != null) {
			long ownSeconds = TimeUnit.MINUTES.toSeconds(TimeUnit.MILLISECONDS.toMinutes(
				own.getTime()));
			if(other == null || other.isTimeUnknown() || other.getTime() <= ownSeconds)
				return new ChatTopic(room, own.getText(), member(view), own.getTime());
		}
		if(other == null)
			return null;
		return new ChatTopic(room, other.getText(), member(other.getAuthor()),
			TimeUnit.SECONDS.toMillis(other.getTime()));
	}

	/** Tells the listeners if the topic of the room changed, or the name of its member. */
	private void updateTopic(final RoomName room, RoomData data) {
		final ChatTopic topic = topic(room, data);
		if(Objects.equals(topic, data.shownTopic) && (topic == null || topic.getSetBy()
				.getDisplayName().equals(data.shownTopic.getSetBy().getDisplayName())))
			return;
		data.shownTopic = topic;
		emit(new Event() {
			@Override public void give(ChatListener listener, long seq) {
				listener.topicChanged(seq, room, topic);
			}
		});
	}

	private ChatMessage toChatMessage(IncomingMessage message) {
		return new ChatMessage(nextMessageID++, message.getRoom(), member(message.getAuthor()),
			TimeUnit.SECONDS.toMillis(message.getTime()), message.getText(), message.isAction(),
			ChatMessage.State.RECEIVED, null);
	}

	// Events of the reader ---------------------------------------------------------------------

	/** Learns the nicknames from the replies which the reader asks WoT for anyway. */
	private final class LearningDirectory implements MemberDirectory {
		@Override public CompletableFuture<List<Identity>> getMembers(String viewIdentityID) {
			CompletableFuture<List<Identity>> answer = directory.getMembers(viewIdentityID);
			answer.thenAccept(list -> post("Nicknames of the members", new Runnable() {
				@Override public void run() {
					for(Identity identity : list) {
						nicknames.learn(identity.getID(), identity.getNickname());
						learnScore(identity, viewIdentityID);
					}
				}
			}));
			return answer;
		}

		@Override public CompletableFuture<Identity> getIdentity(String identityID,
				String viewIdentityID) {
			CompletableFuture<Identity> answer = directory.getIdentity(identityID,
				viewIdentityID);
			answer.thenAccept(identity -> post("Nickname of a member", new Runnable() {
				@Override public void run() {
					nicknames.learn(identity.getID(), identity.getNickname());
					learnScore(identity, viewIdentityID);
				}
			}));
			return answer;
		}

		@Override public CompletableFuture<List<OwnIdentity>> getOwnIdentities() {
			CompletableFuture<List<OwnIdentity>> answer = directory.getOwnIdentities();
			answer.thenAccept(list -> post("Own identities from WoT", new Runnable() {
				@Override public void run() {
					onOwnIdentities(list);
				}
			}));
			return answer;
		}
	}

	/** The events of the reader, for the current membership of the joined rooms only: those
	 *  of a room just left may still come until the reader's job drops it. */
	private final class ReaderEvents implements ReaderListener {
		/** The room if the event is of its current membership, else null. */
		private RoomData current(RoomName room) {
			RoomData data = rooms.get(room);
			return data != null && data.readerCurrent ? data : null;
		}

		@Override public void memberJoined(final RoomName room, String identityID) {
			if(current(room) == null || ownIdentities.contains(identityID))
				return;
			final ChatMember member = member(identityID);
			emit(new Event() {
				@Override public void give(ChatListener listener, long seq) {
					listener.memberJoined(seq, room, member);
				}
			});
		}

		@Override public void memberLeft(final RoomName room, String identityID,
				Departure departure) {
			if(current(room) == null || ownIdentities.contains(identityID))
				return;
			final ChatMember member = member(identityID);
			final ChatListener.Departure converted;
			switch(departure) {
			case LEAVING:
				converted = ChatListener.Departure.LEFT;
				break;
			case EXPIRED:
				converted = ChatListener.Departure.TIMED_OUT;
				break;
			default:
				converted = ChatListener.Departure.NOT_ACCEPTED;
			}
			emit(new Event() {
				@Override public void give(ChatListener listener, long seq) {
					listener.memberLeft(seq, room, member, converted);
				}
			});
		}

		@Override public void messageReceived(IncomingMessage message) {
			RoomData data = current(message.getRoom());
			if(data == null)
				return;
			final ChatMessage chat = toChatMessage(message);
			data.received.put(message, chat);
			if(data.received.size() > 2 * RoomReader.MAX_KEPT_MESSAGES)
				forgetDropped(message.getRoom(), data);
			emit(new Event() {
				@Override public void give(ChatListener listener, long seq) {
					listener.messageAdded(seq, chat);
				}
			});
		}

		@Override public void topicChanged(RoomName room, IncomingTopic topic) {
			RoomData data = current(room);
			if(data == null)
				return;
			data.readerTopic = topic;
			updateTopic(room, data);
		}

		@Override public void problemStarted(Problem problem, String detail) {
			readerProblems.add(convert(problem));
			refreshStatus();
		}

		@Override public void problemEnded(Problem problem) {
			readerProblems.remove(convert(problem));
			refreshStatus();
		}

		private ChatStatus.Problem convert(Problem problem) {
			switch(problem) {
			case WOT_UNAVAILABLE:
				return ChatStatus.Problem.WOT_UNAVAILABLE;
			case VIEW_IDENTITY_UNKNOWN:
				return ChatStatus.Problem.IDENTITY_UNKNOWN;
			default:
				return ChatStatus.Problem.NETWORK_UNREACHABLE;
			}
		}
	}

	/**
	 * Keeps the IDs of the messages which the reader still keeps, and forgets the others. The
	 * reader's state leaves out the messages of the members ignored now, which it keeps all the
	 * same: their IDs are kept too, so that they show with the same IDs if the member is
	 * unignored, unless they are too many.
	 */
	private void forgetDropped(RoomName room, RoomData data) {
		ReadRoomState state = reader.getRoomState(room).getNow(null);
		final Set<IncomingMessage> kept = Collections.newSetFromMap(
			new HashMap<IncomingMessage, Boolean>());
		if(state != null)
			kept.addAll(state.getMessages());
		data.received.keySet().removeIf(message -> !kept.contains(message)
			&& !store.isIgnored(message.getAuthor()));
		if(data.received.size() > 2 * RoomReader.MAX_KEPT_MESSAGES)
			data.received.keySet().retainAll(kept);
	}

	// Events of the publisher ------------------------------------------------------------------

	private final class PublisherEvents implements PublisherListener {
		@Override public void messageQueued(OutgoingMessage message) {
			final ChatMessage chat = new ChatMessage(nextMessageID++, message.getRoom(),
				member(message.getIdentity()), message.getTime(), message.getText(),
				message.isAction(), ChatMessage.State.QUEUED, null);
			outgoing.put(message, chat);
			RoomData data = rooms.get(message.getRoom());
			if(data != null) {
				data.own.add(chat);
				while(data.own.size() > MAX_OWN_MESSAGES)
					data.own.remove(0);
			}
			emit(new Event() {
				@Override public void give(ChatListener listener, long seq) {
					listener.messageAdded(seq, chat);
				}
			});
		}

		@Override public void messagePublished(OutgoingMessage message, long number,
				long messageTime, long insertTime) {
			update(message, messageTime, ChatMessage.State.PUBLISHED, null);
		}

		@Override public void messageFailed(OutgoingMessage message, FailureReason reason) {
			switch(reason) {
			case INSERT_FAILED:
				update(message, -1, ChatMessage.State.FAILED, ChatMessage.Failure.INSERT_FAILED);
				break;
			case IDENTITY_SWITCHED:
				update(message, -1, ChatMessage.State.FAILED,
					ChatMessage.Failure.IDENTITY_SWITCHED);
				break;
			case ROOM_LEFT:
				update(message, -1, ChatMessage.State.FAILED, ChatMessage.Failure.ROOM_LEFT);
				break;
			default:
				update(message, -1, ChatMessage.State.UNCERTAIN,
					ChatMessage.Failure.IDENTITY_SWITCHED);
			}
		}

		@Override public void ownPresenceChanged(RoomName room, OwnPresence presence) {
			onOwnPresence(room, convert(presence));
			// A switch which completes makes the rooms wait for the new identity.
			refreshStatus();
		}

		/** @param time The new time, or -1 to keep it. */
		private void update(OutgoingMessage message, long time, ChatMessage.State state,
				ChatMessage.Failure failure) {
			ChatMessage chat = outgoing.remove(message);
			if(chat == null)
				return;
			final ChatMessage updated = chat.withState(time < 0 ? chat.getTime() : time, state,
				failure);
			RoomData data = rooms.get(message.getRoom());
			if(data != null) {
				for(int i = 0; i < data.own.size(); i++) {
					if(data.own.get(i).getID() == updated.getID())
						data.own.set(i, updated);
				}
			}
			emit(new Event() {
				@Override public void give(ChatListener listener, long seq) {
					listener.messageUpdated(seq, updated);
				}
			});
		}
	}

	/** The presence of the user in a room. After the room was left, only ABSENT is told. */
	private void onOwnPresence(final RoomName room, final RoomView.OwnPresence presence) {
		if(!rooms.containsKey(room) && presence != RoomView.OwnPresence.ABSENT && !deferring)
			return;
		emit(new Event() {
			@Override public void give(ChatListener listener, long seq) {
				listener.ownPresenceChanged(seq, room, presence);
			}
		});
	}

	private static RoomView.OwnPresence convert(PublisherListener.OwnPresence presence) {
		return RoomView.OwnPresence.valueOf(presence.name());
	}

	// Events and futures -----------------------------------------------------------------------

	/** Gives the event its seq now, and hands it to the event executor. Engine's thread. */
	private void emit(final Event event) {
		if(eventsClosed)
			return;
		if(deferring) {
			deferred.add(event);
			return;
		}
		final long seq = ++lastSeq;
		dispatch(new Runnable() {
			@Override public void run() {
				for(ChatListener listener : listeners) {
					try {
						event.give(listener, seq);
					} catch(Throwable e) { // An Error of one listener must not stop the others.
						Logger.error(ChatEngine.this, "A listener of the chat service failed",
							e);
					}
				}
			}
		}, false);
	}

	private void emitDeferred() {
		List<Event> waiting = new ArrayList<Event>(deferred);
		deferred.clear();
		for(Event event : waiting)
			emit(event);
	}

	/**
	 * Hands a job to the event executor.
	 *
	 * @param always Whether to run it on the calling thread if the executor refuses it, shut
	 *     down: the futures must complete, the events need not.
	 */
	private void dispatch(Runnable job, boolean always) {
		try {
			events.execute(job);
		} catch(RejectedExecutionException e) {
			if(always)
				job.run();
		}
	}

	/** Queues the operation as a job, which completes its reply, see the class. */
	private <T> CompletableFuture<T> submit(final String name, final Operation<T> operation) {
		final Reply<T> reply = new Reply<T>();
		final CompletableFuture<T> future = reply.future;
		if(terminated) {
			reply.fail(terminatedException());
			return future;
		}
		pending.add(future);
		future.whenComplete((value, failure) -> pending.remove(future));
		executor.execute(new Runnable() {
			@Override public void run() {
				if(terminated) {
					reply.fail(terminatedException());
					return;
				}
				try {
					operation.run(reply);
				} catch(ChatException e) {
					reply.fail(e);
				} catch(IOException e) {
					reply.fail(storageFailure(e));
				} catch(RuntimeException e) {
					Logger.error(ChatEngine.this, "The chat service failed: " + name, e);
					reply.fail(e);
				}
			}

			@Override public String toString() {
				return "Chat service: " + name;
			}
		});
		if(terminated)
			failPending(); // The job may never run.
		return future;
	}

	/** Fails the futures not complete yet, after the events already handed over. */
	private void failPending() {
		for(final CompletableFuture<?> future : new ArrayList<CompletableFuture<?>>(pending)) {
			dispatch(new Runnable() {
				@Override public void run() {
					future.completeExceptionally(terminatedException());
				}
			}, true);
		}
	}

	private static ChatException storageFailure(IOException e) {
		Logger.error(ChatEngine.class, "Cannot write the state of Freechat", e);
		return new ChatException(ChatException.Kind.STORAGE_FAILURE,
			"Cannot write the state files: " + e.getMessage(), e);
	}

	private static ChatException terminatedException() {
		return new ChatException(ChatException.Kind.TERMINATED, "Freechat is stopping");
	}

	/** @throws NullPointerException If the ID is null: the only failure which is thrown. */
	private static boolean isValidID(String identityID) {
		return IdentityIds.isValid(Objects.requireNonNull(identityID));
	}

	private static <T> CompletableFuture<T> invalidID(String identityID) {
		return invalid("Invalid identity ID: " + identityID);
	}

	private static <T> CompletableFuture<T> invalid(String message) {
		return failedFuture(new IllegalArgumentException(message));
	}

	private static <T> CompletableFuture<T> failedFuture(Throwable t) {
		CompletableFuture<T> future = new CompletableFuture<T>();
		future.completeExceptionally(t);
		return future;
	}

	// Jobs -------------------------------------------------------------------------------------

	/** Queues a job which does nothing once terminated. */
	private void post(final String name, final Runnable job) {
		executor.execute(guard(name, job));
	}

	private Cancellable later(String name, Runnable job, long delay) {
		return executor.schedule(guard(name, job), delay);
	}

	private Runnable guard(final String name, final Runnable job) {
		return new Runnable() {
			@Override public void run() {
				if(!terminated)
					job.run();
			}

			@Override public String toString() {
				return name;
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
