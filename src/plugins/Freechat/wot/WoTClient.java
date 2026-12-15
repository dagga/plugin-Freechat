/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import freenet.clients.fcp.FCPPluginConnection;
import freenet.clients.fcp.FCPPluginMessage;
import freenet.pluginmanager.FredPluginFCPMessageHandler.ClientSideFCPMessageHandler;
import freenet.pluginmanager.PluginNotFoundException;
import freenet.pluginmanager.PluginRespirator;
import freenet.support.Logger;
import freenet.support.SimpleFieldSet;

/**
 * The client of the Web of Trust plugin (WoT): Freechat takes its identities and the trust in
 * the other members from it (protocol, section 2).
 *
 * <h1>Connection</h1>
 * It talks to WoT over the plugin FCP of fred, with
 * {@link PluginRespirator#connectToOtherPlugin(String, ClientSideFCPMessageHandler)} and the
 * asynchronous {@link FCPPluginConnection#send(FCPPluginMessage)}, as Freetalk does: the replies
 * arrive in a thread of fred, so no thread of Freechat waits for WoT. One connection is kept,
 * since fred closes it when it is garbage collected, and opened again when WoT was unloaded or
 * reloaded: a connection keeps sending to the WoT it was opened to, even after it was unloaded.
 *
 * <h1>Busy WoT</h1>
 * WoT handles each message in a thread of fred, which waits for the lock of WoT: all the
 * messages sent here take it. While WoT computes scores, which can last minutes, each message
 * keeps a thread of fred parked, even after its request timed out here. So that Freechat does
 * not pile them up:
 * <ul>
 * <li>A request equal to one which waits for its reply is not sent again: the callers share
 *     its result. At most one request waits per own identity and kind, plus one per identity
 *     and own identity for {@link #getIdentity(String, String)}.</li>
 * <li>Once a request timed out, WoT is busy: the new requests fail at once with
 *     {@link WoTException.Kind#BUSY}, without being sent, until WoT replied to every request
 *     which timed out, or {@link #DEFAULT_BUSY_MILLIS} after the last timeout in case a reply
 *     was lost, or WoT was reloaded.</li>
 * </ul>
 *
 * <h1>Results</h1>
 * Each request returns at once a {@link CompletableFuture} of its own. It completes with the
 * result, or fails with a {@link WoTException} whose {@link WoTException.Kind} says why: WoT is
 * not loaded or busy, it replied with an error, it did not reply within the timeout... A
 * request never blocks the caller. The callbacks of the future run in the thread which
 * completes it, a thread of fred, the timeout thread of this class or the caller's: they must
 * not block, else use the async methods of the future with an executor. The lists returned are
 * unmodifiable, since callers may share them.
 *
 * <h1>Trust</h1>
 * This client only reads, except for {@link #addFreechatContext(String)}, which the user asks
 * for explicitly. It never removes a context and never changes a trust value: a WoT trust is
 * public.
 *
 * Thread-safe.
 */
public final class WoTClient {

	/** The class name of the WoT plugin, under which fred knows it. */
	public static final String WOT_PLUGIN_NAME = "plugins.WebOfTrust.WebOfTrust";

	/** The WoT context of the identities which use Freechat (protocol, section 2). */
	public static final String CONTEXT = "Freechat";

	/** How long a request waits for the reply of WoT by default. As in Freetalk: WoT replies
	 *  within seconds, unless it computes scores, which can last much longer. */
	public static final long DEFAULT_TIMEOUT_MILLIS = TimeUnit.MINUTES.toMillis(1);

	/** How long WoT stays busy at most after the last timeout, if a reply to a request which
	 *  timed out never arrives: WoT replies to every message, but a reply may be lost when WoT
	 *  is unloaded, for example. */
	public static final long DEFAULT_BUSY_MILLIS = TimeUnit.MINUTES.toMillis(10);

	/**
	 * Opens the connections to WoT. An interface so that the tests can replace the node.
	 */
	interface Connector {
		/**
		 * @return The loaded WoT plugin, only compared by identity to notice that WoT was
		 *     reloaded.
		 * @throws PluginNotFoundException If WoT is not loaded.
		 */
		Object getLoadedWoT() throws PluginNotFoundException;

