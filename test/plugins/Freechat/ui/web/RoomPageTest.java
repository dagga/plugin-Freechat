/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

public final class RoomPageTest {

	private final WebFixture web = new WebFixture().inLobby();

	@Test
	public void testHostileNicknameTextAndTopicAreEscaped() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.EVE,
			"<img src=x onerror=alert(1)>");
		web.service.simulateMessage(web.lobby, WebFixture.EVE,
			"<script>alert('x')</script> & \"quoted\"", false);
		web.service.simulateMessage(web.lobby, WebFixture.EVE, "</div><b>bold</b>", true);
		web.service.simulateTopic(web.lobby, WebFixture.EVE, "<a href=\"javascript:x\">t</a>");
		String html = web.lobbyPage();
		assertFalse(html, html.contains("<script"));
		assertFalse(html, html.contains("<img"));
		assertFalse(html, html.contains("<b>"));
		assertFalse(html, html.contains("<a href=\"javascript"));
		assertTrue(html, html.contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; "
			+ "&quot;quoted&quot;"));
		assertTrue(html, html.contains("&lt;/div&gt;&lt;b&gt;bold&lt;/b&gt;"));
		assertTrue(html, html.contains("&lt;img_src=x_onerror=alert(1)&gt;|EVE1"));
		assertTrue(html, html.contains("&lt;a_href") || html.contains("&lt;a href"));
	}

	@Test
	public void testLayoutOfAnIRCClient() {
		web.service.join(RoomName.parse("hyphanet"));
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		web.service.simulateMessage(web.lobby, WebFixture.BOB, "hello", false);
		web.service.simulateMessage(web.lobby, WebFixture.BOB, "waves", true);
		web.service.simulateTopic(web.lobby, WebFixture.BOB, "Release 0.2");
		Page page = web.roomPage.get(WebFixture.form(WebInterface.ROOM, "#Lobby"));
		String html = page.getContent().generate();
		assertEquals("#lobby", page.getTitle());
		assertEquals(0, page.getRefreshSeconds());
		for(String id : new String[] { "freechat-rooms", "freechat-topic", "freechat-log",
				"freechat-lines", "freechat-input", "freechat-presence", "freechat-members" })
			assertTrue(id, html.contains("id=\"" + id + "\""));
		// The rooms on the left, the members on the right.
		assertTrue(html.indexOf("freechat-rooms") < html.indexOf("freechat-log"));
		assertTrue(html.indexOf("freechat-log") < html.indexOf("freechat-members"));
		assertTrue(html, html.contains("href=\"/Freechat/Room?room=hyphanet\""));
		assertTrue(html, html.contains("Release 0.2"));
		assertTrue(html, html.contains("[00:00]"));
		assertTrue(html, text(html).contains("<bob|BOB1> hello"));
		assertTrue(html, text(html).contains("* bob|BOB1 waves"));
		assertTrue(html, text(html).contains("Members: 2"));
		assertTrue(html, text(html).contains("me|OWN1 (you)"));
		assertTrue(html, text(html).contains("-!- bob|BOB1 joined #lobby"));
		assertTrue(html, text(html).contains("-!- bob|BOB1 changed the topic to: Release 0.2"));
		assertTrue(html, hasTag(html, "input", "name=\"formPassword\"",
			"value=\"" + WebFixture.PASSWORD + "\""));
		assertTrue(html, hasTag(html, "input", "name=\"line\"", "type=\"text\""));
		assertTrue(html, html.contains("Times are in UTC."));
	}

	@Test
	public void testStatesOfOwnMessages() {
		List<ChatMessage> sent = web.service.sendMessage(web.lobby, "first", false).join();
		ChatMessage second = web.service.sendMessage(web.lobby, "second", false).join().get(0);
		ChatMessage third = web.service.sendMessage(web.lobby, "third", false).join().get(0);
		String html = web.lobbyPage();
		assertTrue(html, html.contains("freechat-own freechat-queued"));
		assertTrue(html, text(html).contains("<me|OWN1> first (sending)"));

		web.service.simulateMessageState(sent.get(0), ChatMessage.State.PUBLISHED, null);
		web.service.simulateMessageState(second, ChatMessage.State.FAILED,
			ChatMessage.Failure.INSERT_FAILED);
		web.service.simulateMessageState(third, ChatMessage.State.UNCERTAIN,
			ChatMessage.Failure.IDENTITY_SWITCHED);
		html = web.lobbyPage();
		assertTrue(html, html.contains("freechat-own freechat-published"));
		assertTrue(html, text(html).contains("first \u2713"));
		assertTrue(html, html.contains("freechat-own freechat-failed"));
		assertTrue(html, text(html).contains("second (not sent: the insert failed)"));
		assertTrue(html, html.contains("freechat-own freechat-uncertain"));
		assertTrue(html, text(html).contains("third (perhaps not sent: you switched"));
		assertTrue(html, html.contains("id=\"freechat-m" + sent.get(0).getID() + "\""));
	}

	@Test
	public void testWaitingAtStartIsExplained() {
		WebFixture fresh = new WebFixture();
		fresh.service.simulatePublishingIdentity(WebFixture.OWN);
		fresh.service.join(fresh.lobby);
		String html = fresh.lobbyPage();
		assertTrue(html, html.contains("freechat-presence-waiting"));
		assertTrue(html, html.contains("random delay of up to 5 minutes"));
		assertTrue(html, text(html).contains("me|OWN1 (you, waiting)"));
	}

	@Test
	public void testWaitingDuringASwitchIsExplained() {
		web.service.setActiveIdentity(WebFixture.OTHER_OWN);
		web.service.simulateOwnPresence(web.lobby, RoomView.OwnPresence.WAITING);
		String html = web.lobbyPage();
		assertTrue(html, html.contains("a switch of identity is in progress"));
		assertTrue(html, text(html).contains("Switching from me|OWN1 to other|OTH1"));
		assertTrue(html, text(html).contains("other|OTH1: waiting"));
	}

	@Test
	public void testDepartures() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		web.service.simulateMemberLeft(web.lobby, WebFixture.BOB, ChatListener.Departure.TIMED_OUT);
		String html = web.lobbyPage();
		assertTrue(html, text(html).contains("bob|BOB1 left #lobby: nothing was read from them"));
		assertTrue(html, text(html).contains("Members: 1"));
	}

	@Test
	public void testProblemsAreShown() {
		web.service.simulateProblem(ChatStatus.Problem.WOT_UNAVAILABLE, true);
		web.service.simulateProblem(ChatStatus.Problem.NETWORK_UNREACHABLE, true);
		String html = web.lobbyPage();
		assertTrue(html, html.contains("The Web of Trust plugin does not answer"));
		assertTrue(html, html.contains("Requests to the network keep failing"));
	}

	@Test
	public void testNoIdentity() {
		WebFixture fresh = new WebFixture();
		fresh.service.join(fresh.lobby);
		String html = fresh.lobbyPage();
		assertTrue(html, html.contains("No identity is chosen yet"));
		assertTrue(html, html.contains("No identity is chosen: you cannot write"));
	}

	@Test
	public void testRoomNotJoinedOffersToJoin() {
		String html = web.roomPage.get(WebFixture.form(WebInterface.ROOM, "other"))
			.getContent().generate();
		assertTrue(html, html.contains("You are not in #other."));
		assertTrue(html, hasTag(html, "input", "name=\"action\"", "value=\"join\""));
		assertFalse(html, html.contains("freechat-log"));
		assertFalse(web.service.calls.toString(), web.service.calls.contains("join(other)"));
	}

	@Test
	public void testInvalidRoomName() {
		Page page = web.roomPage.get(WebFixture.form(WebInterface.ROOM, "<x>"));
		String html = page.getContent().generate();
		assertTrue(html, html.contains("&lt;x&gt;"));
		assertFalse(html, html.contains("<x>"));
	}

	@Test
	public void testAutomaticReloadIsOptIn() {
		Page page = web.roomPage.get(
			WebFixture.form(WebInterface.ROOM, "lobby", Actions.AUTO, "1"));
		assertEquals(RoomPage.AUTO_REFRESH_SECONDS, page.getRefreshSeconds());
		String html = page.getContent().generate();
		assertTrue(html, hasTag(html, "input", "name=\"auto\"", "value=\"1\""));
		assertTrue(html, html.contains("Stop reloading"));
	}

	/** @return Whether a tag of the HTML has all the attributes, in any order. */
	static boolean hasTag(String html, String name, String... attributes) {
		for(int start = html.indexOf("<" + name + " "); start >= 0;
				start = html.indexOf("<" + name + " ", start + 1)) {
			String tag = html.substring(start, html.indexOf('>', start) + 1);
			boolean all = true;
			for(String attribute : attributes)
				all &= tag.contains(" " + attribute);
			if(all)
				return true;
		}
		return false;
	}

	/** @return The text of the HTML, without the tags, with the entities decoded. */
	static String text(String html) {
		return html.replaceAll("<[^>]*>", "").replaceAll("\\s*\n\\s*", "").replace("&lt;", "<")
			.replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
			.replace("&amp;", "&").replace("\u2068", "").replace("\u2069", "");
	}
}
