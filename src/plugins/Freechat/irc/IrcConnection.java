/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import freenet.support.Logger;

/**
 * The socket of one IRC client and its two threads:
 * - the reader reads the client's lines, with {@link IrcLineReader}, and queues them;
 * - the worker runs the queued jobs one at a time: the client's commands, the events of the
 *   {@link plugins.Freechat.chat.ChatService} and the results of its futures. It is the only
 *   thread which touches the {@link IrcSession} and writes to the socket.
 *
 * The queue is bounded. The events are queued by the thread of the service, which must never
 * wait: when the queue is full, because the client does not read what it is sent and the
 * worker is stuck writing to it, the client is dropped instead.
 */
final class IrcConnection {

	private static final byte[] CRLF = {'\r', '\n'};

	private final IrcServer server;
	private final Socket socket;
	private final IrcServer.Limits limits;
	private final BlockingQueue<Runnable> jobs;
	private final OutputStream out;
	private final IrcSession session;
	private final Thread reader;
	private final Thread worker;
	private volatile boolean closed = false;

	/** Set by the worker once the client is registered: before, events are not queued. */
	private volatile boolean registered = false;

	/** Whether nothing came from the client for one ping interval: read by the worker only. */
	private boolean idle = false;

	IrcConnection(IrcServer server, Socket socket, int number) throws IOException {
		this.server = server;
		this.socket = socket;
		this.limits = server.getLimits();
		this.jobs = new ArrayBlockingQueue<Runnable>(limits.maxQueuedJobs);
		if(limits.sendBufferSize > 0)
			socket.setSendBufferSize(limits.sendBufferSize);
		socket.setTcpNoDelay(true);
		socket.setSoTimeout(limits.pingIntervalMillis);
		this.out = new BufferedOutputStream(socket.getOutputStream(), 16384);
		this.session = new IrcSession(this, server.getService(), server.getPassword(), limits);
		this.reader = new Thread(new Runnable() {
			@Override public void run() {
				read();
			}
		}, "Freechat IRC reader " + number);
		this.worker = new Thread(new Runnable() {
			@Override public void run() {
				work();
			}
		}, "Freechat IRC worker " + number);
		reader.setDaemon(true);
		worker.setDaemon(true);
	}

	void start() {
		worker.start();
		reader.start();
	}

	IrcSession getSession() {
		return session;
	}

	/** @return Whether the client is registered and gets the events of the service. */
	boolean isRegistered() {
		return registered && !closed;
	}

	/** Called by the session, on the worker, once the client is registered. */
	void setRegistered() {
		registered = true;
	}

	/**
	 * Queues a job for the worker, from any thread, without waiting. If the queue is full the
	 * client is dropped: it does not read what it is sent, or it floods the server.
	 */
	void post(Runnable job) {
		if(closed)
			return;
		if(!jobs.offer(job))
			closeNow("Too slow: more than " + limits.maxQueuedJobs + " events waiting");
	}

	// The reader

	private void read() {
		IrcLineReader lines;
		try {
			lines = new IrcLineReader(socket.getInputStream());
		} catch(IOException e) {
			closeNow(null);
			return;
		}
		while(!closed) {
			try {
				final String line = lines.readLine();
				if(line == null) {
					post(closeJob("Connection closed"));
					return;
				}
				post(new Runnable() {
					@Override public void run() {
						idle = false;
						IrcLine parsed = IrcLine.parse(line);
						if(parsed != null)
							session.handle(parsed);
					}
				});
			} catch(IrcLineReader.LineTooLongException e) {
				post(new Runnable() {
					@Override public void run() {
						session.lineTooLong();
					}
				});
			} catch(SocketTimeoutException e) {
				post(new Runnable() {
					@Override public void run() {
						onIdle();
					}
				});
			} catch(IOException e) {
				closeNow(null);
				return;
			}
		}
	}

	/** Nothing came from the client for one ping interval: on the worker. */
	private void onIdle() {
		if(!session.isRegistered()) {
			close("Registration timeout");
			return;
		}
		if(idle) {
			close("Ping timeout");
			return;
		}
		idle = true;
		session.ping();
	}

	private Runnable closeJob(final String reason) {
		return new Runnable() {
			@Override public void run() {
				close(reason);
			}
		};
	}

	// The worker

	private void work() {
		try {
			while(!closed) {
				Runnable job = jobs.poll();
				if(job == null) {
					flush();
					job = jobs.poll(1, TimeUnit.MINUTES);
					if(job == null)
						continue;
				}
				try {
					job.run();
				} catch(RuntimeException e) {
					Logger.error(this, "An IRC job failed", e);
				}
			}
		} catch(InterruptedException e) {
			// Closed by stop().
		} finally {
			closeNow(null);
		}
	}

	/** Writes a line, on the worker; it is sent at the latest when no job is left. */
	void send(String line) {
		if(closed)
			return;
		try {
			out.write(IrcLine.removeLineBreaks(line).getBytes(StandardCharsets.UTF_8));
			out.write(CRLF);
		} catch(IOException e) {
			closeNow(null);
		}
	}

	private void flush() {
		if(closed)
			return;
		try {
			out.flush();
		} catch(IOException e) {
			closeNow(null);
		}
	}

	/**
	 * Closes the connection from the worker: tells the client why with an ERROR line, then
	 * closes the socket.
	 */
	void close(String reason) {
		if(closed)
			return;
		send(IrcLine.format(null, "ERROR", "Closing link: " + reason));
		flush();
		closeNow(null);
	}

	/**
	 * Closes the connection from any thread, at once and without waiting: the socket, which
	 * wakes up the reader and a worker stuck writing, and the worker's wait for a job.
	 *
	 * @param reason Logged if not null.
	 */
	void closeNow(String reason) {
		synchronized(this) {
			if(closed)
				return;
			closed = true;
		}
		if(reason != null)
			Logger.normal(this, "Dropping an IRC client: " + reason);
		try {
			socket.close();
		} catch(IOException e) {
			// Closed anyway.
		}
		if(Thread.currentThread() != worker)
			worker.interrupt();
		server.removed(this);
	}

	boolean isClosed() {
		return closed;
	}

	/** Waits for both threads to end, at most until the given time of System.nanoTime(). */
	void join(long deadlineNanos) throws InterruptedException {
		for(Thread thread : new Thread[] {worker, reader}) {
			long left = deadlineNanos - System.nanoTime();
			if(left > 0)
				TimeUnit.NANOSECONDS.timedJoin(thread, left);
		}
	}
}
