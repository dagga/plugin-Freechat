/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat;

import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import freenet.pluginmanager.FredPlugin;
import freenet.pluginmanager.FredPluginRealVersioned;
import freenet.pluginmanager.FredPluginThreadless;
import freenet.pluginmanager.FredPluginVersioned;
import freenet.pluginmanager.PluginRespirator;
import freenet.support.Logger;
import plugins.Freechat.chat.ChatDirectory;
import plugins.Freechat.chat.ChatEngine;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.engine.SingleThreadExecutor;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.FredTransport;
import plugins.Freechat.wot.WoTClient;

/**
 * The main class of the plugin, loaded by fred from the manifest attribute "Plugin-Main-Class".
 *
 * It creates the parts of Freechat, the state store, the transport over fred, the client of the
 * Web of Trust and the engine's thread, and starts the {@link ChatEngine}, which the user
 * interfaces use through {@link #getChatService()}.
 */
public final class Freechat implements FredPlugin, FredPluginThreadless, FredPluginVersioned,
		FredPluginRealVersioned {

	/** The directory of the state files, in the user directory of the node, as Freetalk and
	 *  the Web of Trust keep theirs. */
	public static final String DIRECTORY_NAME = "Freechat";

	private volatile PluginRespirator pluginRespirator;
	private volatile FredTransport transport;
	private volatile WoTClient wot;
	private volatile ExecutorService events;
	private volatile ChatEngine engine;

	/** How long {@link #terminate()} lets the event thread give the last events, such as
	 *  serviceStopping, to the user interfaces. */
	static final long EVENTS_SHUTDOWN_WAIT = TimeUnit.SECONDS.toMillis(5);

	/**
	 * Called by fred when the plugin is loaded. As a {@link FredPluginThreadless} it must return
	 * quickly: the work happens in callbacks and in threads of the plugin's own.
	 *
	 * If the state files cannot be read, Freechat does not start, see
	 * {@link StateStore#StateStore(File)}: starting from an empty state would number the
	 * messages from 0 again. {@link #getChatService()} then returns null.
	 */
	@Override
	public void runPlugin(PluginRespirator pr) {
		pluginRespirator = pr;
		File directory = new File(pr.getNode().getUserDir(), DIRECTORY_NAME);
		StateStore store;
		try {
			store = new StateStore(directory);
		} catch(IOException e) {
			Logger.error(this, "Freechat cannot read its state in " + directory
				+ ", so it does not start", e);
			return;
		}
		transport = new FredTransport(pr);
		wot = new WoTClient(pr);
		events = Executors.newSingleThreadExecutor(new ThreadFactory() {
			@Override public Thread newThread(Runnable runnable) {
				Thread thread = new Thread(runnable, "Freechat events");
				thread.setDaemon(true);
				return thread;
			}
		});
		ChatEngine chat = new ChatEngine(new SingleThreadExecutor(), events, store,
			transport.getInserter(), transport.getFetcher(), transport.getLookup(),
			ChatDirectory.of(wot), new SecureRandom());
		chat.start();
		engine = chat;
		Logger.normal(this, "Freechat " + getVersion() + " started.");
	}

	/**
	 * Called by fred when the plugin is unloaded, including when the node shuts down. Stops the
	 * engine, then the transport and the client of WoT, then the engine's thread, then writes
	 * the state: see {@link ChatEngine#terminate(Runnable)}. Then the event thread gives the
	 * last events and stops.
	 */
	@Override
	public void terminate() {
		ChatEngine chat = engine;
		engine = null;
		final FredTransport fred = transport;
		final WoTClient client = wot;
		if(chat != null) {
			chat.terminate(new Runnable() {
				@Override public void run() {
					fred.terminate();
					client.terminate();
				}
			});
		}
		ExecutorService eventThread = events;
		if(eventThread != null) {
			eventThread.shutdown();
			try {
				if(!eventThread.awaitTermination(EVENTS_SHUTDOWN_WAIT, TimeUnit.MILLISECONDS))
					Logger.error(this, "The user interfaces did not take the last events");
			} catch(InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		events = null;
		transport = null;
		wot = null;
		pluginRespirator = null;
		Logger.normal(this, "Freechat terminated.");
	}

	/**
	 * The service which the user interfaces use, the web pages and the IRC server.
	 *
	 * @return Null before {@link #runPlugin(PluginRespirator)}, after {@link #terminate()}, or if
	 *     Freechat could not start.
	 */
	public ChatService getChatService() {
		return engine;
	}

	@Override
	public String getVersion() {
		return Version.getVersion();
	}

	@Override
	public long getRealVersion() {
		return Version.REAL_VERSION;
	}
}