		/** Opens a connection to the loaded WoT, whose replies go to the given handler. */
		FCPPluginConnection connect(ClientSideFCPMessageHandler handler)
			throws PluginNotFoundException;
	}

	/** Turns the params of a successful reply into the result of a request. */
	interface ReplyParser<T> {
		T parse(SimpleFieldSet params) throws WoTException;
	}

	/** A request sent to WoT whose reply has not arrived yet. */
	private static final class Request<T> {
		/** The "Message" of the request. */
		final String message;
		/** Equal for the requests which WoT would answer the same: see {@link WoTClient}. */
		final String key;
		final String expectedReply;
		final ReplyParser<T> parser;
		/** The identity which the request is about, null if none. */
		final String identityID;
		/** The own identity of the request, null if none. */
		final String ownIdentityID;
		/** Shared by the callers: each one gets a future of its own, see {@link #share()}. */
		final CompletableFuture<T> result = new CompletableFuture<T>();
		/** The identifier of the FCP message; set before sending, under the lock. */
		String identifier;
		/** Set before sending, under the lock. */
		ScheduledFuture<?> timeout;

		Request(SimpleFieldSet params, String key, String expectedReply, ReplyParser<T> parser,
				String identityID, String ownIdentityID) {
			this.message = params.get("Message");
			this.key = key;
			this.expectedReply = expectedReply;
			this.parser = parser;
			this.identityID = identityID;
			this.ownIdentityID = ownIdentityID;
		}

		/**
		 * Completes the result with the reply. Called once, without holding the lock.
		 *
		 * @throws Error If the parser threw it, after failing the result: an Error must not
		 *     leave the callers waiting forever, nor be swallowed.
		 */
		void complete(FCPPluginMessage reply) {
			try {
				SimpleFieldSet replyParams = WoTReplyParser.checkReply(message, expectedReply,
					identityID, ownIdentityID, reply);
				result.complete(parser.parse(replyParams));
			} catch(WoTException e) {
				result.completeExceptionally(e);
			} catch(Throwable t) {
				result.completeExceptionally(new WoTException(WoTException.Kind.BAD_REPLY,
					"Cannot parse the reply to " + message, t));
				if(t instanceof Error)
					throw (Error)t;
			} finally {
				cancelTimeout();
			}
		}

		/** Fails the result. Called without holding the lock. */
		void fail(WoTException e) {
			result.completeExceptionally(e);
			cancelTimeout();
		}

		private void cancelTimeout() {
			ScheduledFuture<?> t;
			synchronized(this) {
				t = timeout;
			}
			if(t != null)
				t.cancel(false);
		}

		/** A future of the caller's own, so that a caller who completes or cancels it does not
		 *  change the result of the others. */
		CompletableFuture<T> share() {
			final CompletableFuture<T> mine = new CompletableFuture<T>();
			result.whenComplete(new BiConsumer<T, Throwable>() {
				@Override
				public void accept(T value, Throwable failure) {
					if(failure != null)
						mine.completeExceptionally(failure);
					else
						mine.complete(value);
				}
			});
			return mine;
		}
	}

	private final Connector connector;
	private final long timeoutMillis;
	private final long busyMillis;

	/** Fails the requests which WoT did not answer in time. A thread of our own: fred's Ticker
	 *  would tie the tests to a node. */
	private final ScheduledThreadPoolExecutor timeouts;

	private final ClientSideFCPMessageHandler handler = new ClientSideFCPMessageHandler() {
		@Override
		public FCPPluginMessage handlePluginFCPMessage(FCPPluginConnection connection,
				FCPPluginMessage message) {
			return onMessage(message);
		}
	};

	/** Protects all the fields below. No future is completed while holding it. */
	private final Object lock = new Object();

	/** The requests waiting for their reply. Key: the identifier of their FCP message. */
	private final HashMap<String, Request<?>> requests = new HashMap<String, Request<?>>();

	/** The same requests. Key: {@link Request#key}. */
	private final HashMap<String, Request<?>> requestsByKey = new HashMap<String, Request<?>>();

