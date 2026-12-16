/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import plugins.Freechat.protocol.RoomName;

/** The POSTs of the forms, as fred gives them once it checked the full access. */
public final class ActionsTest {

	private final WebFixture web = new WebFixture().inLobby();

	@Test
	public void testWrongFormPasswordIsForbiddenAndDoesNothing() {
		web.service.calls.clear();
		for(String password : new String[] { "", "wrong", WebFixture.PASSWORD + "x" }) {
			Reply reply = web.actions.post(WebFixture.form(WebInterface.FORM_PASSWORD, password,
				Actions.ACTION, Actions.SAY, WebInterface.ROOM, "lobby", Actions.LINE, "hi"));
			assertEquals(403, reply.getStatus());
		}
		Reply reply = web.actions.post(WebFixture.form(Actions.ACTION, Actions.PART,
			WebInterface.ROOM, "lobby"));
		assertEquals(403, reply.getStatus());
		assertTrue(web.service.calls.toString(), web.service.calls.isEmpty());
	}

	@Test
	public void testMessageIsSentAndTheBrowserGoesBack() {
		Reply reply = web.say("hello <b>");
		assertEquals(303, reply.getStatus());
		assertEquals("/Freechat/Room?room=lobby", reply.getLocation());
		assertTrue(web.service.calls.contains("sendMessage(lobby, hello <b>, false)"));
		assertTrue(RoomPageTest.text(web.lobbyPage()).contains("<me|OWN1> hello <b> (sending)"));
	}

	@Test
	public void testCommands() {
		web.say("/me waves");
		assertTrue(web.service.calls.contains("sendMessage(lobby, waves, true)"));
		web.say("/me");
		assertTrue(web.service.calls.contains("sendMessage(lobby, , true)"));
		web.say("//etc");
		assertTrue(web.service.calls.contains("sendMessage(lobby, /etc, false)"));
		web.say("/topic News");
		assertTrue(web.service.calls.contains("setTopic(lobby, News)"));
		web.say("/topic");
		assertTrue(web.service.calls.contains("setTopic(lobby, )"));
		web.service.calls.clear();
		web.say("   ");
		assertTrue(web.service.calls.toString(), web.service.calls.isEmpty());
	}

	@Test
	public void testCtcpDelimiterIsNeverSent() {
		web.say("\u0001ACTION hi\u0001");
		assertTrue(web.service.calls.toString(),
			web.service.calls.contains("sendMessage(lobby, ACTION hi, false)"));
	}

	@Test
	public void testJoinAndPart() {
		Reply reply = web.say("/join #Hyphanet");
		assertEquals("/Freechat/Room?room=hyphanet", reply.getLocation());
		assertTrue(web.service.calls.contains("join(hyphanet)"));

		reply = web.say("/part #hyphanet");
		assertEquals("/Freechat/Room?room=lobby", reply.getLocation());
		assertTrue(web.service.calls.contains("part(hyphanet)"));
		assertTrue(RoomPageTest.text(web.lobbyPage()).contains("-!- You left #hyphanet."));

		reply = web.say("/part");
		assertEquals("/Freechat/", reply.getLocation());
		assertTrue(web.service.calls.contains("part(lobby)"));
		assertTrue(RoomPageTest.text(web.roomListPage()).contains("You left #lobby."));
	}

	@Test
	public void testJoinAndLeaveForms() {
		Reply reply = web.actions.post(WebFixture.form(WebInterface.FORM_PASSWORD,
			WebFixture.PASSWORD, Actions.ACTION, Actions.JOIN, WebInterface.ROOM, "#News"));
		assertEquals("/Freechat/Room?room=news", reply.getLocation());
		assertEquals(2, web.service.getStatus().join().getJoinedRooms().size());

		reply = web.actions.post(WebFixture.form(WebInterface.FORM_PASSWORD,
			WebFixture.PASSWORD, Actions.ACTION, Actions.PART, WebInterface.ROOM, "news"));
		assertEquals("/Freechat/", reply.getLocation());
		assertEquals(1, web.service.getStatus().join().getJoinedRooms().size());

		reply = web.actions.post(WebFixture.form(WebInterface.FORM_PASSWORD,
			WebFixture.PASSWORD, Actions.ACTION, Actions.JOIN, WebInterface.ROOM, "<bad room>"));
		assertEquals("/Freechat/", reply.getLocation());
		String html = web.roomListPage();
		assertTrue(html, RoomPageTest.text(html).contains("Invalid room name: A room name has"));
		assertFalse(html, html.contains("<bad"));
	}

