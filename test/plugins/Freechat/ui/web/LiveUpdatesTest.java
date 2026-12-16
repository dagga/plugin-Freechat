/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.chat.RoomView;

public final class LiveUpdatesTest {

	private final WebFixture web = new WebFixture().inLobby();
	private final LiveUpdates updates = new LiveUpdates(web.service, web.log);

	private long viewSeq() {
		return web.service.getRoomView(web.lobby).join().getEventSeq();
	}

	private String poll(long after) {
		return updates.get(WebFixture.form(WebInterface.ROOM, "lobby", "after",
			Long.toString(after), "session", Long.toString(FakeChatService.SESSION)));
	}

	/** @return The JSON string value of a field, unescaped enough for the tests. */
	private static String field(String json, String name) {
		Matcher matcher = Pattern.compile("\"" + name + "\":\"((?:[^\"\\\\]|\\\\.)*)\"")
			.matcher(json);
		assertTrue(json, matcher.find());
		return matcher.group(1).replace("\\u003c", "<").replace("\\u003e", ">")
			.replace("\\u0026", "&").replace("\\\"", "\"").replace("\\n", "\n")
			.replace("\\t", "\t").replace("\\\\", "\\");
	}

	private static long seq(String json) {
		Matcher matcher = Pattern.compile("\"seq\":(\\d+)").matcher(json);
		assertTrue(json, matcher.find());
		return Long.parseLong(matcher.group(1));
	}

	@Test
	public void testNewLinesAfterTheSeqOfThePage() {
		long after = viewSeq();
		String json = poll(after);
		assertTrue(json, json.contains("\"reload\":false"));
		assertEquals(after, seq(json));
		assertEquals("", field(json, "lines"));

		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		web.service.simulateMessage(web.lobby, WebFixture.BOB, "<i>hi</i>", false);
		json = poll(after);
		assertFalse(json, json.contains("<"));
		String lines = RoomPageTest.text(field(json, "lines"));
		assertTrue(lines, lines.contains("-!- bob|BOB1 joined #lobby"));
		assertTrue(lines, lines.contains("<bob|BOB1> <i>hi</i>"));
		assertTrue(lines, lines.indexOf("joined") < lines.indexOf("hi"));
		assertTrue(field(json, "members").contains("bob|BOB1"));
		assertEquals(viewSeq(), seq(json));

		// Nothing new after the seq given.
		assertEquals("", field(poll(seq(json)), "lines"));
	}

	@Test
	public void testUpdatedMessageReplacesItsLine() {
		ChatMessage sent = web.service.sendMessage(web.lobby, "mine", false).join().get(0);
		long after = viewSeq();
		web.service.simulateMessageState(sent, ChatMessage.State.PUBLISHED, null);
		String lines = field(poll(after), "lines");
		assertTrue(lines, lines.contains("id=\"freechat-m" + sent.getID() + "\""));
		assertTrue(lines, lines.contains("data-update=\"1\""));
		assertTrue(lines, lines.contains("freechat-published"));
	}

	@Test
	public void testPanesAreRenewed() {
		long after = viewSeq();
		web.service.simulateTopic(web.lobby, WebFixture.OWN, "New & <shiny>");
		web.service.simulateOwnPresence(web.lobby, RoomView.OwnPresence.WAITING);
		String json = poll(after);
		assertTrue(field(json, "topic"), field(json, "topic").contains("New &amp; &lt;shiny&gt;"));
		assertTrue(field(json, "presence").contains("freechat-presence-waiting"));
	}

	@Test
	public void testReloads() {
		long after = viewSeq();
		assertTrue(updates.get(WebFixture.form(WebInterface.ROOM, "lobby", "after",
			Long.toString(after), "session", "1")).contains("\"reload\":true"));
		assertTrue(updates.get(WebFixture.form(WebInterface.ROOM, "lobby", "after", "x",
			"session", "42")).contains("\"reload\":true"));
		assertTrue(updates.get(WebFixture.form(WebInterface.ROOM, "other", "after", "1",
			"session", "42")).contains("\"reload\":true"));

		web.service.ignore(WebFixture.EVE);
		assertTrue(poll(after).contains("\"reload\":true"));
		assertTrue(poll(viewSeq()).contains("\"reload\":false"));

		after = viewSeq();
		web.service.part(web.lobby);
		web.service.join(web.lobby);
		assertTrue(poll(after).contains("\"reload\":true"));
	}

	@Test
	public void testTooManyEventsReload() {
		long after = viewSeq();
		for(int i = 0; i < EventLog.MAX_ENTRIES + 1; i++)
			web.service.simulateMessage(web.lobby, WebFixture.BOB, "m" + i, false);
		assertTrue(poll(after).contains("\"reload\":true"));
		assertTrue(poll(viewSeq() - 1).contains("\"reload\":false"));
	}

	@Test
	public void testRoomPageCarriesTheCursor() {
		Page page = web.roomPage.get(WebFixture.form(WebInterface.ROOM, "lobby"));
		assertTrue(page.hasScript());
		String html = page.getContent().generate();
		assertTrue(html, RoomPageTest.hasTag(html, "div", "id=\"freechat-log\"",
			"data-seq=\"" + viewSeq() + "\"", "data-session=\"" + FakeChatService.SESSION + "\"",
			"data-events=\"/Freechat/Events\"", "data-room=\"lobby\""));
		assertFalse(web.roomListPage.get(WebFixture.form()).hasScript());
	}
}