	/** The identifiers of the requests which timed out and whose reply has not arrived yet.
	 *  WoT is busy while it is not empty, see {@link #isBusy(long)}. */
	private final HashSet<String> timedOut = new HashSet<String>();

	/** When the last request timed out, in the milliseconds of {@link #now()}. */
	private long lastTimeout;

	/** Null if there is none. */
	private FCPPluginConnection connection;

	/** The WoT which {@link #connection} was opened to. Weak, not to keep an unloaded WoT in
	 *  memory. */
	private WeakReference<Object> connectedWoT;

	private boolean terminated;

	/** A client of the WoT of the node, with the {@link #DEFAULT_TIMEOUT_MILLIS}. */
	public WoTClient(PluginRespirator pr) {
		this(pr, DEFAULT_TIMEOUT_MILLIS);
	}

	/** A client of the WoT of the node, whose requests fail after the given timeout. */
	public WoTClient(final PluginRespirator pr, long timeoutMillis) {
		this(new Connector() {
			@Override
			public Object getLoadedWoT() throws PluginNotFoundException {
				return pr.getNode().getPluginManager().getPluginFCPServer(WOT_PLUGIN_NAME);
			}

			@Override
			public FCPPluginConnection connect(ClientSideFCPMessageHandler handler)
					throws PluginNotFoundException {
				return pr.connectToOtherPlugin(WOT_PLUGIN_NAME, handler);
			}
		}, timeoutMillis, DEFAULT_BUSY_MILLIS);
	}

