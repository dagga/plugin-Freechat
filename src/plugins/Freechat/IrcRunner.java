/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import java.io.IOException;
import java.util.function.Supplier;

import freenet.support.Logger;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.irc.IrcServer;
import plugins.Freechat.ui.IrcStatus;

/**
 * Runs the local IRC server of the plugin, on the loopback address and without a password, and
 * tells how it runs: the web pages show its {@link IrcStatus}, and know nothing else of it.
 *
 * If the port cannot be opened, for example because another IRC server uses it, Freechat runs
 * without IRC, and the status says why.
 */
final class IrcRunner implements Supplier<IrcStatus> {

	private final ChatService service;
	private final int port;
	/** The server which runs, or null. Guarded by this. */
	private IrcServer server;
	/** Set by {@link #stop()}, after which nothing starts again. Guarded by this. */
	private boolean stopped = false;
	private volatile IrcStatus status = IrcStatus.stopped();

	/**
	 * @param port The TCP port, from 1 to 65535.
	 */
	IrcRunner(ChatService service, int port) {
		if(service == null)
			throw new NullPointerException();
		if(port < 1 || port > 65535)
			throw new IllegalArgumentException("Invalid port: " + port);
		this.service = service;
		this.port = port;
	}

	/**
	 * Starts the server. If its port cannot be opened, it logs why, which the status tells as
	 * well. Does nothing if it runs already or was stopped.
	 */
	synchronized void start() {
		if(server != null || stopped)
			return;
		IrcServer candidate = new IrcServer(service, port, null);
		try {
			candidate.start();
		} catch(IOException e) {
			// start() opened nothing then: there is nothing to stop.
			status = IrcStatus.failed(port, reason(e));
			Logger.error(this, "Freechat cannot open the IRC port " + port
				+ " on the loopback address (" + e + "); it runs without its IRC server");
			return;
		}
		server = candidate;
		status = IrcStatus.running(candidate.getAddress().getHostAddress(),
			candidate.getPort());
	}

	/**
	 * Stops the server, which leaves no room, and for good: {@link #start()} does nothing
	 * afterwards. Does nothing if it does not run.
	 */
	synchronized void stop() {
		stopped = true;
		IrcServer running = server;
		server = null;
		status = IrcStatus.stopped();
		if(running != null)
			running.stop();
	}

	/** @return How the server runs now. Never blocks, even while it starts or stops. */
	@Override public IrcStatus get() {
		return status;
	}

	/** @return What the system said of a port which cannot be opened, for the user. */
	static String reason(IOException e) {
		String message = e.getMessage();
		return message != null && !message.isEmpty() ? message : e.getClass().getSimpleName();
	}
}
