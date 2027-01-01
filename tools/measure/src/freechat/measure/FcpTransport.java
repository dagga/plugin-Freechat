/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.transport.Cancellable;

/**
 * One FCP connection to one node. Its inserts and requests have the same settings as those of
 * {@code FredEditionInserter} and {@code FredEditionFetcher}, as far as FCP has them.
 *
 * <h3>No request is left behind</h3>
 * Every request has {@code Persistence=connection} and is not global: fred cancels it when the
 * connection closes ({@code ClientRequest.onLostConnection}), even if this program is killed.
 * {@link #close()} does not rely on that alone: it removes every request still running, and waits
 * until the node confirmed each one before it disconnects.
 */
final class FcpTransport implements Transport, Closeable {

	/** How long the node may take to answer the hello and the requests about its peers. */
	private static final long ANSWER_TIMEOUT = TimeUnit.SECONDS.toMillis(30);

	/** How long {@link #close()} waits for the node to confirm the removals. */
	private static final long CLOSE_TIMEOUT = TimeUnit.SECONDS.toMillis(15);

	/** Told when the connection ends although nobody closed it. Any thread. */
	interface LossListener {
		void onLost(String reason);
	}

	private final EngineExecutor executor;
	private final LossListener lossListener;
	private final Socket socket;
	private final OutputStream out;

	/** Two clients with the same name disconnect each other in fred, so the names are random. */
	private final String prefix = "measure-" + UUID.randomUUID();

	private final CountDownLatch hello = new CountDownLatch(1);

	/** Guarded by this. */
	private final Map<String, Callback> running = new HashMap<String, Callback>();
	private final Map<String, Query> queries = new HashMap<String, Query>();
	private long nextId = 0;
	private boolean closing = false;
	private boolean ended = false;

	/** A question to the node itself, not to the network. */
	private static final class Query {
		final List<FcpMessage> replies = new ArrayList<FcpMessage>();
		boolean done = false;
	}

	/** Connects, and waits for the hello of the node. */
	FcpTransport(InetSocketAddress address, EngineExecutor executor, LossListener lossListener)
			throws IOException {
		this.executor = executor;
		this.lossListener = lossListener;
		socket = new Socket();
		boolean connected = false;
		try {
			socket.connect(address, (int)ANSWER_TIMEOUT);
			socket.setTcpNoDelay(true);
			out = socket.getOutputStream();
			final InputStream in = new BufferedInputStream(socket.getInputStream());
			Thread reader = new Thread(new Runnable() {
				@Override public void run() {
					readAll(in);
				}
			}, "FCP " + address);
			reader.setDaemon(true);
			reader.start();
			send(new FcpMessage("ClientHello").put("Name", prefix).put("ExpectedVersion", "2.0"));
			if(!await(hello) || isEnded())
				throw new IOException("No hello from " + address + ": not an FCP port?");
			connected = true;
		} finally {
			if(!connected)
				socket.close();
		}
	}

	private static boolean await(CountDownLatch latch) throws IOException {
		try {
			return latch.await(ANSWER_TIMEOUT, TimeUnit.MILLISECONDS);
		} catch(InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted");
		}
	}

	private synchronized boolean isEnded() {
		return ended;
	}

	// Requests -------------------------------------------------------------------------------

	@Override public Cancellable insert(String insertURI, byte[] data, Callback callback) {
		// Without a content type, and not compressed: 1024 bytes then fit in the single SSK
		// block, and fred makes neither metadata nor a CHK.
		return start(new FcpMessage("ClientPut")
			.put("URI", insertURI)
			.put("Verbosity", 0)
			.put("MaxRetries", 10) // The default of the node API, which Freechat uses; FCP's is 0.
			.put("ExtraInsertsSingleBlock", 2) // Likewise.
			.put("PriorityClass", 1)
			.put("Persistence", "connection")
			.put("Global", false)
			.put("RealTimeFlag", true)
			.put("DontCompress", true)
			.put("IgnoreUSKDatehints", true)
			.put("UploadFrom", "direct")
			.setData(data), callback);
	}

	@Override public Cancellable fetch(String requestURI, FetchKind kind, Callback callback) {
		return start(new FcpMessage("ClientGet")
			.put("URI", requestURI)
			.put("Verbosity", 0)
			.put("MaxRetries", 0)
			.put("MaxSize", kind.maxSize)
			.put("MaxTempSize", kind.maxSize)
			.put("PriorityClass", kind.priority)
			.put("Persistence", "connection")
			.put("Global", false)
			.put("RealTimeFlag", kind.realTime)
			.put("IgnoreDS", false) // The offered editions are found in the datastore.
			.put("DSOnly", kind == FetchKind.LOCAL_EDITION)
			.put("ReturnType", "direct"), callback);
	}

	private Cancellable start(FcpMessage message, Callback callback) {
		final String id;
		synchronized(this) {
			id = prefix + "-" + nextId++;
			if(closing || ended)
				return new Cancellable() {
					@Override public void cancel() {}
				};
			running.put(id, callback);
		}
		message.put("Identifier", id);
		sendOrLose(message);
		return new Cancellable() {
			@Override public void cancel() {
				synchronized(FcpTransport.this) {
					if(!running.containsKey(id))
						return;
				}
				sendOrLose(remove(id));
			}
		};
	}

	private static FcpMessage remove(String id) {
		return new FcpMessage("RemoveRequest").put("Identifier", id).put("Global", false);
	}

	/** @return The number of inserts and requests which the node still runs. */
	synchronized int runningCount() {
		return running.size();
	}

	// Peers ----------------------------------------------------------------------------------

