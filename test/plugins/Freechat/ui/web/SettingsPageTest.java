/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;

import org.junit.Test;

import plugins.Freechat.ui.IrcSettings;
import plugins.Freechat.ui.IrcStatus;

public final class SettingsPageTest {

	private final WebFixture web = new WebFixture();

	private static final String SETTINGS = "/Freechat/Settings";

	@Test
	public void testForm() {
		Page page = web.settingsPage.get(WebFixture.form());
		assertEquals("Settings", page.getTitle());
		String html = page.getContent().generate();
		assertTrue(html, html.contains("action=\"" + SETTINGS + "\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"formPassword\"",
			"value=\"" + WebFixture.PASSWORD + "\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "type=\"checkbox\"",
			"name=\"ircEnabled\"", "checked=\"checked\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"ircPort\"",
			"value=\"6667\""));
		assertTrue(html, html.contains("below 1024 usually need the rights of an administrator"));
		// The status of the server, without a link to the page itself.
		assertTrue(html, html.contains("IRC server listens on 127.0.0.1, port 6667"));
		assertFalse(html, html.contains("href=\"" + SETTINGS + "\""));
	}

	@Test
	public void testFormWhenOff() {
		web.ircSettings = new IrcSettings(false, 7000);
		web.irc = IrcStatus.disabled();
		String html = web.settingsPage();
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"ircEnabled\""));
		assertFalse(html, html.contains("checked"));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"ircPort\"",
			"value=\"7000\""));
		assertTrue(html, html.contains("IRC server is off."));
	}

	@Test
	public void testWrongFormPassword() {
		Reply reply = web.settingsPage.post(WebFixture.form(SettingsPage.IRC_ENABLED, "1",
			SettingsPage.IRC_PORT, "7000"));
		assertEquals(403, reply.getStatus());
		reply = web.settingsPage.post(WebFixture.form(WebInterface.FORM_PASSWORD, "wrong",
			SettingsPage.IRC_PORT, "7000"));
		assertEquals(403, reply.getStatus());
		assertEquals(IrcSettings.DEFAULT, web.ircSettings);
	}

	/** @return The notices of the status window, one a line, "INFO text" or "ERROR text". */
	private String notices() {
		StringBuilder result = new StringBuilder();
		for(Notice notice : web.log.getNotices(null))
			result.append(notice.getType()).append(' ').append(notice.getText()).append('\n');
		return result.toString();
	}

	@Test
	public void testSave() {
		Reply reply = web.postSettings(SettingsPage.IRC_ENABLED, "1",
			SettingsPage.IRC_PORT, " 7000 ");
		assertEquals("303 " + SETTINGS, reply.toString());
		assertEquals(new IrcSettings(true, 7000), web.ircSettings);
		assertEquals("INFO The settings are saved and applied.\n", notices());
		assertTrue(web.settingsPage().contains("The settings are saved and applied."));
	}

	@Test
	public void testSavedButPortNotOpened() {
		web.irc = IrcStatus.failed(7000, "Address already in use");
		web.postSettings(SettingsPage.IRC_ENABLED, "1", SettingsPage.IRC_PORT, "7000");
		assertEquals(new IrcSettings(true, 7000), web.ircSettings);
		assertEquals("ERROR The settings are saved, but the IRC server cannot open the port 7000 "
			+ "(Address already in use).\n", notices());
	}

	@Test
	public void testPrivilegedPortNotOpened() {
		web.irc = IrcStatus.failed(194, "Permission denied");
		web.postSettings(SettingsPage.IRC_ENABLED, "1", SettingsPage.IRC_PORT, "194");
		assertEquals(new IrcSettings(true, 194), web.ircSettings);
		assertEquals("ERROR The settings are saved, but the IRC server cannot open the port 194 "
			+ "(Permission denied). The ports below 1024 usually need the rights of an "
			+ "administrator, which the node should not have.\n", notices());
	}

	@Test
	public void testPrivilegedPortOpened() {
		// Allowed on this system: nothing to warn of.
		web.irc = IrcStatus.running("127.0.0.1", 194);
		web.postSettings(SettingsPage.IRC_ENABLED, "1", SettingsPage.IRC_PORT, "194");
		assertEquals("INFO The settings are saved and applied.\n", notices());
	}

	@Test
	public void testSavedOff() {
		web.irc = IrcStatus.disabled();
		web.postSettings(SettingsPage.IRC_PORT, "194");
		assertEquals(new IrcSettings(false, 194), web.ircSettings);
		assertEquals("INFO The settings are saved: the IRC server is off.\n", notices());
	}

	@Test
	public void testSavedForTheNextStart() {
		web.irc = IrcStatus.stopped();
		web.postSettings(SettingsPage.IRC_ENABLED, "1", SettingsPage.IRC_PORT, "7000");
		assertEquals("INFO The settings are saved: they apply at the next start of Freechat.\n",
			notices());
	}

	@Test
	public void testTurnOffWithInvalidPortKeepsThePort() {
		web.ircSettings = new IrcSettings(true, 7000);
		web.irc = IrcStatus.disabled();
		for(String port : new String[] { "", "0", "abc" }) {
			web.ircSettings = new IrcSettings(true, 7000);
			web.postSettings(SettingsPage.IRC_PORT, port);
			assertEquals(port, new IrcSettings(false, 7000), web.ircSettings);
		}
		assertFalse(notices().contains("ERROR"));
	}

	@Test
	public void testSettingsProblemShown() {
		web.irc = IrcStatus.running("127.0.0.1", 6667).withSettingsProblem("<damaged>");
		String html = web.settingsPage();
		assertTrue(html, html.contains("infobox-warning"));
		assertTrue(html, html.contains("The saved settings could not be read (&lt;damaged&gt;): "
			+ "the defaults are in use."));
	}

	@Test
	public void testTurnOff() {
		web.postSettings(SettingsPage.IRC_PORT, "6667");
		assertEquals(new IrcSettings(false, 6667), web.ircSettings);
	}

	@Test
	public void testInvalidPort() {
		for(String port : new String[] { "", "0", "65536", "-1", "abc", "66 67", "006667x",
				"123456", "+80" }) {
			Reply reply = web.postSettings(SettingsPage.IRC_ENABLED, "1",
				SettingsPage.IRC_PORT, port);
			assertEquals("303 " + SETTINGS, reply.toString());
			assertEquals(port, IrcSettings.DEFAULT, web.ircSettings);
		}
		assertTrue(web.settingsPage().contains("The port must be a number from 1 to 65535"));
	}

	@Test
	public void testParsePort() {
		assertEquals(1, SettingsPage.parsePort("1"));
		assertEquals(65535, SettingsPage.parsePort("65535"));
		assertEquals(6667, SettingsPage.parsePort("06667"));
		assertEquals(-1, SettingsPage.parsePort("99999"));
		assertEquals(-1, SettingsPage.parsePort("\u0666\u0666\u0666\u0667"));
	}

	@Test
	public void testNotSaved() {
		web.ircSettingsFailure = new IOException("<disk full>");
		web.postSettings(SettingsPage.IRC_ENABLED, "1", SettingsPage.IRC_PORT, "7000");
		assertEquals(IrcSettings.DEFAULT, web.ircSettings);
		String html = web.settingsPage();
		assertTrue(html, html.contains("The settings cannot be saved"));
		assertTrue(html, html.contains("&lt;disk full&gt;"));
		assertFalse(html, html.contains("saved and applied"));
	}

	@Test
	public void testPortInUseShown() {
		web.irc = IrcStatus.failed(7000, "Address already in use");
		String html = web.settingsPage();
		assertTrue(html, html.contains("infobox-warning"));
		assertTrue(html, html.contains("cannot open the port 7000"));
		assertTrue(html, html.contains("Another program, maybe another IRC server, may use"));
		assertFalse(html, html.contains("administrator, which the node should not have."));
	}

	@Test
	public void testPrivilegedPortHintShown() {
		web.irc = IrcStatus.failed(194, "Permission denied");
		String html = web.settingsPage();
		assertTrue(html, html.contains("(Permission denied). The web pages work without it. "
			+ "The ports below 1024 usually need the rights of an administrator, which the node "
			+ "should not have."));
		assertFalse(html, html.contains("Another program"));
	}
}
