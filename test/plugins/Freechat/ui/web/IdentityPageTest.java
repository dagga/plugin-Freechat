/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import plugins.Freechat.chat.ChatStatus;

public final class IdentityPageTest {

	private static final String NEW = MemberMatcherTest.id("NEW1");

	private final WebFixture web = new WebFixture();

	private ChatStatus status() {
		return web.service.getStatus().join();
	}

	@Test
	public void testFirstChoiceNeedsNoConfirmation() {
		String html = web.identityPage();
		assertTrue(html, html.contains("No identity is chosen yet. Choose one below"));
		assertFalse(html, html.contains("Before you switch"));
		assertTrue(html, html.contains("value=\"Use this identity\""));
		Reply reply = web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OWN);
		assertEquals("/Freechat/Identity", reply.getLocation());
		assertEquals(WebFixture.OWN, status().getViewIdentity().getID());
		assertTrue(RoomPageTest.text(web.identityPage()).contains("You now chat as me|OWN1."));
	}

	@Test
	public void testSwitchIsWarnedAndNeedsConfirmation() {
		web.inLobby();
		String html = web.identityPage();
		String text = RoomPageTest.text(html);
		assertTrue(text, text.contains("You chat as me|OWN1"));
		assertTrue(text, text.contains("A switch takes 25 to 30 minutes"));
		assertTrue(text, text.contains("you cannot write"));
		assertTrue(text, text.contains("sends no leaving message"));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "type=\"checkbox\"",
			"name=\"confirm\""));
		assertTrue(html, html.contains("value=\"Switch to this identity\""));

		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OTHER_OWN);
		assertFalse(status().isSwitching());
		assertTrue(RoomPageTest.text(web.identityPage()).contains("Tick the box to confirm"));

		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OTHER_OWN,
			Actions.CONFIRM, "1");
		assertTrue(status().isSwitching());
		assertTrue(RoomPageTest.text(web.identityPage()).contains("Switching to other|OTH1"));
	}

	@Test
	public void testDuringASwitchTheWayBackNeedsNoConfirmation() {
		web.inLobby();
		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OTHER_OWN,
			Actions.CONFIRM, "1");
		ChatStatus status = status();
		web.now = status.getSwitchTime() - 10 * 60000 - 1;
		String html = web.identityPage().replace("\u2068", "").replace("\u2069", "");
		String text = RoomPageTest.text(html);
		assertTrue(text, text.contains("Switching from me|OWN1 to other|OTH1"));
		assertTrue(text, text.contains("in about 11 min"));
		assertTrue(html, html.contains("value=\"Go back to me|OWN1\""));
		assertFalse(html, html.contains("value=\"Switch to this identity\""));

		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OWN);
		assertFalse(status().isSwitching());
		assertEquals(WebFixture.OWN, status().getViewIdentity().getID());
	}

	@Test
	public void testChoosingTheIdentityInUseDoesNothing() {
		web.inLobby();
		web.service.calls.clear();
		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OWN,
			Actions.CONFIRM, "1");
		assertFalse(web.service.calls.toString().contains("setActiveIdentity"));
		assertTrue(RoomPageTest.text(web.identityPage()).contains("me|OWN1 is in use already."));
	}

	@Test
	public void testEnableFreechatIsExplainedAndExplicit() {
		web.service.addOwnIdentity(NEW, "new", false);
		String html = web.identityPage();
		assertTrue(html, html.contains("value=\"Enable Freechat for this identity\""));
		assertTrue(html, html.contains("public and dated"));
		assertTrue(html, html.contains("well before you switch to it"));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "value=\"" + NEW + "\""));

		web.post(Actions.ACTION, Actions.ENABLE, Actions.IDENTITY, NEW);
		assertTrue(web.service.calls.contains("addFreechatContext(" + NEW + ")"));
		assertNull(status().getViewIdentity());
		assertTrue(RoomPageTest.text(web.identityPage())
			.contains("Freechat is enabled for new|NEW1"));
	}

	@Test
	public void testWithoutContextTheServiceRefuses() {
		web.service.addOwnIdentity(NEW, "new", false);
		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, NEW);
		assertTrue(RoomPageTest.text(web.identityPage()).contains(
			"Freechat is not enabled for this identity yet."));
	}

	@Test
	public void testHostileNicknameIsEscaped() {
		web.service.addOwnIdentity(NEW, "<script>", true);
		String html = web.identityPage();
		assertFalse(html, html.contains("<script"));
		assertTrue(html, html.contains("&lt;script&gt;|NEW1"));
	}

	@Test
	public void testWrongFormPasswordChangesNothing() {
		Reply reply = web.actions.post(WebFixture.form(Actions.ACTION, Actions.USE,
			Actions.IDENTITY, WebFixture.OWN, WebInterface.FORM_PASSWORD, "x"));
		assertEquals(403, reply.getStatus());
		assertNull(status().getViewIdentity());
	}
}