	/**
	 * The public identities of the node, darknet and opennet: the only field kept of its
	 * references.
	 *
	 * @throws IOException Among others if the node does not give this client full access.
	 */
	List<String> getIdentities() throws IOException {
		List<String> identities = new ArrayList<String>();
		for(boolean opennet : new boolean[] { false, true }) {
			for(FcpMessage reply : ask(new FcpMessage("GetNode")
					.put("GiveOpennetRef", opennet)
					.put("WithPrivate", false)
					.put("WithVolatile", false)))
				addIdentity(reply, identities);
		}
		return identities;
	}

	/** The identities of the peers of the node, connected or not. */
	List<String> getPeerIdentities() throws IOException {
		List<String> identities = new ArrayList<String>();
		for(FcpMessage reply : ask(new FcpMessage("ListPeers")
				.put("WithMetadata", false)
				.put("WithVolatile", false)))
			addIdentity(reply, identities);
		return identities;
	}

	private static void addIdentity(FcpMessage reply, List<String> identities) {
		String identity = reply.get("identity");
		if(identity != null)
			identities.add(identity);
	}

	private List<FcpMessage> ask(FcpMessage message) throws IOException {
		Query query = new Query();
		String id;
		synchronized(this) {
			id = prefix + "-" + nextId++;
			queries.put(id, query);
		}
		send(message.put("Identifier", id));
		long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ANSWER_TIMEOUT);
		synchronized(this) {
			try {
				while(!query.done && !ended && end - System.nanoTime() > 0)
					wait(100);
			} catch(InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("Interrupted");
			} finally {
				queries.remove(id);
			}
			if(!query.done)
				throw new IOException("No answer to " + message.name);
		}
		for(FcpMessage reply : query.replies) {
			if(reply.name.equals("ProtocolError"))
				throw new IOException(message.name + " refused: "
					+ reply.get("CodeDescription"));
		}
		return query.replies;
	}

	// Connection -----------------------------------------------------------------------------

	private void send(FcpMessage message) throws IOException {
		synchronized(out) {
			message.writeTo(out);
		}
	}

	private void sendOrLose(FcpMessage message) {
		try {
			send(message);
		} catch(IOException e) {
			lost(e.toString());
		}
	}

	private void readAll(InputStream in) {
		String reason = "The node closed the connection";
		try {
			while(true) {
				FcpMessage message = FcpMessage.readFrom(in);
				if(message == null)
					break;
				receive(message);
			}
		} catch(IOException e) {
			reason = e.toString();
		}
		lost(reason);
	}

	private void lost(String reason) {
		boolean tell;
		synchronized(this) {
			tell = !closing && !ended;
			ended = true;
			// Fred cancelled them when the connection ended.
			running.clear();
			notifyAll();
		}
		hello.countDown();
		if(tell)
			lossListener.onLost(reason);
	}

	private void receive(FcpMessage message) {
		String id = message.get("Identifier");
		synchronized(this) {
			Query query = queries.get(id);
			if(query != null) {
				query.replies.add(message);
				query.done = !message.name.equals("Peer");
				notifyAll();
				return;
			}
		}
		switch(message.name) {
		case "NodeHello":
			hello.countDown();
			break;
		case "PutSuccessful":
			finish(id, new Outcome(Outcome.SUCCESS, false, null));
			break;
		case "AllData":
			finish(id, new Outcome(Outcome.SUCCESS, false, message.getData()));
			break;
		case "PutFailed":
		case "GetFailed":
			finish(id, new Outcome(message.getInt("Code", Outcome.REFUSED),
				"true".equals(message.get("Fatal")), null));
			break;
		case "ProtocolError":
		case "IdentifierCollision":
			if(id != null) {
				System.err.println("Refused by the node: " + message.name + " "
					+ message.get("CodeDescription") + " " + message.get("ExtraDescription"));
				finish(id, new Outcome(Outcome.REFUSED, true, null));
			}
			break;
		case "PersistentRequestRemoved":
			// After the PutFailed or GetFailed of the cancellation, which usually came first.
			finish(id, new Outcome(Outcome.GET_CANCELLED, true, null));
			break;
		default:
			// DataFound, which AllData follows, URIGenerated, and others which do not matter.
		}
	}

	private void finish(String id, final Outcome outcome) {
		final Callback callback;
		synchronized(this) {
			callback = running.remove(id);
			notifyAll();
		}
		if(callback == null)
			return;
		executor.execute(new Runnable() {
			@Override public void run() {
				callback.onDone(outcome);
			}
		});
	}

	/**
	 * Removes every insert and request still running, waits for the node to confirm, and
	 * disconnects. The callbacks may still be called with the cancellations.
	 */
	@Override public void close() throws IOException {
		List<String> ids;
		synchronized(this) {
			if(closing)
				return;
			closing = true;
			ids = new ArrayList<String>(running.keySet());
		}
		try {
			for(String id : ids)
				send(remove(id));
			long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLOSE_TIMEOUT);
			synchronized(this) {
				while(!running.isEmpty() && !ended && end - System.nanoTime() > 0)
					wait(100);
				if(!running.isEmpty())
					System.err.println("The node did not confirm the removal of " + running.size()
						+ " requests: it cancels them as the connection closes.");
			}
			if(!isEnded())
				send(new FcpMessage("Disconnect"));
		} catch(IOException e) {
			// The connection is lost already, and fred cancelled the requests with it.
			System.err.println("While disconnecting: " + e);
		} catch(InterruptedException e) {
			Thread.currentThread().interrupt();
		} finally {
			socket.close();
		}
	}
}
