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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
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
 * a client may cost is bounded: the connections, the length of a line, the time to register,
 * the events waiting for a client, beyond which a slow client is dropped rather than slowing
 * the service down, and the time a write to a client may take. See {@link IrcSession} for the
 * commands and how the rooms appear, and for what it does against web pages which send IRC
 * lines to the port.
 *
 * {@link #start()} opens the port; {@link #stop()} closes it, closes every connection and
 * ends every thread, within about {@link Limits#stopWaitMillis}. The user stays in the rooms
 * when a client disconnects: Freechat stays present for as long as the node runs.
 */
public final class IrcServer {

	/** Why the clients are closed when the plugin stops. */
	static final String STOPPING = "Freechat is stopping";

	/** What the server allows; the defaults suit a client of the local user. */
	static final class Limits {
		/** The most clients connected at once. */
		int maxConnections = 8;
		/** The most jobs waiting for a client's worker: events, commands, results. */
		int maxQueuedJobs = 4000;
		/**
		 * How long a registered client may send no line before it is pinged; it is dropped
		 * after twice as long.
		 */
		int pingIntervalMillis = 90 * 1000;
		/** How long after its connection a client must be registered, whatever it sends. */
		int registrationTimeoutMillis = 30 * 1000;
		/** The most lines a client may send before it is registered. */
		int maxLinesBeforeRegistration = 20;
		/** How long one write to a client may block before the client is dropped. */
		int writeTimeoutMillis = 30 * 1000;
		/** How often the timeouts are checked. */
		int tickMillis = 1000;
		/** How long every password check waits after a wrong password, for all clients. */
		int passwordFailureDelayMillis = 1000;
		/** The send buffer of the sockets, or 0 for the system's. */
		int sendBufferSize = 0;
		/**
		 * How old a message is on arrival, at least, for the client to be told its time: more
		 * than its time rounded down to the minute and a usual delivery explain.
		 */
		int lateMessageMillis = 3 * 60 * 1000;
		/** The most messages shown again when a client opens a channel. */
		int maxReplay = 100;
		/** How long {@link IrcServer#stop()} waits for the threads. */
		int stopWaitMillis = 5000;
		/**
		 * How long {@link IrcServer#stop(String)} lets the clients receive why they are closed,
		 * before it closes them at once.
		 */
		int closeWaitMillis = 1000;
	}

	private final ChatService service;
	private final InetAddress bindAddress;
	private final int port;
	/** The SHA-256 digest of the password, or null for none. */
	private final byte[] passwordDigest;
	private final Limits limits;
	private final List<IrcConnection> connections = new CopyOnWriteArrayList<IrcConnection>();
	private final ChatListener listener = new Dispatcher();
	private ServerSocket serverSocket;
	private Thread acceptor;
	/** Checks the timeouts of the connections, see {@link Limits#tickMillis}. */
	private ScheduledThreadPoolExecutor timer;
	/** When the last wrong password was given, in System.nanoTime(), or 0. */
	private long lastPasswordFailure = 0;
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
	 *     machines read and write as the user, so it requires a password; and IRC is not
	 *     encrypted: everything, the password included, goes in clear over the network. Only
	 *     on a trusted network.
	 * @param port The TCP port, or 0 for any free one, see {@link #getPort()}.
	 * @param password The password which the clients must give with PASS, or null for none.
	 * @throws IllegalArgumentException If the address is not a loopback one and there is no
	 *     password.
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
		this.passwordDigest = password != null && !password.isEmpty() ? digest(password) : null;
		if(passwordDigest == null && !bindAddress.isLoopbackAddress()) {
			throw new IllegalArgumentException("Listening on " + bindAddress
				+ ", which is not a loopback address, requires a password");
		}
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
				+ ", which is not a loopback address: its traffic is not encrypted");
		}
		ServerSocket socket = new ServerSocket();
		boolean started = false;
		try {
			socket.bind(new InetSocketAddress(bindAddress, port), 16);
			serverSocket = socket;
			startThreads();
			started = true;
		} finally {
			if(!started)
				undoStart(socket);
		}
		Logger.normal(this, "IRC server listening on " + bindAddress.getHostAddress() + ":"
			+ getPort());
	}

	/** Listens to the service and starts the timer and the thread which accepts the clients. */
	private void startThreads() {
		service.addListener(listener);
		timer = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
			@Override public Thread newThread(Runnable runnable) {
				Thread thread = new Thread(runnable, "Freechat IRC timer");
				thread.setDaemon(true);
				return thread;
			}
		});
		timer.setRemoveOnCancelPolicy(true);
		timer.scheduleWithFixedDelay(new Runnable() {
			@Override public void run() {
				long now = System.nanoTime();
				for(IrcConnection connection : connections)
					connection.tick(now);
			}
		}, limits.tickMillis, limits.tickMillis, TimeUnit.MILLISECONDS);
		acceptor = new Thread(new Runnable() {
			@Override public void run() {
				accept();
			}
		}, "Freechat IRC server");
		acceptor.setDaemon(true);
		acceptor.start();
	}

	/**
	 * Undoes a start which threw before its end, so that the port is free again: the acceptor,
	 * started last, never runs then.
	 */
	private void undoStart(ServerSocket socket) {
		if(timer != null)
			timer.shutdownNow();
		timer = null;
		acceptor = null;
		serverSocket = null;
		try {
			service.removeListener(listener);
		} catch(RuntimeException e) {
			Logger.error(this, "Cannot stop listening to the chat service", e);
		}
		try {
			socket.close();
		} catch(IOException e) {
			// Closed anyway.
		}
	}

	/**
	 * Closes the port and every connection, and waits a short while for the threads to end.
	 * Does nothing if it is stopped already. Never leaves the rooms.
	 */
	public void stop() {
		stop(null);
	}

	/**
	 * Closes the port, tells every client why it is closed with an ERROR line, waits at most
	 * {@link Limits#closeWaitMillis} for them to receive it, then stops as {@link #stop()}.
	 *
	 * @param reason Why, such as "Freechat's IRC settings changed", or null to close the
	 *     clients at once.
	 */
	public void stop(String reason) {
		ServerSocket socket;
		Thread acceptThread;
		ScheduledThreadPoolExecutor timerThread;
		synchronized(this) {
			if(stopped)
				return;
			stopped = true;
			socket = serverSocket;
			acceptThread = acceptor;
			timerThread = timer;
		}
		if(timerThread != null)
			timerThread.shutdownNow();
		try {
			service.removeListener(listener);
		} catch(RuntimeException e) {
			// The port must close all the same.
			Logger.error(this, "Cannot stop listening to the chat service", e);
		}
		if(socket != null) {
			try {
				socket.close();
			} catch(IOException e) {
				// Closed anyway.
			}
		}
		List<IrcConnection> open = new ArrayList<IrcConnection>(connections);
		boolean interrupted = false;
		if(reason != null)
			interrupted = closeWithReason(open, reason);
		for(IrcConnection connection : open)
			connection.closeNow(null);
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.stopWaitMillis);
		try {
			if(acceptThread != null)
				TimeUnit.NANOSECONDS.timedJoin(acceptThread, deadline - System.nanoTime());
			if(timerThread != null)
				timerThread.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			for(IrcConnection connection : open)
				connection.join(deadline);
		} catch(InterruptedException e) {
			interrupted = true;
		}
		if(interrupted)
			Thread.currentThread().interrupt();
		Logger.normal(this, "IRC server stopped");
	}

	/**
	 * Asks the workers of the connections to tell their client why it is closed, and to close
	 * it, after the lines queued before. Waits at most {@link Limits#closeWaitMillis} for them.
	 *
	 * @return Whether the thread was interrupted while it waited.
	 */
	private boolean closeWithReason(List<IrcConnection> open, final String reason) {
		for(final IrcConnection connection : open)
			connection.post(() -> connection.close(reason));
		long deadline = System.nanoTime()
			+ TimeUnit.MILLISECONDS.toNanos(limits.closeWaitMillis);
		try {
			for(IrcConnection connection : open)
				connection.join(deadline);
			return false;
		} catch(InterruptedException e) {
			return true;
		}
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

	/** @return The address listened on, or null before start(). */
	public synchronized InetAddress getAddress() {
		return serverSocket != null ? serverSocket.getInetAddress() : null;
	}

	boolean hasPassword() {
		return passwordDigest != null;
	}

	/**
	 * Compares the digests of the passwords, so that the time it takes tells nothing of the
	 * password or of its length.
	 */
	boolean checkPassword(String given) {
		return given != null && MessageDigest.isEqual(digest(given), passwordDigest);
	}

	/** @return How long a password check must still wait after a wrong password, in ms. */
	synchronized long passwordDelayMillis() {
		if(lastPasswordFailure == 0)
			return 0;
		long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastPasswordFailure);
		return Math.max(0, limits.passwordFailureDelayMillis - waited);
	}

	/** A client gave a wrong password: every check waits for a while. */
	synchronized void passwordFailed() {
		lastPasswordFailure = System.nanoTime();
		Logger.warning(this, "A client of the IRC server gave a wrong password");
	}

	private static byte[] digest(String password) {
		try {
			return MessageDigest.getInstance("SHA-256")
				.digest(password.getBytes(StandardCharsets.UTF_8));
		} catch(NoSuchAlgorithmException e) {
			throw new Error("Every Java has SHA-256", e);
		}
	}

	/** Runs a job after a delay, or never if the server is stopped. */
	void schedule(Runnable job, long delayMillis) {
		ScheduledThreadPoolExecutor timerThread;
		synchronized(this) {
			timerThread = timer;
		}
		try {
			if(timerThread != null)
				timerThread.schedule(job, delayMillis, TimeUnit.MILLISECONDS);
		} catch(RejectedExecutionException e) {
			// Stopped.
		}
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
				if(stopped || socket.isClosed())
					return;
				// For example too many open files: it may pass.
				Logger.error(this, "The IRC server could not accept a client", e);
				try {
					Thread.sleep(100);
				} catch(InterruptedException interrupted) {
					return;
				}
				continue;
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
