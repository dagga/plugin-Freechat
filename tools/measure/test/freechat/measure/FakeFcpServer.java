/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import freenet.client.FetchException;
import freenet.client.FetchException.FetchExceptionMode;
import freenet.client.InsertException;
import freenet.client.InsertException.InsertExceptionMode;
import freenet.clients.fcp.AllDataMessage;
import freenet.clients.fcp.ClientGetMessage;
import freenet.clients.fcp.ClientPutMessage;
import freenet.clients.fcp.DataFoundMessage;
import freenet.clients.fcp.EndListPeersMessage;
import freenet.clients.fcp.FCPMessage;
import freenet.clients.fcp.GetFailedMessage;
import freenet.clients.fcp.PersistentRequestRemovedMessage;
import freenet.clients.fcp.PutFailedMessage;
import freenet.clients.fcp.PutSuccessfulMessage;
import freenet.support.SimpleFieldSet;
import freenet.support.io.ArrayBucket;
import freenet.support.io.LineReadingInputStream;

/**
 * A node which only speaks FCP, on a free port of the loopback interface. It parses what the tool
 * sends with the classes of fred, as {@code FCPConnectionInputHandler} does, and writes its
 * answers with them: what fred refuses, or never sends, fails the tests.
 */
final class FakeFcpServer implements Closeable {

	/** What the nodes of a test share: the inserted blocks, by the key of
	 *  {@link SimulatedNetwork#keyOf(String)}. */
	static final class Network {
		final Map<String, byte[]> blocks = new ConcurrentHashMap<String, byte[]>();
		/** How long after the start of its insert a block can be fetched, and the insert ends. */
		volatile long receptionDelay = 30;
		volatile long insertDelay = 60;
	}

	private final Network network;
	private final String identity;
	private final ServerSocket server;
	private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
	private final List<Socket> sockets = Collections.synchronizedList(new ArrayList<Socket>());

	/** The identities of the peers, or null if the node does not give full access. */
	volatile List<String> peers = Collections.emptyList();

	/** What was received, for the checks of the tests. */
	final List<SimpleFieldSet> puts =
		Collections.synchronizedList(new ArrayList<SimpleFieldSet>());
	final List<SimpleFieldSet> gets =
		Collections.synchronizedList(new ArrayList<SimpleFieldSet>());
	final List<String> errors = Collections.synchronizedList(new ArrayList<String>());
	final Set<String> running = Collections.synchronizedSet(new HashSet<String>());
	volatile int removals = 0;
	/** How many requests ran when a client disconnected, or -1. */
	volatile int runningAtDisconnect = -1;

	FakeFcpServer(Network network, String identity) throws IOException {
		this.network = network;
		this.identity = identity;
		server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
		thread(new Runnable() {
			@Override public void run() {
				try {
					while(true) {
						final Socket socket = server.accept();
						sockets.add(socket);
						thread(new Runnable() {
							@Override public void run() {
								serve(socket);
							}
						});
					}
				} catch(IOException e) {
					// Closed.
				}
			}
		});
	}

	private static void thread(Runnable job) {
		Thread thread = new Thread(job, "Fake FCP server");
		thread.setDaemon(true);
		thread.start();
	}

	InetSocketAddress getAddress() {
		return new InetSocketAddress(server.getInetAddress(), server.getLocalPort());
	}

	int getConnectionCount() {
		return sockets.size();
	}

	/** Ends the connections without a word, as a node which crashes. */
	void dropConnections() throws IOException {
		for(Socket socket : new ArrayList<Socket>(sockets))
			socket.close();
	}

