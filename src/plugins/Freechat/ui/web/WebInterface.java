/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import freenet.clients.http.PageMaker;
import freenet.clients.http.Toadlet;
import freenet.clients.http.ToadletContainer;
import freenet.l10n.BaseL10n.LANGUAGE;
import freenet.pluginmanager.FredPluginL10n;
import freenet.pluginmanager.PluginRespirator;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.ui.IrcStatus;

/**
 * The web interface of Freechat: its pages in the node's web interface, with a "Chat" menu, in
 * the spirit of Freetalk for the look and of IRC for the layout and the commands. It uses the
 * {@link ChatService} only, and shows the {@link IrcStatus} which the plugin gives.
 *
 * The plugin creates it once the service runs, calls {@link #register()}, and calls
 * {@link #unregister()} when it stops. Every page needs full access to the node, and every
 * form its form password.
 */
public final class WebInterface {

	/** The prefix of every page. */
	static final String PATH = "/Freechat/";
	/** The page of a room, with the parameter {@link #ROOM}. */
	static final String ROOM_PATH = PATH + "Room";
	/** The page to choose the identity. */
	static final String IDENTITY_PATH = PATH + "Identity";
	/** The page of the ignored members. */
	static final String IGNORED_PATH = PATH + "Ignored";
	/** The page of the settings. */
	static final String SETTINGS_PATH = PATH + "Settings";
	/** The live updates of the room page, see {@link LiveUpdates}. */
	static final String EVENTS_PATH = PATH + "Events";
	/** The prefix of the static files. */
	static final String STATIC_PATH = PATH + "static/";
	static final String CSS_PATH = STATIC_PATH + "freechat.css";
	static final String SCRIPT_PATH = STATIC_PATH + "freechat.js";
	/** The parameter and field of a room name. */
	static final String ROOM = "room";
	/** The field of fred's form password. */
	static final String FORM_PASSWORD = "formPassword";

	private static final String MENU = "Freechat.Menu.Name";

	private final PluginRespirator pluginRespirator;
	private final ChatService service;
	private final Supplier<IrcStatus> ircStatus;
	private final IrcSettingsControl ircSettings;
	private final MemberScores scores;
	/** The log of the pages registered, new at each {@link #register()}: see there. */
	private EventLog log;
	private Toadlet[] toadlets;

	private static final EventLog.Clock CLOCK = new EventLog.Clock() {
		@Override public long now() {
			return System.currentTimeMillis();
		}
	};

	/** Translates the keys of the menu for fred, from {@link Text}. */
	private static final FredPluginL10n MENU_TEXTS = new FredPluginL10n() {
		@Override public String getString(String key) {
			return Text.get(key);
		}

		@Override public void setLanguage(LANGUAGE newLanguage) {
			// English only for now.
		}
	};

	/** Without the Scores of the members, see the other constructor. */
	public WebInterface(PluginRespirator pluginRespirator, ChatService service,
			Supplier<IrcStatus> ircStatus, IrcSettingsControl ircSettings) {
		this(pluginRespirator, service, ircStatus, ircSettings, MemberScores.NONE);
	}

	/**
	 * @param ircStatus How the local IRC server runs now. It must answer at once: the pages ask
	 *     it each time they are shown.
	 * @param ircSettings The settings of the IRC server, which the settings page changes.
	 * @param scores The Scores of the members, which the room page shows.
	 */
	public WebInterface(PluginRespirator pluginRespirator, ChatService service,
			Supplier<IrcStatus> ircStatus, IrcSettingsControl ircSettings,
			MemberScores scores) {
		if(pluginRespirator == null || service == null || ircStatus == null
				|| ircSettings == null || scores == null)
			throw new NullPointerException();
		this.pluginRespirator = pluginRespirator;
		this.service = service;
		this.ircStatus = ircStatus;
		this.ircSettings = ircSettings;
		this.scores = scores;
	}

	/** Adds the pages and the menu to the node's web interface. */
	public synchronized void register() {
		if(toadlets != null)
			return;
		String formPassword = pluginRespirator.getNode().getClientCore().getFormPassword();
		// A new log: the old one missed the events while the pages were not registered, which
		// it would not know of. The new one knows that it heard nothing before.
		log = new EventLog(CLOCK);
		Actions actions = new Actions(service, log, formPassword);

		PageToadlet rooms = new PageToadlet(PATH,
			new RoomListPage(service, log, actions, formPassword, ircStatus), null);
		PageToadlet room = new PageToadlet(ROOM_PATH,
			new RoomPage(service, log, actions, formPassword, scores), rooms);
		PageToadlet identity = new PageToadlet(IDENTITY_PATH,
			new IdentityPage(service, log, actions, formPassword, CLOCK), null);
		PageToadlet ignored = new PageToadlet(IGNORED_PATH,
			new IgnoredPage(service, log, actions, formPassword), null);
		PageToadlet settings = new PageToadlet(SETTINGS_PATH,
			new SettingsPage(log, actions, formPassword, ircSettings, ircStatus), null);
		Map<String, String> files = new LinkedHashMap<String, String>();
		files.put("freechat.css", "text/css; charset=utf-8");
		files.put("freechat.js", "text/javascript; charset=utf-8");
		StaticToadlet statics = new StaticToadlet(STATIC_PATH, files);
		EventsToadlet events = new EventsToadlet(new LiveUpdates(service, log, scores));

		PageMaker pageMaker = pluginRespirator.getPageMaker();
		pageMaker.addNavigationCategory(PATH, MENU, "Freechat.Menu.Title", MENU_TEXTS);
		ToadletContainer container = pluginRespirator.getToadletContainer();
		// The pages under PATH are registered after it, in front: fred takes the first prefix
		// which matches.
		container.register(rooms, MENU, PATH, true, "Freechat.Menu.Rooms",
			"Freechat.Menu.Rooms.Title", true, null, MENU_TEXTS);
		container.register(identity, MENU, IDENTITY_PATH, true, "Freechat.Menu.Identity",
			"Freechat.Menu.Identity.Title", true, null, MENU_TEXTS);
		container.register(ignored, MENU, IGNORED_PATH, true, "Freechat.Menu.Ignored",
			"Freechat.Menu.Ignored.Title", true, null, MENU_TEXTS);
		container.register(settings, MENU, SETTINGS_PATH, true, "Freechat.Menu.Settings",
			"Freechat.Menu.Settings.Title", true, null, MENU_TEXTS);
		container.register(room, null, ROOM_PATH, true, true);
		container.register(statics, null, STATIC_PATH, true, true);
		container.register(events, null, EVENTS_PATH, true, true);
		toadlets = new Toadlet[] { rooms, identity, ignored, settings, room, statics, events };
		service.addListener(log);
	}

	/** Removes the pages and the menu. Rooms stay joined: closing the interface parts nothing. */
	public synchronized void unregister() {
		if(toadlets == null)
			return;
		ToadletContainer container = pluginRespirator.getToadletContainer();
		for(Toadlet toadlet : toadlets)
			container.unregister(toadlet);
		pluginRespirator.getPageMaker().removeNavigationCategory(MENU);
		service.removeListener(log);
		log = null;
		toadlets = null;
	}
}
