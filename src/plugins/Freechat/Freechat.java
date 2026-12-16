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
import plugins.Freechat.irc.IrcServer;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.FredTransport;
import plugins.Freechat.ui.web.WebInterface;
import plugins.Freechat.wot.WoTClient;

/**
 * The main class of the plugin, loaded by fred from the manifest attribute "Plugin-Main-Class".
 *
 * It creates the parts of Freechat, the state store, the transport over fred, the client of the
 * Web of Trust and the engine's thread, and starts the {@link ChatEngine}, which the user
 * interfaces use through {@link #getChatService()}. Then it adds the web pages to the node's web
 * interface, and starts the IRC server on the loopback address, port
 * {@link IrcServer#DEFAULT_PORT}, without a password: only the programs of this machine reach it.
 */
public final class Freechat implements FredPlugin, FredPluginThreadless, FredPluginVersioned,
		FredPluginRealVersioned {

	/** The directory of the state files, in the user directory of the node, as Freetalk and
	 *  the Web of Trust keep theirs. */
	public static final String DIRECTORY_NAME = "Freechat";

	private volatile FredTransport transport;
	private volatile WoTClient wot;
	private volatile ExecutorService events;
	private volatile ChatEngine engine;
	private volatile WebInterface web;
	private volatile IrcServer irc;

	/** The store and the engine's thread until the engine owns them: {@link #terminate()}
	 *  closes them if the start failed before. */
	private volatile StateStore unownedStore;
	private volatile SingleThreadExecutor unownedExecutor;

	/** How long {@link #terminate()} lets the event thread give the last events to the
	 *  listeners which remain. The web pages and the IRC server are gone by then: they stop
	 *  first, so that no request reaches an engine which stops. */
	static final long EVENTS_SHUTDOWN_WAIT = TimeUnit.SECONDS.toMillis(5);

	/**
	 * Called by fred when the plugin is loaded. As a {@link FredPluginThreadless} it must return
	 * quickly: the work happens in callbacks and in threads of the plugin's own.
	 *
	 * If the start fails, what started is stopped, since fred does not call
	 * {@link #terminate()} then, and the exception is thrown again for fred to show. That
	 * includes state files which cannot be read, see {@link StateStore#StateStore(File)}:
	 * starting from an empty state would number the messages from 0 again.
	 *
	 * @throws RuntimeException If Freechat could not start. An Error is thrown again too, once
	 *     what started is stopped: fred never calls terminate() for a plugin which did not start.
	 */
	@Override
	public void runPlugin(PluginRespirator pr) {
		try {
			File directory = new File(pr.getNode().getUserDir(), DIRECTORY_NAME);
			StateStore store;
			try {
				store = new StateStore(directory);
			} catch(IOException e) {
				throw new RuntimeException("Freechat cannot read its state in " + directory, e);
			}
			unownedStore = store;
			transport = new FredTransport(pr);
			wot = new WoTClient(pr);
			events = Executors.newSingleThreadExecutor(new ThreadFactory() {
				@Override public Thread newThread(Runnable runnable) {
					Thread thread = new Thread(runnable, "Freechat events");
					thread.setDaemon(true);
					return thread;
				}
			});
			SingleThreadExecutor executor = new SingleThreadExecutor();
			unownedExecutor = executor;
			ChatEngine chat = new ChatEngine(executor, events, store, transport.getInserter(),
				transport.getFetcher(), transport.getLookup(), ChatDirectory.of(wot),
				new SecureRandom());
			engine = chat;
			unownedStore = null;
			unownedExecutor = null;
			chat.start();
			WebInterface pages = new WebInterface(pr, chat);
			web = pages;
			pages.register();
			startIrc(chat);
			Logger.normal(this, "Freechat " + getVersion() + " started.");
		} catch(RuntimeException | Error e) {
			Logger.error(this, "Freechat failed to start", e);
			terminate();
			throw e;
		}
	}

	/**
	 * Starts the IRC server. If its port cannot be opened, for example because another IRC
	 * server uses it, Freechat runs without it: the web pages still work.
	 */
	private void startIrc(ChatService chat) {
		IrcServer server = new IrcServer(chat, IrcServer.DEFAULT_PORT, null);
		irc = server;
		try {
			server.start();
		} catch(IOException e) {
			// start() opened nothing then: there is nothing to stop.
			irc = null;
			Logger.error(this, "Freechat cannot open the IRC port " + IrcServer.DEFAULT_PORT
				+ " on the loopback address (" + e + "); it runs without its IRC server");
		}
	}

	/**
	 * Called by fred when the plugin is unloaded, including when the node shuts down, and by
	 * {@link #runPlugin(PluginRespirator)} if the start failed. Removes the web pages and stops
	 * the IRC server, which leaves no room: the rooms stay joined for the next start. Then stops
	 * the engine, then the transport and the client of WoT, then the engine's thread, then
	 * writes the state: see {@link ChatEngine#terminate(Runnable)}. Then the event thread gives
	 * the last events and stops. What failed to start is skipped, and each step runs even if one
	 * before failed.
	 */
	@Override
	public void terminate() {
		final WebInterface pages = web;
		web = null;
		if(pages != null)
			terminate("the web interface", pages::unregister);
		final IrcServer server = irc;
		irc = null;
		if(server != null)
			terminate("the IRC server", server::stop);
		final ChatEngine chat = engine;
		final FredTransport fred = transport;
		final WoTClient client = wot;
		final StateStore store = unownedStore;
		final SingleThreadExecutor executor = unownedExecutor;
		final ExecutorService eventThread = events;
		engine = null;
		transport = null;
		wot = null;
		unownedStore = null;
		unownedExecutor = null;
		events = null;
		final Runnable stopTransport = new Runnable() {
			@Override public void run() {
				if(fred != null)
					terminate("the transport", fred::terminate);
				if(client != null)
					terminate("the client of WoT", client::terminate);
			}
		};
		if(chat != null) {
			terminate("the chat engine", () -> chat.terminate(stopTransport));
		} else {
			stopTransport.run();
			if(executor != null)
				terminate("the engine's thread", executor::shutdown);
			if(store != null) {
				terminate("the state store", () -> {
					try {
						store.close();
					} catch(IOException e) {
						throw new RuntimeException(e);
					}
				});
			}
		}
		if(eventThread != null)
			terminate("the event thread", () -> stopEvents(eventThread));
		Logger.normal(this, "Freechat terminated.");
	}

	/** Lets the event thread give the last events for a while, then stops it. */
	private void stopEvents(ExecutorService eventThread) {
		eventThread.shutdown();
		try {
			if(eventThread.awaitTermination(EVENTS_SHUTDOWN_WAIT, TimeUnit.MILLISECONDS))
				return;
			Logger.error(this, "The user interfaces did not take the last events within "
				+ EVENTS_SHUTDOWN_WAIT + " ms");
		} catch(InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		eventThread.shutdownNow();
	}

	/** Runs a step of {@link #terminate()}, and logs what it throws, so that the next runs. */
	private void terminate(String part, Runnable step) {
		try {
			step.run();
		} catch(RuntimeException | Error e) {
			Logger.error(this, "Cannot terminate " + part, e);
		}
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
