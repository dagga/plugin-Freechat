/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import java.io.IOException;
import java.util.function.Supplier;

import freenet.support.Logger;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.irc.IrcServer;
import plugins.Freechat.store.IrcSettings;
import plugins.Freechat.store.SettingsFile;
import plugins.Freechat.ui.IrcStatus;
import plugins.Freechat.ui.web.IrcSettingsControl;

/**
 * Runs the local IRC server of the plugin, on the loopback address and without a password, as
 * the {@link IrcSettings} which the user chooses say, and tells how it runs: the web pages show
 * its {@link IrcStatus} and change its settings, and know nothing else of it.
 *
 * If the port cannot be opened, for example because another IRC server uses it, Freechat runs
 * without IRC, and the status says why. New settings apply at once: the server stops and starts
 * again on its new port, without a restart of the plugin.
 */
final class IrcRunner implements Supplier<IrcStatus>, IrcSettingsControl {

	private final ChatService service;
	private final SettingsFile settingsFile;
	private volatile IrcSettings settings;
	/** The server which runs, or null. Guarded by this. */
	private IrcServer server;
	/** Whether {@link #start()} was called. Guarded by this. */
	private boolean started = false;
	/** Set by {@link #stop()}, after which nothing starts again. Guarded by this. */
	private boolean stopped = false;
	private volatile IrcStatus status = IrcStatus.stopped();

	/** @param settingsFile Where the settings are read now, and saved when they change. */
	IrcRunner(ChatService service, SettingsFile settingsFile) {
		if(service == null || settingsFile == null)
			throw new NullPointerException();
		this.service = service;
		this.settingsFile = settingsFile;
		this.settings = settingsFile.readIrc();
	}

	/**
	 * Starts the server if the settings say so. If its port cannot be opened, it logs why, which
	 * the status tells as well. Does nothing if it was started or stopped already.
	 */
	synchronized void start() {
		if(started || stopped)
			return;
		started = true;
		apply(settings);
	}

	/**
	 * Saves the settings, then applies them at once, unless the server is not started yet or
	 * was stopped: they apply at the next start then. If the server runs already as they say,
	 * it goes on, and its clients stay connected; otherwise it stops, which disconnects its
	 * clients, and starts again if they say so. If its port could not be opened before, it tries
	 * again.
	 *
	 * @throws IOException If the settings cannot be saved; nothing changed then.
	 */
	@Override public synchronized void setIrcSettings(IrcSettings changed) throws IOException {
		if(changed == null)
			throw new NullPointerException();
		settingsFile.writeIrc(changed);
		IrcSettings previous = settings;
		settings = changed;
		if(!started || stopped)
			return;
		if(server != null && changed.equals(previous))
			return;
		stopServer();
		apply(changed);
	}

	@Override public IrcSettings getIrcSettings() {
		return settings;
	}

	/** Starts the server, which does not run, if the settings say so. */
	private void apply(IrcSettings applied) {
		if(!applied.isEnabled()) {
			status = IrcStatus.disabled();
			Logger.normal(this, "The IRC server of Freechat is off");
			return;
		}
		int port = applied.getPort();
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

	/** Stops the server, if it runs. */
	private void stopServer() {
		IrcServer running = server;
		server = null;
		status = IrcStatus.stopped();
		if(running != null)
			running.stop();
	}

	/**
	 * Stops the server, which leaves no room, and for good: {@link #start()} does nothing
	 * afterwards, and new settings are only saved. Does nothing if it does not run.
	 */
	synchronized void stop() {
		stopped = true;
		stopServer();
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
