/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.Test;

import plugins.Freechat.chat.ChatException;
import plugins.Freechat.chat.ChatOwnIdentity;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.FakeChatService;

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
		assertTrue(text, text.contains("A switch takes about 25 to 30 minutes"));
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

	@Test
	public void testSwitchWarningTellsWhatLinksTheIdentities() {
		web.inLobby();
		String text = RoomPageTest.text(web.identityPage());
		assertTrue(text, text.contains("about 25 to 30 minutes"));
		assertTrue(text, text.contains("about half an hour later another one appears"));
		assertTrue(text, text.contains("because you switched to another identity"));
		assertTrue(text, text.contains("switch rarely, or when your node restarts anyway"));
		assertTrue(text, text.contains("use each on its own node"));
	}

	@Test
	public void testGoBackAfterTheSwitchEndedIsNotANewSwitch() {
		web.inLobby();
		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OTHER_OWN,
			Actions.CONFIRM, "1");
		assertTrue(web.identityPage().contains("name=\"back\""));
		web.service.simulateSwitchComplete();
		web.service.calls.clear();
		// The page shown during the switch posts its Go back button.
		web.post(Actions.ACTION, Actions.USE, Actions.IDENTITY, WebFixture.OWN, Actions.BACK,
			"1");
		assertEquals(WebFixture.OTHER_OWN, status().getViewIdentity().getID());
		assertFalse(status().isSwitching());
		assertFalse(web.service.calls.toString(),
			web.service.calls.contains("setActiveIdentity(" + WebFixture.OWN + ")"));
		assertTrue(RoomPageTest.text(web.identityPage()).contains(
			"The switch is over: going back to me|OWN1 now would be a new switch"));
	}

	@Test
	public void testEnableRepeatsToWaitBeforeSwitching() {
		web.service.addOwnIdentity(NEW, "new", false);
		web.post(Actions.ACTION, Actions.ENABLE, Actions.IDENTITY, NEW);
		assertTrue(RoomPageTest.text(web.identityPage()).contains(
			"Wait some days before you switch to it"));
	}

	@Test
	public void testServiceNotReady() {
		FakeChatService starting = new FakeChatService() {
			@Override public CompletableFuture<ChatStatus> getStatus() {
				return failed(ChatException.Kind.NOT_READY);
			}
		};
		String html = page(starting);
		assertTrue(html, RoomPageTest.text(html).contains("Freechat is starting"));
	}

	@Test
	public void testWebOfTrustUnavailable() {
		FakeChatService service = new FakeChatService() {
			@Override public CompletableFuture<List<ChatOwnIdentity>> getOwnIdentities() {
				return failed(ChatException.Kind.WOT_UNAVAILABLE);
			}
		};
		String html = page(service);
		assertTrue(html, RoomPageTest.text(html).contains(
			"The Web of Trust plugin does not answer"));
		assertFalse(html, html.contains("freechat-identities"));
	}

	private static <T> CompletableFuture<T> failed(ChatException.Kind kind) {
		CompletableFuture<T> future = new CompletableFuture<T>();
		future.completeExceptionally(new ChatException(kind, "test"));
		return future;
	}

	/** @return The identity page with another service. */
	private String page(ChatService service) {
		Actions actions = new Actions(service, web.log, WebFixture.PASSWORD);
		return new IdentityPage(service, web.log, actions, WebFixture.PASSWORD,
			new EventLog.Clock() {
				@Override public long now() {
					return web.now;
				}
			}).get(WebFixture.form()).getContent().generate();
	}
}
