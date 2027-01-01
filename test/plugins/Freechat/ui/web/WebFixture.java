/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.ui.IrcSettings;
import plugins.Freechat.ui.IrcStatus;

/**
 * The pages of the web interface on a {@link FakeChatService}, without a node: what the tests
 * get and post, as the browser would.
 */
class WebFixture {

	static final String PASSWORD = "secretFormPassword";
	static final String OWN = MemberMatcherTest.id("OWN1");
	static final String OTHER_OWN = MemberMatcherTest.id("OTH1");
	static final String BOB = MemberMatcherTest.id("BOB1");
	static final String EVE = MemberMatcherTest.id("EVE1");

	final FakeChatService service = new FakeChatService();
	final RoomName lobby = RoomName.parse("lobby");
	long now = 1767225600000L + 60000; // 2026-01-01 00:01 UTC
	final EventLog log = new EventLog(new EventLog.Clock() {
		@Override public long now() {
			return now;
		}
	});
	final Actions actions = new Actions(service, log, PASSWORD);
	/** The Scores of the members, by ID, which the plugin knows. */
	final Map<String, Integer> scoresByID = new HashMap<String, Integer>();
	final MemberScores scores = new MemberScores() {
		@Override public Integer getScore(String identityID) {
			return scoresByID.get(identityID);
		}
	};
	final RoomPage roomPage = new RoomPage(service, log, actions, PASSWORD, scores);
	/** What the plugin tells of its IRC server. */
	IrcStatus irc = IrcStatus.running("127.0.0.1", 6667);
	final Supplier<IrcStatus> ircStatus = new Supplier<IrcStatus>() {
		@Override public IrcStatus get() {
			return irc;
		}
	};
	/** The settings of the IRC server, which the settings page changes. */
	static final IrcSettings IRC_ON = new IrcSettings(true, IrcSettings.DEFAULT_PORT);
	IrcSettings ircSettings = IRC_ON;
	/** What saving the settings throws, or null. */
	IOException ircSettingsFailure = null;
	final IrcSettingsControl ircSettingsControl = new IrcSettingsControl() {
		@Override public IrcSettings getIrcSettings() {
			return ircSettings;
		}

		@Override public void setIrcSettings(IrcSettings settings) throws IOException {
			if(ircSettingsFailure != null)
				throw ircSettingsFailure;
			ircSettings = settings;
		}
	};
	final RoomListPage roomListPage = new RoomListPage(service, log, actions, PASSWORD,
		ircStatus);
	final SettingsPage settingsPage = new SettingsPage(log, actions, PASSWORD,
		ircSettingsControl, ircStatus);
	final IdentityPage identityPage = new IdentityPage(service, log, actions, PASSWORD,
		new EventLog.Clock() {
			@Override public long now() {
				return now;
			}
		});
	final IgnoredPage ignoredPage = new IgnoredPage(service, log, actions, PASSWORD);

	WebFixture() {
		service.addListener(log);
		service.addOwnIdentity(OWN, "me", true);
		service.addOwnIdentity(OTHER_OWN, "other", true);
	}

	/** The user chose an identity and joined the lobby, where it is present. */
	WebFixture inLobby() {
		service.simulatePublishingIdentity(OWN);
		service.join(lobby);
		service.simulateOwnPresence(lobby, RoomView.OwnPresence.PRESENT);
		return this;
	}

	static Form form(String... pairs) {
		final Map<String, String> fields = new HashMap<String, String>();
		for(int i = 0; i < pairs.length; i += 2)
			fields.put(pairs[i], pairs[i + 1]);
		return new Form() {
			@Override public String get(String name) {
				String value = fields.get(name);
				return value != null ? value : "";
			}
		};
	}

	/** Posts the input line of the lobby with the right form password. */
	Reply say(String line) {
		return actions.post(form(WebInterface.FORM_PASSWORD, PASSWORD, Actions.ACTION, Actions.SAY,
			WebInterface.ROOM, "lobby", Actions.LINE, line));
	}

	/** @return The HTML of the page of the lobby. */
	String lobbyPage() {
		return roomPage.get(form(WebInterface.ROOM, "lobby")).getContent().generate();
	}

	/** Posts a form with the right form password. */
	Reply post(String... pairs) {
		String[] all = new String[pairs.length + 2];
		all[0] = WebInterface.FORM_PASSWORD;
		all[1] = PASSWORD;
		System.arraycopy(pairs, 0, all, 2, pairs.length);
		return actions.post(form(all));
	}

	String identityPage() {
		return identityPage.get(form()).getContent().generate();
	}

	String ignoredPage() {
		return ignoredPage.get(form()).getContent().generate();
	}

	/** @return The page of the ignored members, with the members which the target matches. */
	String ignoredPage(String target) {
		return ignoredPage.get(form(Actions.TARGET, target)).getContent().generate();
	}

	String settingsPage() {
		return settingsPage.get(form()).getContent().generate();
	}

	/** Posts the settings form with the right form password. */
	Reply postSettings(String... pairs) {
		String[] all = new String[pairs.length + 2];
		all[0] = WebInterface.FORM_PASSWORD;
		all[1] = PASSWORD;
		System.arraycopy(pairs, 0, all, 2, pairs.length);
		return settingsPage.post(form(all));
	}

	String roomListPage() {
		return roomListPage.get(form()).getContent().generate();
	}
}
