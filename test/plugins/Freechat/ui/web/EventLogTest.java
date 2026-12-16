/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.RoomView;

public final class EventLogTest {

	private final WebFixture web = new WebFixture().inLobby();

	@Test
	public void testNoticesOfTheEventsWithTheirSeqs() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		web.service.simulateTopic(web.lobby, WebFixture.BOB, "");
		web.service.simulateMemberLeft(web.lobby, WebFixture.BOB, ChatListener.Departure.LEFT);
		List<Notice> notices = web.log.getNotices(web.lobby);
		assertEquals(Notice.Type.PRESENCE, notices.get(notices.size() - 4).getType());
		assertEquals(Notice.Type.JOINED, notices.get(notices.size() - 3).getType());
		assertEquals(Notice.Type.TOPIC, notices.get(notices.size() - 2).getType());
		assertEquals(Notice.Type.LEFT, notices.get(notices.size() - 1).getType());
		for(int i = 1; i < notices.size(); i++)
			assertTrue(notices.get(i - 1).getSeq() < notices.get(i).getSeq());
		assertEquals("bob|BOB1 cleared the topic",
			RoomPageTest.text(LogLines.text(notices.get(notices.size() - 2), web.lobby)));
	}

	@Test
	public void testBoundedPerRoom() {
		for(int i = 0; i < EventLog.MAX_NOTICES + 10; i++)
			web.log.addInfo(web.lobby, "line " + i);
		List<Notice> notices = web.log.getNotices(web.lobby);
		assertEquals(EventLog.MAX_NOTICES, notices.size());
		assertEquals("line " + (EventLog.MAX_NOTICES + 9),
			notices.get(notices.size() - 1).getText());
		assertTrue(notices.get(0).isLocal());
	}

	@Test
	public void testRoomLeftForgetsItsLogAndRejoinStartsAgain() {
		web.log.addError(web.lobby, "an error");
		web.service.part(web.lobby);
		assertTrue(web.log.getNotices(web.lobby).isEmpty());
		// The leaving edition is out: no log shows it.
		web.service.simulateOwnPresence(web.lobby, RoomView.OwnPresence.ABSENT);
		assertTrue(web.log.getNotices(web.lobby).isEmpty());
		web.service.join(web.lobby);
		List<Notice> notices = web.log.getNotices(web.lobby);
		assertEquals(1, notices.size());
		assertEquals(RoomView.OwnPresence.WAITING, notices.get(0).getPresence());
	}

	@Test
	public void testRejoinWhileLeaving() {
		web.service.part(web.lobby);
		web.service.join(web.lobby);
		assertTrue(web.log.getNotices(web.lobby).isEmpty());
		web.service.simulateOwnPresence(web.lobby, RoomView.OwnPresence.ABSENT);
		List<Notice> notices = web.log.getNotices(web.lobby);
		assertEquals(2, notices.size());
		assertEquals(RoomView.OwnPresence.ABSENT, notices.get(0).getPresence());
		assertEquals(RoomView.OwnPresence.WAITING, notices.get(1).getPresence());
	}

	@Test
	public void testStatusWindow() {
		web.log.addInfo(null, "hello");
		assertEquals("hello", web.log.getNotices(null).get(0).getText());
		assertTrue(web.log.getNotices(web.lobby).size() > 0);
	}
}
