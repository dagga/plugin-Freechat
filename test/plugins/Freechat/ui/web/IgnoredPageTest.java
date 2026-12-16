/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class IgnoredPageTest {

	private final WebFixture web = new WebFixture().inLobby();

	@Test
	public void testIgnoreFromTheMembersOfTheRooms() {
		assertTrue(web.ignoredPage().contains("You ignore nobody."));
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "<b>bob</b>");
		Reply reply = web.post(Actions.ACTION, Actions.IGNORE, Actions.TARGET, "BOB1");
		assertEquals("/Freechat/Ignored", reply.getLocation());
		assertEquals(1, web.service.getStatus().join().getIgnored().size());
		String html = web.ignoredPage();
		assertFalse(html, html.contains("<b>"));
		assertTrue(html, html.contains("&lt;b&gt;bob&lt;/b&gt;|BOB1"));
		assertTrue(html, html.contains(WebFixture.BOB));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"action\"",
			"value=\"unignore\""));
	}

	@Test
	public void testIgnoreByFullIDOfSomeoneAbsent() {
		web.post(Actions.ACTION, Actions.IGNORE, Actions.TARGET, " " + WebFixture.EVE + " ");
		assertTrue(web.service.calls.contains("ignore(" + WebFixture.EVE + ")"));
		web.post(Actions.ACTION, Actions.IGNORE, Actions.TARGET, "nobody");
		assertTrue(RoomPageTest.text(web.ignoredPage()).contains("No member matches \"nobody\""));
	}

	@Test
	public void testUnignore() {
		web.service.ignore(WebFixture.EVE);
		web.post(Actions.ACTION, Actions.UNIGNORE, Actions.IDENTITY, WebFixture.EVE);
		assertTrue(web.service.getStatus().join().getIgnored().isEmpty());
		assertTrue(RoomPageTest.text(web.ignoredPage()).contains("You no longer ignore"));
	}

	@Test
	public void testCannotIgnoreSelf() {
		web.post(Actions.ACTION, Actions.IGNORE, Actions.TARGET, WebFixture.OWN);
		assertTrue(web.service.getStatus().join().getIgnored().isEmpty());
		assertTrue(RoomPageTest.text(web.ignoredPage()).contains("You cannot ignore yourself."));
	}
}