	private void serve(Socket socket) {
		try {
			OutputStream out = socket.getOutputStream();
			InputStream in = new BufferedInputStream(socket.getInputStream());
			LineReadingInputStream lines = new LineReadingInputStream(in);
			boolean first = true;
			while(true) {
				String type = lines.readLine(128, 128, true);
				if(type == null)
					break;
				SimpleFieldSet fields = new SimpleFieldSet(lines, 4096, 128, true, true, true);
				String id = fields.get("Identifier");
				FCPMessage message = FCPMessage.create(type, fields, null, null);
				if(first != type.equals("ClientHello"))
					errors.add("Unexpected " + type);
				first = false;
				if(type.equals("ClientHello")) {
					// The NodeHelloMessage of fred needs a running node.
					write(out, "NodeHello\nFCPVersion=2.0\nNode=Fred\nEndMessage\n");
				} else if(message instanceof ClientPutMessage) {
					byte[] data = new byte[Integer.parseInt(fields.get("DataLength"))];
					new DataInputStream(lines).readFully(data);
					puts.add(fields);
					put(out, id, SimulatedNetwork.keyOf(fields.get("URI")), data);
				} else if(message instanceof ClientGetMessage) {
					gets.add(fields);
					get(out, id, SimulatedNetwork.keyOf(fields.get("URI")));
				} else if(type.equals("RemoveRequest")) {
					remove(out, id);
				} else if(type.equals("GetNode")) {
					if(peers == null)
						write(out, "ProtocolError\nCode=24\nCodeDescription=Access denied\n"
							+ "Identifier=" + id + "\nEndMessage\n");
					else
						write(out, "NodeData\nidentity=" + identity + "\nIdentifier=" + id
							+ "\nEndMessage\n");
				} else if(type.equals("ListPeers")) {
					for(String peer : peers)
						write(out, "Peer\nidentity=" + peer + "\nIdentifier=" + id
							+ "\nEndMessage\n");
					send(out, new EndListPeersMessage(id));
				} else if(type.equals("Disconnect")) {
					runningAtDisconnect = running.size();
					socket.close();
					return;
				} else
					errors.add("Unexpected " + type);
			}
		} catch(IOException e) {
			// The client or the test closed the connection.
		} catch(Exception e) {
			errors.add(e.toString());
		}
	}

	private void put(final OutputStream out, final String id, final String key,
			final byte[] data) {
		running.add(id);
		timer.schedule(new Runnable() {
			@Override public void run() {
				byte[] old = network.blocks.putIfAbsent(key, data);
				if(old != null && !Arrays.equals(old, data))
					errors.add("Collision at " + key);
			}
		}, network.receptionDelay, TimeUnit.MILLISECONDS);
		later(network.insertDelay, out, id, new Reply() {
			@Override public void write() throws IOException {
				send(out, new PutSuccessfulMessage(id, false, null, 1, 2));
			}
		});
	}

	private void get(final OutputStream out, final String id, final String key) {
		running.add(id);
		later(2, out, id, new Reply() {
			@Override public void write() throws IOException {
				byte[] data = network.blocks.get(key);
				if(data == null) {
					send(out, new GetFailedMessage(new FetchException(gets.size() % 2 == 0
						? FetchExceptionMode.RECENTLY_FAILED : FetchExceptionMode.DATA_NOT_FOUND),
						id, false));
				} else {
					send(out, new DataFoundMessage(data.length, null, id, false, 1, 2));
					send(out, new AllDataMessage(new ArrayBucket(data), id, false, 1, 2, null));
				}
			}
		});
	}

	/** As ClientPutBase.requestWasRemoved(). */
	private void remove(OutputStream out, String id) throws IOException {
		removals++;
		if(running.remove(id)) {
			send(out, new PutFailedMessage(new InsertException(InsertExceptionMode.CANCELLED), id,
				false));
			send(out, new PersistentRequestRemovedMessage(id, false));
		}
	}

	private interface Reply {
		void write() throws IOException;
	}

	private void later(long delay, OutputStream out, final String id, final Reply reply) {
		timer.schedule(new Runnable() {
			@Override public void run() {
				if(!running.remove(id))
					return; // Removed.
				try {
					reply.write();
				} catch(IOException e) {
					// The client is gone.
				} catch(RuntimeException e) {
					errors.add(e.toString());
				}
			}
		}, delay, TimeUnit.MILLISECONDS);
	}

	private static void send(OutputStream out, FCPMessage message) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		message.send(bytes);
		synchronized(out) {
			out.write(bytes.toByteArray());
			out.flush();
		}
	}

	private static void write(OutputStream out, String text) throws IOException {
		synchronized(out) {
			out.write(text.getBytes(StandardCharsets.UTF_8));
			out.flush();
		}
	}

	@Override public void close() throws IOException {
		server.close();
		dropConnections();
		timer.shutdownNow();
	}
}
