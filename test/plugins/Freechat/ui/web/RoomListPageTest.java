/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.ui.IrcStatus;

public final class RoomListPageTest {

	private final WebFixture web = new WebFixture().inLobby();

	@Test
	public void testJoinedRoomsWithLeaveButtonsAndJoinForm() {
		web.service.join(RoomName.parse("hyphanet"));
		Page page = web.roomListPage.get(WebFixture.form());
		assertEquals("Rooms", page.getTitle());
		String html = page.getContent().generate();
		assertTrue(html, html.contains("href=\"/Freechat/Room?room=hyphanet\""));
		assertTrue(html, html.contains("href=\"/Freechat/Room?room=lobby\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"room\"", "value=\"hyphanet\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"action\"", "value=\"part\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"action\"", "value=\"join\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"formPassword\"",
			"value=\"" + WebFixture.PASSWORD + "\""));
	}

	@Test
	public void testNoRoom() {
		WebFixture fresh = new WebFixture();
		String html = fresh.roomListPage();
		assertTrue(html, html.contains("You are in no room yet."));
		assertTrue(html, html.contains("No identity is chosen yet"));
	}

	@Test
	public void testStatusWindowIsEscaped() {
		web.log.addError(null, "<script>x</script>");
		String html = web.roomListPage();
		assertFalse(html, html.contains("<script"));
		assertTrue(html, html.contains("&lt;script&gt;x&lt;/script&gt;"));
	}

	@Test
	public void testIrcRunning() {
		web.irc = IrcStatus.running("127.0.0.1", 6667);
		String html = web.roomListPage();
		assertTrue(html, html.contains("IRC server listens on 127.0.0.1, port 6667"));
		assertFalse(html, html.contains("infobox-warning"));
	}

	@Test
	public void testIrcPortInUse() {
		web.irc = IrcStatus.failed(6667, "Address already in use");
		String html = web.roomListPage();
		assertTrue(html, html.contains("infobox-warning"));
		assertTrue(html, html.contains("cannot open the port 6667 on this computer "
			+ "(Address already in use)"));
	}

	@Test
	public void testIrcDisabledLinksToTheSettings() {
		web.irc = IrcStatus.disabled();
		String html = web.roomListPage();
		assertTrue(html, html.contains("IRC server is off."));
		assertTrue(html, html.contains("href=\"/Freechat/Settings\""));
	}

	@Test
	public void testIrcSettingsProblem() {
		web.irc = IrcStatus.disabled().withSettingsProblem("settings.sfs is damaged");
		String html = web.roomListPage();
		assertTrue(html, html.contains("infobox-warning"));
		assertTrue(html, html.contains("The saved settings could not be read "
			+ "(settings.sfs is damaged)"));
	}

	@Test
	public void testIrcStopped() {
		web.irc = IrcStatus.stopped();
		assertTrue(web.roomListPage().contains("IRC server does not run."));
	}

	@Test
	public void testIrcReasonIsEscaped() {
		web.irc = IrcStatus.failed(6667, "<b>busy</b>");
		String html = web.roomListPage();
		assertFalse(html, html.contains("<b>"));
		assertTrue(html, html.contains("&lt;b&gt;busy&lt;/b&gt;"));
	}

	@Test
	public void testProblems() {
		web.service.simulateProblem(ChatStatus.Problem.IDENTITY_UNKNOWN, true);
		assertTrue(web.roomListPage().contains("does not know your identity any more"));
	}
}
