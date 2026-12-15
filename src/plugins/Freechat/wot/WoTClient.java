/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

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
 * arrive in a thread of fred, so no thread waits for WoT, which can stay busy for minutes while
 * it computes scores. One connection is kept, since fred closes it when it is garbage
 * collected, and opened again when WoT was unloaded or reloaded: a connection keeps sending to
 * the WoT it was opened to, even after it was unloaded.
 *
 * <h1>Results</h1>
 * Each request returns at once a {@link CompletableFuture}. It completes with the result, or
 * fails with a {@link WoTException} whose {@link WoTException.Kind} says why: WoT is not loaded,
 * it replied with an error, it did not reply within the timeout, and so on. A request never
 * blocks the caller. The callbacks of the future run in the thread which completes it, a thread
 * of fred or the timeout thread of this class: they must not block, else use the async methods
 * of the future with an executor.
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
	private interface ReplyParser<T> {
		T parse(SimpleFieldSet params) throws WoTException;
	}

	/** A request sent to WoT whose reply has not arrived yet. */
	private static final class Request<T> {
		final String message;
		final String expectedReply;
		final ReplyParser<T> parser;
		/** The identity which the request is about, null if none. */
		final String identityID;
		/** The own identity of the request, null if none. */
		final String ownIdentityID;
		final CompletableFuture<T> result = new CompletableFuture<T>();
		/** Null until scheduled, see {@link WoTClient#send(SimpleFieldSet, String,
		 *  ReplyParser)}. */
		volatile ScheduledFuture<?> timeout;

		Request(String message, String expectedReply, ReplyParser<T> parser, String identityID,
				String ownIdentityID) {
			this.message = message;
			this.expectedReply = expectedReply;
			this.parser = parser;
			this.identityID = identityID;
			this.ownIdentityID = ownIdentityID;
		}

		void complete(FCPPluginMessage reply) {
			cancelTimeout();
			try {
				SimpleFieldSet params =
					WoTReplyParser.checkReply(message, expectedReply, identityID,
						ownIdentityID, reply);
				result.complete(parser.parse(params));
			} catch(WoTException e) {
				result.completeExceptionally(e);
			} catch(RuntimeException e) {
				result.completeExceptionally(new WoTException(WoTException.Kind.BAD_REPLY,
					"Cannot parse the reply to " + message, e));
			}
		}

		void fail(WoTException e) {
			cancelTimeout();
			result.completeExceptionally(e);
		}

		private void cancelTimeout() {
			ScheduledFuture<?> t = timeout;
			if(t != null)
				t.cancel(false);
		}
	}

	private final Connector connector;
	private final long timeoutMillis;

	/** Fails the requests which WoT did not answer in time. A thread of our own: fred's Ticker
	 *  would tie the tests to a node. */
	private final ScheduledThreadPoolExecutor timeouts;

	/** Key: the identifier of the FCP message of the request. */
	private final ConcurrentHashMap<String, Request<?>> requests =
		new ConcurrentHashMap<String, Request<?>>();

	private final ClientSideFCPMessageHandler handler = new ClientSideFCPMessageHandler() {
		@Override
		public FCPPluginMessage handlePluginFCPMessage(FCPPluginConnection connection,
				FCPPluginMessage message) {
			return onMessage(message);
		}
	};

	/** Protects {@link #connection} and {@link #connectedWoT}. */
	private final Object connectionLock = new Object();
	/** Null if there is none. */
	private FCPPluginConnection connection;
	/** The WoT which {@link #connection} was opened to. Weak, not to keep an unloaded WoT in
	 *  memory. */
	private WeakReference<Object> connectedWoT;

	private volatile boolean terminated;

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
		}, timeoutMillis);
	}

	WoTClient(Connector connector, long timeoutMillis) {
		if(connector == null)
			throw new NullPointerException();
		if(timeoutMillis <= 0)
			throw new IllegalArgumentException("timeoutMillis must be positive");
		this.connector = connector;
		this.timeoutMillis = timeoutMillis;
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
		return send(params, "OwnIdentities", null, null,
				new ReplyParser<List<OwnIdentity>>() {
			@Override
			public List<OwnIdentity> parse(SimpleFieldSet reply) throws WoTException {
				return WoTReplyParser.parseOwnIdentities(reply);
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
		return send(params, "ContextAdded", null, ownIdentityID, new ReplyParser<Void>() {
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
		return send(params, "Identities", null, ownIdentityID,
				new ReplyParser<List<Identity>>() {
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
				return members;
			}
		});
	}

	/**
	 * Gets one identity, with its Score from the given own identity, for example one read in
	 * the "Seen" entries of an edition (protocol, section 6.1). It may be any identity: use
	 * {@link Identity#isAcceptedMember()} to know whether Freechat may follow it. WoT message
	 * "GetIdentity".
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
		return send(params, "Identity", identityID, ownIdentityID,
				new ReplyParser<Identity>() {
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
		terminated = true;
		synchronized(connectionLock) {
			connection = null;
			connectedWoT = null;
		}
		timeouts.shutdownNow();
		for(String identifier : requests.keySet()) {
			Request<?> request = requests.remove(identifier);
			if(request != null) {
				request.fail(new WoTException(WoTException.Kind.TERMINATED,
					request.message + " was not answered before the termination"));
			}
		}
	}

	/** The number of requests waiting for their reply. For the tests. */
	int getPendingRequestCount() {
		return requests.size();
	}

	/**
	 * Whether an ID can be sent to WoT. It may still be unknown there: this only refuses what
	 * would break the FCP message, since SimpleFieldSet throws on a line feed. An edition may
	 * carry any text in its "Seen" entries.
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
		CompletableFuture<T> result = new CompletableFuture<T>();
		result.completeExceptionally(new WoTException(kind, "Not sending " + message
			+ ": invalid identity ID"));
		return result;
	}

	/**
	 * Sends a request to WoT. Does not wait.
	 *
	 * @param expectedReply The "Message" of the reply of WoT on success.
	 * @param identityID The identity which the request is about, null if none.
	 * @param ownIdentityID The own identity of the request, null if none.
	 */
	private <T> CompletableFuture<T> send(SimpleFieldSet params, String expectedReply,
			String identityID, String ownIdentityID, ReplyParser<T> parser) {
		final Request<T> request = new Request<T>(params.get("Message"), expectedReply, parser,
			identityID, ownIdentityID);
		if(terminated) {
			request.fail(new WoTException(WoTException.Kind.TERMINATED,
				"Not sending " + request.message + ": terminated"));
			return request.result;
		}

		final FCPPluginConnection c;
		try {
			c = getConnection();
		} catch(WoTException e) {
			request.fail(e);
			return request.result;
		}

		FCPPluginMessage message = FCPPluginMessage.construct(params, null);
		final String identifier = message.identifier;
		// Before sending: the reply may arrive before send() returns.
		requests.put(identifier, request);
		try {
			request.timeout = timeouts.schedule(new Runnable() {
				@Override
				public void run() {
					onTimeout(identifier, request);
				}
			}, timeoutMillis, TimeUnit.MILLISECONDS);
		} catch(RejectedExecutionException e) {
			// terminate() shut the executor down meanwhile.
			if(requests.remove(identifier, request)) {
				request.fail(new WoTException(WoTException.Kind.TERMINATED,
					"Not sending " + request.message + ": terminated"));
			}
			return request.result;
		}

		try {
			c.send(message);
		} catch(IOException e) {
			// fred: the connection is dead for ever, usually because WoT was unloaded.
			Logger.warning(this, "Sending " + request.message + " to WoT failed", e);
			disconnect(c);
			if(requests.remove(identifier, request)) {
				request.fail(new WoTException(WoTException.Kind.DISCONNECTED,
					"Sending " + request.message + " failed", e));
			}
		}
		return request.result;
	}

	/**
	 * Returns the connection to WoT, after opening a new one if there is none or if WoT was
	 * reloaded since. The requests sent on a replaced connection are left to their reply or
	 * their timeout.
	 *
	 * @throws WoTException {@link WoTException.Kind#NOT_LOADED} if WoT is not loaded.
	 */
	private FCPPluginConnection getConnection() throws WoTException {
		synchronized(connectionLock) {
			try {
				Object wot = connector.getLoadedWoT();
				if(connection == null || connectedWoT.get() != wot) {
					if(connection != null)
						Logger.normal(this, "WoT was reloaded, connecting again");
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
	}

	/** Drops the given connection, unless it was replaced already. */
	private void disconnect(FCPPluginConnection c) {
		synchronized(connectionLock) {
			if(connection == c) {
				connection = null;
				connectedWoT = null;
			}
		}
	}

	private void onTimeout(String identifier, Request<?> request) {
		if(requests.remove(identifier, request)) {
			Logger.warning(this, "WoT did not reply to " + request.message + " within "
				+ timeoutMillis + " ms");
			request.fail(new WoTException(WoTException.Kind.TIMEOUT, "WoT did not reply to "
				+ request.message + " within " + timeoutMillis + " ms"));
		}
	}

	/** Handles a message from WoT, in a thread of fred. */
	private FCPPluginMessage onMessage(FCPPluginMessage message) {
		if(!message.isReplyMessage()) {
			// WoT only sends messages on its own for subscriptions, which Freechat does not use.
			Logger.warning(this, "Unexpected message from WoT: " + describe(message));
			return FCPPluginMessage.constructErrorReply(message, "NotSupported",
				"Freechat does not handle messages from WoT");
		}
		Request<?> request = requests.remove(message.identifier);
		if(request == null) {
			// Timed out or terminated meanwhile.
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
}
