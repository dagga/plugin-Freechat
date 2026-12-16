/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import freenet.support.HTMLNode;
import plugins.Freechat.chat.ChatMember;

public final class HtmlTest {

	private static final String ID = "LXR1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";

	@Test
	public void testNameIsEscapedByTheNode() {
		HTMLNode parent = new HTMLNode("div");
		Html.member(parent, new ChatMember(ID, "x", "<script>alert(\"x\")</script>&|LXR1"));
		String html = parent.generate();
		assertFalse(html, html.contains("<script"));
		assertTrue(html,
			html.contains("&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;&amp;|LXR1"));
		assertTrue(html, html.contains("title=\"" + ID + "\""));
	}

	@Test
	public void testNameReplacesControlsAndIsIsolated() {
		assertEquals("⁨a�b�c�d�e�|LXR1⁩",
			Html.name(new ChatMember(ID, "x", "a‮b\u0007c​d⁩e⁨|LXR1")));
		assertEquals("⁨élève_日本|LXR1⁩",
			Html.name(new ChatMember(ID, "x", "élève_日本|LXR1")));
	}

	@Test
	public void testMemberIsABdi() {
		HTMLNode parent = new HTMLNode("div");
		Html.member(parent, new ChatMember(ID, "x", "שלום|LXR1"));
		String html = parent.generate();
		assertTrue(html, html.contains("<bdi "));
		assertTrue(html, html.contains("class=\"freechat-nick\""));
	}

	@Test
	public void testLongNameIsShortened() {
		StringBuilder nickname = new StringBuilder();
		for(int i = 0; i < 1000; i++)
			nickname.append('x');
		String name = Html.harmless(nickname + "|LXR1", Html.MAX_NAME_LENGTH);
		assertEquals(Html.MAX_NAME_LENGTH + 1, name.length());
		assertTrue(name, name.endsWith("x…"));
	}

	@Test
	public void testTimeIsUTCWithMillisForTheScript() {
		HTMLNode parent = new HTMLNode("div");
		Html.time(parent, 1767225600000L + (21 * 60 + 3) * 60000L + 5000);
		String html = parent.generate();
		assertTrue(html, html.contains("[21:03]"));
		assertTrue(html, html.contains("2026-01-01 21:03:05 UTC"));
		assertTrue(html, html.contains("data-time=\"1767301385000\""));
	}

	@Test
	public void testFormCarriesTheFormPassword() {
		HTMLNode parent = new HTMLNode("div");
		Html.form(parent, "/Freechat/", "pass\"word");
		String html = parent.generate();
		assertTrue(html, RoomPageTest.hasTag(html, "form", "method=\"post\"",
			"action=\"/Freechat/\""));
		assertTrue(html, RoomPageTest.hasTag(html, "input", "name=\"formPassword\"",
			"value=\"pass&quot;word\""));
	}
}
