/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import freenet.support.Logger;
import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.ChatTopic;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

/**
 * The local IRC server of Freechat, issue #8: any IRC client connected to it chats in the
 * Freechat rooms, each room being the channel {@code #room}. It uses only the
 * {@link ChatService}.
 *
 * It listens on the loopback address unless told otherwise, and may require a password. What
 * a client may cost is bounded: the connections, the length of a line, and the events waiting
 * for a client, beyond which a slow client is dropped rather than slowing the service down.
 * See {@link IrcSession} for the commands and how the rooms appear.
 *
 * {@link #start()} opens the port; {@link #stop()} closes it, closes every connection and
 * ends every thread, within about {@link Limits#stopWaitMillis}. The user stays in the rooms
 * when a client disconnects: Freechat stays present for as long as the node runs.
 */
public final class IrcServer {

	/** The usual port of IRC. */
	public static final int DEFAULT_PORT = 6667;

	/** Why the clients are closed when the plugin stops. */
	static final String STOPPING = "Freechat is stopping";

	/** What the server allows; the defaults suit a client of the local user. */
	static final class Limits {
		/** The most clients connected at once. */
		int maxConnections = 8;
		/** The most jobs waiting for a client's worker: events, commands, results. */
		int maxQueuedJobs = 4000;
		/** How long a client may say nothing before it is pinged, then dropped. */
		int pingIntervalMillis = 90 * 1000;
		/** The send buffer of the sockets, or 0 for the system's. */
		int sendBufferSize = 0;
		/** The most messages shown again when a client opens a channel. */
		int maxReplay = 100;
		/** How long {@link IrcServer#stop()} waits for the threads. */
		int stopWaitMillis = 5000;
	}

	private final ChatService service;
	private final InetAddress bindAddress;
	private final int port;
	private final String password;
	private final Limits limits;
	private final List<IrcConnection> connections = new CopyOnWriteArrayList<IrcConnection>();
	private final ChatListener listener = new Dispatcher();
	private ServerSocket serverSocket;
	private Thread acceptor;
	private volatile boolean stopped = false;
	/** Set once the service said it stops: the clients are told so and closed. */
	private volatile boolean serviceStopped = false;
	private int connectionNumber = 0;

	/**
	 * A server on the loopback address, which only the local user's programs can reach.
	 *
	 * @param port The TCP port, or 0 for any free one, see {@link #getPort()}.
	 * @param password The password which the clients must give with PASS, or null for none.
	 */
	public IrcServer(ChatService service, int port, String password) {
		this(service, InetAddress.getLoopbackAddress(), port, password);
	}

	/**
	 * @param bindAddress The address to listen on. Anything but a loopback address lets other
	 *     machines read and write as the user: only with a password, and on a trusted network.
	 * @param port The TCP port, or 0 for any free one, see {@link #getPort()}.
	 * @param password The password which the clients must give with PASS, or null for none.
	 */
	public IrcServer(ChatService service, InetAddress bindAddress, int port, String password) {
		this(service, bindAddress, port, password, new Limits());
	}

	IrcServer(ChatService service, InetAddress bindAddress, int port, String password,
			Limits limits) {
		if(service == null || bindAddress == null || limits == null)
			throw new NullPointerException();
		if(port < 0 || port > 65535)
			throw new IllegalArgumentException("Invalid port: " + port);
		this.service = service;
		this.bindAddress = bindAddress;
		this.port = port;
		this.password = password != null && !password.isEmpty() ? password : null;
		this.limits = limits;
	}

	/**
	 * Opens the port and starts accepting clients.
	 *
	 * @throws IOException If the port cannot be opened, for example if it is in use.
	 * @throws IllegalStateException If it was started or stopped already.
	 */
	public synchronized void start() throws IOException {
		if(serverSocket != null || stopped)
			throw new IllegalStateException("Started already");
		if(!bindAddress.isLoopbackAddress()) {
			Logger.warning(this, "The IRC server listens on " + bindAddress
				+ ", which is not a loopback address"
				+ (password == null ? ", without a password" : ""));
		}
		ServerSocket socket = new ServerSocket();
		try {
			socket.setReuseAddress(true);
			socket.bind(new InetSocketAddress(bindAddress, port), 16);
		} catch(IOException e) {
			socket.close();
			throw e;
		}
		serverSocket = socket;
		service.addListener(listener);
		acceptor = new Thread(new Runnable() {
			@Override public void run() {
				accept();
			}
		}, "Freechat IRC server");
		acceptor.setDaemon(true);
		acceptor.start();
		Logger.normal(this, "IRC server listening on " + bindAddress.getHostAddress() + ":"
			+ getPort());
	}