	@Test
	public void testInvalidLinesAreToldInTheLog() {
		web.say("/quit <now>");
		web.say("/msg bob hi");
		web.say("/join");
		web.say("/join #a #b");
		web.say("/join #café");
		String text = RoomPageTest.text(web.lobbyPage());
		assertTrue(text, text.contains("Unknown command: /quit. Type /help"));
		assertTrue(text, text.contains("/msg does not exist in Freechat yet"));
		assertTrue(text, text.contains("/join needs an argument"));
		assertTrue(text, text.contains("Too many arguments for /join"));
		assertTrue(text, text.contains("Invalid room name: A room name has only"));
		assertTrue(web.lobbyPage().contains("freechat-error"));
	}

	@Test
	public void testHelp() {
		web.say("/help");
		String text = RoomPageTest.text(web.lobbyPage());
		assertTrue(text, text.contains("/join #room: join a room"));
		assertTrue(text, text.contains("/ignore name|ID"));
	}

	@Test
	public void testFailuresOfTheServiceAreToldInTheLog() {
		web.service.setActiveIdentity(WebFixture.OTHER_OWN);
		web.say("hello");
		String text = RoomPageTest.text(web.lobbyPage());
		assertTrue(text, text.contains("A switch of identity is in progress: you cannot write"));
	}

	@Test
	public void testIgnoreAndUnignore() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		web.service.simulateMemberJoined(web.lobby, WebFixture.EVE, "bob");
		web.say("/ignore bob");
		String text = RoomPageTest.text(web.lobbyPage());
		assertTrue(text, text.contains("Several members match \"bob\": bob|"));
		assertTrue(text, text.contains("bob|BOB1") && text.contains("bob|EVE1, "));
		web.say("/ignore nobody");
		assertTrue(RoomPageTest.text(web.lobbyPage()).contains("No member matches \"nobody\""));
		web.say("/ignore me|OWN1");
		web.say("/ignore bob|EVE1");
		assertTrue(RoomPageTest.text(web.lobbyPage()),
			web.service.calls.contains("ignore(" + WebFixture.EVE + ")"));
		assertEquals(1, web.service.getStatus().join().getIgnored().size());
		web.say("/ignore " + WebFixture.OWN);
		assertTrue(RoomPageTest.text(web.lobbyPage()).contains("You cannot ignore yourself."));
		assertEquals(1, web.service.getStatus().join().getIgnored().size());

		web.say("/unignore EVE");
		assertTrue(web.service.calls.contains("unignore(" + WebFixture.EVE + ")"));
		assertTrue(web.service.getStatus().join().getIgnored().isEmpty());
	}

	@Test
	public void testAutomaticReloadIsKept() {
		Reply reply = web.actions.post(WebFixture.form(WebInterface.FORM_PASSWORD,
			WebFixture.PASSWORD, Actions.ACTION, Actions.SAY, WebInterface.ROOM, "lobby",
			Actions.AUTO, "1", Actions.LINE, "hi"));
		assertEquals("/Freechat/Room?room=lobby&auto=1", reply.getLocation());
	}

	@Test
	public void testInvalidHiddenRoomGoesHome() {
		Reply reply = web.actions.post(WebFixture.form(WebInterface.FORM_PASSWORD,
			WebFixture.PASSWORD, Actions.ACTION, Actions.SAY, WebInterface.ROOM, "../x",
			Actions.LINE, "hi"));
		assertEquals("/Freechat/", reply.getLocation());
		assertFalse(web.service.calls.toString(), web.service.calls.toString().contains("hi"));
		assertEquals(RoomName.parse("lobby"),
			web.service.getStatus().join().getJoinedRooms().get(0));
	}
}