	WoTClient(Connector connector, long timeoutMillis, long busyMillis) {
		if(connector == null)
			throw new NullPointerException();
		if(timeoutMillis <= 0 || busyMillis <= 0)
			throw new IllegalArgumentException("The delays must be positive");
		this.connector = connector;
		this.timeoutMillis = timeoutMillis;
		this.busyMillis = busyMillis;
		timeouts = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
			@Override
			public Thread newThread(Runnable r) {
				Thread t = new Thread(r, "Freechat WoT timeouts");
				t.setDaemon(true);
				return t;
			}
		});
		timeouts.setRemoveOnCancelPolicy(true);
	}

	/**
	 * Lists the own identities of the user, with or without the context {@link #CONTEXT}: see
	 * {@link OwnIdentity#hasFreechatContext()}. WoT message "GetOwnIdentities".
	 */
	public CompletableFuture<List<OwnIdentity>> getOwnIdentities() {
		SimpleFieldSet params = new SimpleFieldSet(true);
		params.putOverwrite("Message", "GetOwnIdentities");
		return request(params, "GetOwnIdentities", "OwnIdentities", null, null,
				new ReplyParser<List<OwnIdentity>>() {
			@Override
			public List<OwnIdentity> parse(SimpleFieldSet reply) throws WoTException {
				return Collections.unmodifiableList(WoTReplyParser.parseOwnIdentities(reply));
			}
		});
	}

	/**
	 * Adds the context {@link #CONTEXT} to an own identity, which makes it usable in Freechat
	 * and tells everyone that it uses Freechat: only on an explicit action of the user. Nothing
	 * changes if the identity has the context already. WoT message "AddContext".
	 *
	 * @return Completes with null once WoT stored the context. Fails with
	 *     {@link WoTException.Kind#UNKNOWN_OWN_IDENTITY} if the ID is not an own identity.
	 * @throws NullPointerException If the ID is null: a programming error.
	 */
	public CompletableFuture<Void> addFreechatContext(String ownIdentityID) {
		if(ownIdentityID == null)
			throw new NullPointerException();
		if(!isValidID(ownIdentityID))
			return invalidID("AddContext", WoTException.Kind.UNKNOWN_OWN_IDENTITY);
		SimpleFieldSet params = new SimpleFieldSet(true);
		params.putOverwrite("Message", "AddContext");
		params.putOverwrite("Identity", ownIdentityID);
		params.putOverwrite("Context", CONTEXT);
		return request(params, "AddContext\n" + ownIdentityID, "ContextAdded", null,
				ownIdentityID, new ReplyParser<Void>() {
			@Override
			public Void parse(SimpleFieldSet reply) {
				return null;
			}
		});
	}

	/**
	 * Lists the members which the given own identity accepts: the identities with the context
	 * {@link #CONTEXT} and a Score of 0 or more from it (protocol, sections 2 and 6.1), with
	 * that Score. WoT message "GetIdentitiesByScore", Selection "+", which WoT reads as a Score
	 * of 0 or more. WoT leaves the own identities of the node out of this list.
	 *
	 * @return Every returned identity is {@link Identity#isAcceptedMember()}. Fails with
	 *     {@link WoTException.Kind#UNKNOWN_OWN_IDENTITY} if the ID is not an own identity.
	 * @throws NullPointerException If the ID is null: a programming error.
	 */
	public CompletableFuture<List<Identity>> getMembers(final String ownIdentityID) {
		if(ownIdentityID == null)
			throw new NullPointerException();
		if(!isValidID(ownIdentityID))
			return invalidID("GetIdentitiesByScore", WoTException.Kind.UNKNOWN_OWN_IDENTITY);
		SimpleFieldSet params = new SimpleFieldSet(true);
		params.putOverwrite("Message", "GetIdentitiesByScore");
		params.putOverwrite("Truster", ownIdentityID);
		params.putOverwrite("Selection", "+");
		params.putOverwrite("Context", CONTEXT);
		params.put("WantTrustValues", false);
		return request(params, "GetIdentitiesByScore\n" + ownIdentityID, "Identities", null,
				ownIdentityID, new ReplyParser<List<Identity>>() {
			@Override
			public List<Identity> parse(SimpleFieldSet reply) throws WoTException {
				List<Identity> members = new ArrayList<Identity>();
				for(Identity identity
						: WoTReplyParser.parseIdentitiesByScore(reply, ownIdentityID)) {
					// WoT filters already: this only guards against a change of its semantics.
					if(identity.isAcceptedMember())
						members.add(identity);
					else
						Logger.warning(WoTClient.this, "WoT listed a non-member: " + identity);
				}
				return Collections.unmodifiableList(members);
			}
		});
	}

	/**
	 * Gets one identity, with its Score from the given own identity, for example one read in
	 * the "Seen" entries of an edition (protocol, section 6.1). It may be any identity, even an
	 * own one: use {@link Identity#isAcceptedMember()} to know whether Freechat may follow it.
	 * WoT message "GetIdentity".
	 *
	 * @return Fails with {@link WoTException.Kind#UNKNOWN_IDENTITY} if WoT does not know the
	 *     identity, or with {@link WoTException.Kind#UNKNOWN_OWN_IDENTITY} if the own identity
	 *     is not an own identity in WoT. WoT tells both apart only by the ID in the text of
	 *     its error: if the two IDs are equal, the failure is UNKNOWN_IDENTITY.
	 * @throws NullPointerException If an ID is null: a programming error.
	 */
	public CompletableFuture<Identity> getIdentity(String identityID,
			final String ownIdentityID) {
		if(identityID == null || ownIdentityID == null)
			throw new NullPointerException();
		if(!isValidID(identityID))
			return invalidID("GetIdentity", WoTException.Kind.UNKNOWN_IDENTITY);
		if(!isValidID(ownIdentityID))
			return invalidID("GetIdentity", WoTException.Kind.UNKNOWN_OWN_IDENTITY);
		SimpleFieldSet params = new SimpleFieldSet(true);
		params.putOverwrite("Message", "GetIdentity");
		params.putOverwrite("Identity", identityID);
		params.putOverwrite("Truster", ownIdentityID);
		return request(params, "GetIdentity\n" + identityID + "\n" + ownIdentityID, "Identity",
				identityID, ownIdentityID, new ReplyParser<Identity>() {
			@Override
			public Identity parse(SimpleFieldSet reply) throws WoTException {
				return WoTReplyParser.parseIdentity(reply, ownIdentityID);
			}
		});
	}

	/**
	 * Fails the pending requests with {@link WoTException.Kind#TERMINATED}, as will the later
	 * ones, and closes the connection. To call when the plugin is unloaded: the replies which
	 * arrive afterwards are ignored.
	 */
	public void terminate() {
		List<Request<?>> pending;
		synchronized(lock) {
			terminated = true;
			connection = null;
			connectedWoT = null;
			pending = new ArrayList<Request<?>>(requests.values());
			requests.clear();
			requestsByKey.clear();
			timedOut.clear();
		}
		timeouts.shutdownNow();
		for(Request<?> request : pending) {
			request.fail(new WoTException(WoTException.Kind.TERMINATED,
				request.message + " was not answered before the termination"));
		}
	}

	/** The number of requests waiting for their reply. For the tests. */
	int getPendingRequestCount() {
		synchronized(lock) {
			return requests.size();
		}
	}

	/**
	 * Whether an ID can be sent to WoT. It may still be unknown there: this only refuses what
	 * would break the FCP message, since SimpleFieldSet throws on a line feed, and the keys of
	 * {@link Request#key}. An edition may carry any text in its "Seen" entries.
	 */
	static boolean isValidID(String id) {
		if(id.isEmpty())
			return false;
		for(int i = 0; i < id.length(); i++) {
			char c = id.charAt(i);
			if(c < 0x20 || c == 0x7F)
				return false;
		}
		return true;
	}

	/** Fails without asking WoT: it cannot know an ID which {@link #isValidID(String)}
	 *  refuses. */
	private static <T> CompletableFuture<T> invalidID(String message, WoTException.Kind kind) {
		return failed(new WoTException(kind, "Not sending " + message + ": invalid identity ID"));
	}

	private static <T> CompletableFuture<T> failed(WoTException e) {
		CompletableFuture<T> result = new CompletableFuture<T>();
		result.completeExceptionally(e);
		return result;
	}

	/**
	 * Sends a request to WoT, unless an equal one waits for its reply already: the caller then
	 * shares its result. Does not wait. Package-private for the tests.
	 *
	 * @param key Equal for the requests which WoT would answer the same.
	 * @param expectedReply The "Message" of the reply of WoT on success.
	 * @param identityID The identity which the request is about, null if none.
	 * @param ownIdentityID The own identity of the request, null if none.
	 */
	<T> CompletableFuture<T> request(SimpleFieldSet params, String key, String expectedReply,
			String identityID, String ownIdentityID, ReplyParser<T> parser) {
		final Request<T> request = new Request<T>(params, key, expectedReply, parser,
			identityID, ownIdentityID);
		FCPPluginMessage message;
		FCPPluginConnection c;
		synchronized(lock) {
			if(terminated) {
				return failed(new WoTException(WoTException.Kind.TERMINATED,
					"Not sending " + request.message + ": terminated"));
			}

			@SuppressWarnings("unchecked")
			Request<T> pending = (Request<T>)requestsByKey.get(key);
			if(pending != null)
				return pending.share();

			try {
				c = getConnection();
			} catch(WoTException e) {
				return failed(e);
			}

			if(isBusy(now())) {
				return failed(new WoTException(WoTException.Kind.BUSY, "Not sending "
					+ request.message + ": WoT did not reply yet to a request which timed out"));
			}

			message = FCPPluginMessage.construct(params, null);
			final String identifier = message.identifier;
			ScheduledFuture<?> timeout;
			try {
				timeout = timeouts.schedule(new Runnable() {
					@Override
					public void run() {
						onTimeout(identifier);
					}
				}, timeoutMillis, TimeUnit.MILLISECONDS);
			} catch(RejectedExecutionException e) {
				// Only after terminate(), which sets terminated first: cannot happen.
				return failed(new WoTException(WoTException.Kind.TERMINATED,
					"Not sending " + request.message + ": terminated"));
			}
			synchronized(request) {
				request.identifier = identifier;
				request.timeout = timeout;
			}
			// Before sending: the reply may arrive before send() returns.
			requests.put(identifier, request);
			requestsByKey.put(key, request);
		}

		CompletableFuture<T> result = request.share();
		try {
			c.send(message);
		} catch(IOException e) {
			// fred: the connection is dead for ever, usually because WoT was unloaded.
			Logger.warning(this, "Sending " + request.message + " to WoT failed", e);
			boolean removed;
			synchronized(lock) {
				removed = remove(request);
				if(connection == c) {
					connection = null;
					connectedWoT = null;
				}
			}
			if(removed) {
				request.fail(new WoTException(WoTException.Kind.DISCONNECTED,
					"Sending " + request.message + " failed", e));
			}
		}
		return result;
	}

	/**
	 * Returns the connection to WoT, after opening a new one if there is none or if WoT was
	 * reloaded since. The requests sent on a replaced connection are left to their reply or
	 * their timeout. A reloaded WoT is not busy. Must be called while holding the lock.
	 *
	 * @throws WoTException {@link WoTException.Kind#NOT_LOADED} if WoT is not loaded.
	 */
	private FCPPluginConnection getConnection() throws WoTException {
		try {
			Object wot = connector.getLoadedWoT();
			if(connection == null || connectedWoT.get() != wot) {
				if(connection != null) {
					Logger.normal(this, "WoT was reloaded, connecting again");
					timedOut.clear();
				}
				connection = null;
				connectedWoT = null;
				FCPPluginConnection c = connector.connect(handler);
				connection = c;
				connectedWoT = new WeakReference<Object>(wot);
			}
			return connection;
		} catch(PluginNotFoundException e) {
			connection = null;
			connectedWoT = null;
			throw new WoTException(WoTException.Kind.NOT_LOADED,
				"The Web of Trust plugin is not loaded");
		}
	}

	/**
	 * Whether WoT is busy: a request timed out, and WoT did not reply to it yet, so that a
	 * thread of fred may still wait for its lock. Ends at the latest {@link #busyMillis} after
	 * the last timeout. Must be called while holding the lock.
	 */
	private boolean isBusy(long now) {
		if(timedOut.isEmpty())
			return false;
		if(now - lastTimeout < busyMillis)
			return true;
		Logger.warning(this, "WoT did not reply to " + timedOut.size() + " requests which "
			+ "timed out " + busyMillis / 1000 + " s ago or more: sending requests again");
		timedOut.clear();
		return false;
	}

	/** Removes a request waiting for its reply. Must be called while holding the lock.
	 *  @return False if it was not waiting anymore. */
	private boolean remove(Request<?> request) {
		if(request.identifier == null || requests.get(request.identifier) != request)
			return false;
		requests.remove(request.identifier);
		requestsByKey.remove(request.key);
		return true;
	}

	private void onTimeout(String identifier) {
		Request<?> request;
		synchronized(lock) {
			request = requests.get(identifier);
			if(request == null || !remove(request))
				return;
			timedOut.add(identifier);
			lastTimeout = now();
		}
		Logger.warning(this, "WoT did not reply to " + request.message + " within "
			+ timeoutMillis + " ms: it is busy, sending no other request until it replies");
		request.fail(new WoTException(WoTException.Kind.TIMEOUT, "WoT did not reply to "
			+ request.message + " within " + timeoutMillis + " ms"));
	}

	/** Handles a message from WoT, in a thread of fred. */
	private FCPPluginMessage onMessage(FCPPluginMessage message) {
		if(!message.isReplyMessage()) {
			// WoT only sends messages on its own for subscriptions, which Freechat does not use.
			Logger.warning(this, "Unexpected message from WoT: " + describe(message));
			return FCPPluginMessage.constructErrorReply(message, "NotSupported",
				"Freechat does not handle messages from WoT");
		}
		Request<?> request;
		synchronized(lock) {
			request = requests.get(message.identifier);
			if(request != null) {
				remove(request);
			} else if(timedOut.remove(message.identifier)) {
				if(timedOut.isEmpty())
					Logger.normal(this, "WoT replied to the requests which timed out");
			}
		}
		if(request == null) {
			// Timed out, or terminated meanwhile.
			Logger.normal(this, "Ignoring a late reply from WoT: " + describe(message));
			return null;
		}
		request.complete(message);
		return null; // Replying to a reply is not allowed.
	}

	/** Describes a message for the logs without its params, unlike its toString(): the reply
	 *  to GetOwnIdentities holds the insert URIs, which are secret. */
	private static String describe(FCPPluginMessage message) {
		return (message.params != null ? message.params.get("Message") : null)
			+ " (identifier " + message.identifier + ", success " + message.success + ")";
	}

	/** A monotonic clock, in milliseconds: the timeouts must not follow changes of the date. */
	private static long now() {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
	}
}