	/**
	 * Closes the port and every connection, and waits a short while for the threads to end.
	 * Does nothing if it is stopped already. Never leaves the rooms.
	 */
	public void stop() {
		ServerSocket socket;
		Thread acceptThread;
		synchronized(this) {
			if(stopped)
				return;
			stopped = true;
			socket = serverSocket;
			acceptThread = acceptor;
		}
		service.removeListener(listener);
		if(socket != null) {
			try {
				socket.close();
			} catch(IOException e) {
				// Closed anyway.
			}
		}
		List<IrcConnection> open = new ArrayList<IrcConnection>(connections);
		for(IrcConnection connection : open)
			connection.closeNow(null);
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.stopWaitMillis);
		boolean interrupted = false;
		try {
			if(acceptThread != null)
				TimeUnit.NANOSECONDS.timedJoin(acceptThread, deadline - System.nanoTime());
			for(IrcConnection connection : open)
				connection.join(deadline);
		} catch(InterruptedException e) {
			interrupted = true;
		}
		if(interrupted)
			Thread.currentThread().interrupt();
		Logger.normal(this, "IRC server stopped");
	}

	/** @return The port listened on, the one chosen if 0 was given, or -1 before start(). */
	public synchronized int getPort() {
		return serverSocket != null ? serverSocket.getLocalPort() : -1;
	}

	/** @return The number of clients connected. */
	public int getConnectionCount() {
		return connections.size();
	}

	ChatService getService() {
		return service;
	}

	String getPassword() {
		return password;
	}

	Limits getLimits() {
		return limits;
	}

	/** Called by a connection once it is closed. */
	void removed(IrcConnection connection) {
		connections.remove(connection);
	}

	private void accept() {
		ServerSocket socket;
		synchronized(this) {
			socket = serverSocket;
		}
		while(!stopped) {
			Socket client;
			try {
				client = socket.accept();
			} catch(IOException e) {
				if(!stopped)
					Logger.error(this, "The IRC server cannot accept clients any more", e);
				return;
			}
			try {
				if(serviceStopped) {
					refuse(client, STOPPING);
					continue;
				}
				if(connections.size() >= limits.maxConnections) {
					refuse(client, "Too many connections");
					continue;
				}
				IrcConnection connection = new IrcConnection(this, client, ++connectionNumber);
				connections.add(connection);
				// stop() may have run meanwhile: it closed the connections it saw.
				if(stopped) {
					connection.closeNow(null);
					return;
				}
				connection.start();
			} catch(IOException e) {
				refuse(client, null);
			}
		}
	}

	/** Tells a client why it is refused, in a line short enough not to block, and closes it. */
	private static void refuse(Socket client, String reason) {
		try {
			if(reason != null) {
				client.getOutputStream().write((IrcLine.format(null, "ERROR", reason) + "\r\n")
					.getBytes(StandardCharsets.UTF_8));
			}
		} catch(IOException e) {
			// Closed below.
		}
		try {
			client.close();
		} catch(IOException e) {
			// Closed anyway.
		}
	}

	/**
	 * Gives the events of the service to the registered clients' workers. It runs on the
	 * service's event thread, so it only queues them, see {@link IrcConnection#post}.
	 */
	private final class Dispatcher implements ChatListener {

		private void post(final long seq, final EventJob job) {
			for(IrcConnection connection : connections) {
				if(!connection.isRegistered())
					continue;
				final IrcSession session = connection.getSession();
				connection.post(() -> session.event(seq, () -> job.run(session)));
			}
		}

		@Override public void memberJoined(long seq, RoomName room, ChatMember member) {
			post(seq, session -> session.memberJoined(seq, room, member));
		}

		@Override public void memberLeft(long seq, RoomName room, ChatMember member,
				Departure departure) {
			post(seq, session -> session.memberLeft(seq, room, member, departure));
		}

		@Override public void memberRenamed(long seq, ChatMember previous, ChatMember member) {
			post(seq, session -> session.memberRenamed(seq, previous, member));
		}

		@Override public void messageAdded(long seq, ChatMessage message) {
			post(seq, session -> session.messageAdded(seq, message));
		}

		@Override public void messageUpdated(long seq, ChatMessage message) {
			post(seq, session -> session.messageUpdated(seq, message));
		}

		@Override public void topicChanged(long seq, RoomName room, ChatTopic topic) {
			post(seq, session -> session.topicChanged(seq, room, topic));
		}

		@Override public void roomJoined(long seq, RoomName room) {
			post(seq, session -> session.roomJoined(seq, room));
		}

		@Override public void roomLeft(long seq, RoomName room) {
			post(seq, session -> session.roomLeft(seq, room));
		}

		@Override public void ownPresenceChanged(long seq, RoomName room,
				RoomView.OwnPresence presence) {
			post(seq, session -> session.ownPresenceChanged(seq, room, presence));
		}

		@Override public void statusChanged(long seq, ChatStatus status) {
			post(seq, session -> session.statusChanged(seq, status));
		}

		@Override public void ignoreListChanged(long seq, Set<ChatMember> ignored) {
			post(seq, session -> session.ignoreListChanged(seq, ignored));
		}

		/** Closes every connection, registered or not, and refuses the next ones. */
		@Override public void serviceStopping(long seq) {
			serviceStopped = true;
			for(final IrcConnection connection : connections)
				connection.post(() -> connection.close(STOPPING));
		}
	}

	/** An event of the service, applied to a session on its worker. */
	interface EventJob {
		void run(IrcSession session);
	}
}
