/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

import plugins.Freechat.chat.ChatException;
import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

public final class LiveUpdatesTest {

	private final WebFixture web = new WebFixture().inLobby();
	private final LiveUpdates updates = new LiveUpdates(web.service, web.log,
		web.scores);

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
		// Nothing happened: the answer has no panes, and the view is not even taken.
		web.service.calls.clear();
		assertEquals("{\"reload\":false,\"seq\":" + after + "}", poll(after));
		assertFalse(web.service.calls.toString(), web.service.calls.contains("getRoomView(lobby)"));
		String json;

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
		assertEquals("{\"reload\":false,\"seq\":" + seq(json) + "}", poll(seq(json)));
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

	@Test
	public void testRenamesChangeTheNamesShown() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		long after = viewSeq();
		web.service.simulateRename(WebFixture.BOB, "robert");
		String json = poll(after);
		assertTrue(json, json.contains("\"renames\":[{\"id\":\"" + WebFixture.BOB
			+ "\",\"name\":\"robert|BOB1\"}]"));
		assertTrue(field(json, "members").contains("robert|BOB1"));
	}

	@Test
	public void testStatusAndOtherRoomsReload() {
		long after = viewSeq();
		web.service.simulateProblem(ChatStatus.Problem.NETWORK_UNREACHABLE, true);
		assertTrue(poll(after).contains("\"reload\":true"));
		after = viewSeq();
		web.service.join(RoomName.parse("news"));
		assertTrue(poll(after).contains("\"reload\":true"));
	}

	@Test
	public void testFailuresRetryUnlessTheRoomOrThePluginIsGone() {
		FakeChatService starting = new FakeChatService() {
			@Override public CompletableFuture<ChatStatus> getStatus() {
				CompletableFuture<ChatStatus> future = new CompletableFuture<ChatStatus>();
				future.completeExceptionally(
					new ChatException(ChatException.Kind.NOT_READY, "starting"));
				return future;
			}
		};
		assertEquals(LiveUpdates.RETRY, new LiveUpdates(starting, web.log, web.scores).get(
			WebFixture.form(WebInterface.ROOM, "lobby", "after", "1", "session", "42")));

		long after = viewSeq();
		web.service.simulateStop();
		assertEquals(LiveUpdates.RELOAD, poll(after));
	}

	@Test
	public void testNoticesHaveAnIDAgainstDuplicates() {
		long after = viewSeq();
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		String json = poll(after);
		String id = "freechat-n" + seq(json);
		assertTrue(json, field(json, "lines").contains("id=\"" + id + "\""));
		assertTrue(web.lobbyPage().contains("id=\"" + id + "\""));
	}

	@Test
	public void testTimeNoteIsOutOfThePresence() {
		String json = poll(0);
		assertFalse(json, json.contains("freechat-time-note"));
		String html = web.lobbyPage();
		assertTrue(html, html.contains("id=\"freechat-time-note\""));
		assertTrue(html, RoomPageTest.hasTag(html, "div", "id=\"freechat-log\"",
			"data-max-lines=\"" + RoomPage.MAX_LINES + "\""));
	}

	@Test
	public void testNoNoticesOfIgnoredMembers() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		web.service.ignore(WebFixture.EVE);
		long after = viewSeq();
		web.service.simulateMemberJoined(web.lobby, WebFixture.EVE, "eve");
		web.service.simulateMemberLeft(web.lobby, WebFixture.BOB, ChatListener.Departure.LEFT);
		String lines = RoomPageTest.text(field(poll(after), "lines"));
		assertTrue(lines, lines.contains("bob|BOB1 left #lobby"));
		// As the page loaded anew, which hides them.
		assertFalse(lines, lines.contains("eve|EVE1"));
	}

	@Test
	public void testScoresInTheMembers() {
		long after = viewSeq();
		web.scoresByID.put(WebFixture.BOB, 42);
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		String members = field(poll(after), "members");
		assertTrue(members, RoomPageTest.text(members).contains("bob|BOB1 (42)"));
	}

	@Test
	public void testStatusChangedWhileThePageWasMade() {
		// The status changes between the status and the view which the page takes.
		FakeChatService service = new FakeChatService() {
			@Override public CompletableFuture<RoomView> getRoomView(RoomName room) {
				simulateProblem(ChatStatus.Problem.NETWORK_UNREACHABLE, true);
				return super.getRoomView(room);
			}
		};
		EventLog log = new EventLog(new EventLog.Clock() {
			@Override public long now() {
				return web.now;
			}
		});
		service.addListener(log);
		service.join(web.lobby);
		String html = new RoomPage(service, log, web.actions, WebFixture.PASSWORD, web.scores)
			.get(WebFixture.form(WebInterface.ROOM, "lobby")).getContent().generate();
		assertFalse(html, html.contains(Text.get("Problem.NETWORK_UNREACHABLE")));
		Matcher seq = Pattern.compile("data-seq=\"(\\d+)\"").matcher(html);
		assertTrue(html, seq.find());
		// The page does not show the problem: the script must reload it.
		assertEquals(LiveUpdates.RELOAD, new LiveUpdates(service, log, web.scores).get(
			WebFixture.form(WebInterface.ROOM, "lobby", "after", seq.group(1), "session",
				Long.toString(FakeChatService.SESSION))));
	}
}
