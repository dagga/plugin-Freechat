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
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatTopic;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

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

	@Test
	public void testTopicBroughtBackByAnIgnoreIsNotAChange() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, "bob");
		web.service.simulateMemberJoined(web.lobby, WebFixture.EVE, "eve");
		web.service.simulateTopic(web.lobby, WebFixture.BOB, "Release 0.2");
		web.service.simulateTopic(web.lobby, WebFixture.EVE, "Spam");
		web.service.ignore(WebFixture.EVE);
		List<Notice> notices = web.log.getNotices(web.lobby);
		Notice last = notices.get(notices.size() - 1);
		assertEquals(Notice.Type.TOPIC_NOW, last.getType());
		assertEquals("The topic is now: Release 0.2 (set by bob|BOB1)",
			RoomPageTest.text(LogLines.text(last, web.lobby)));

		String text = RoomPageTest.text(web.lobbyPage());
		assertTrue(text, text.contains("bob|BOB1 changed the topic to: Release 0.2"));
		assertTrue(text, text.contains("The topic is now: Release 0.2 (set by bob|BOB1)"));
		// The notices of an ignored member are hidden, as its messages.
		assertFalse(text, text.contains("eve|EVE1 joined"));
		assertFalse(text, text.contains("Spam"));
	}

	@Test
	public void testOlderTopicIsNotAChange() {
		ChatMember bob = new ChatMember(WebFixture.BOB, "bob", "bob|BOB1");
		web.log.topicChanged(100, web.lobby, new ChatTopic(web.lobby, "new", bob, web.now));
		web.log.topicChanged(101, web.lobby, new ChatTopic(web.lobby, "old", bob, web.now - 1000));
		web.log.topicChanged(102, web.lobby, null);
		List<Notice> notices = web.log.getNotices(web.lobby);
		assertEquals(Notice.Type.TOPIC, notices.get(notices.size() - 3).getType());
		assertEquals(Notice.Type.TOPIC_NOW, notices.get(notices.size() - 2).getType());
		assertEquals("There is no topic now.", LogLines.text(notices.get(notices.size() - 1),
			web.lobby));
	}

	@Test
	public void testStatusWindowForgetsAfterAnHour() {
		web.log.addInfo(null, "old");
		web.now += EventLog.STATUS_NOTICE_MILLIS / 2;
		web.log.addInfo(null, "recent");
		assertEquals(2, web.log.getNotices(null).size());
		web.now += EventLog.STATUS_NOTICE_MILLIS / 2 + 1;
		List<Notice> notices = web.log.getNotices(null);
		assertEquals(1, notices.size());
		assertEquals("recent", notices.get(0).getText());
		// The rooms keep their notices: they are the log of the room.
		web.log.addInfo(web.lobby, "kept");
		web.now += 2 * EventLog.STATUS_NOTICE_MILLIS;
		assertEquals("kept", web.log.getNotices(web.lobby).get(
			web.log.getNotices(web.lobby).size() - 1).getText());
	}

	@Test
	public void testStoppingReloadsEveryPage() {
		EventLog log = new EventLog(clock());
		log.serviceStopping(10);
		assertTrue(log.getUpdates(web.lobby, 9, 10).reload);
		assertFalse(log.getUpdates(web.lobby, 10, 10).reload);
	}

	@Test
	public void testEventsBeforeTheFirstHeardWereMissed() {
		EventLog log = new EventLog(clock());
		// Nothing heard yet: the page is up to date only if the service had nothing after it.
		assertFalse(log.getUpdates(web.lobby, 5, 5).reload);
		assertTrue(log.getUpdates(web.lobby, 5, 7).reload);
		log.memberJoined(8, web.lobby, new ChatMember(WebFixture.BOB, "bob", "bob|BOB1"));
		assertTrue(log.getUpdates(web.lobby, 6, 8).reload);
		EventLog.Updates updates = log.getUpdates(web.lobby, 7, 8);
		assertFalse(updates.reload);
		assertEquals(1, updates.entries.size());
		assertEquals(8, updates.seq);
	}

	@Test
	public void testRoomLeftAloneGetsNoMoreEntries() {
		ChatMessage message = web.service.simulateMessage(web.lobby, WebFixture.BOB, "x", false);
		EventLog log = new EventLog(clock());
		log.roomLeft(100, web.lobby);
		assertTrue(log.getUpdates(web.lobby, 99, 100).reload);
		log.messageUpdated(101, message);
		EventLog.Updates updates = log.getUpdates(web.lobby, 100, 101);
		assertFalse(updates.reload);
		assertTrue(updates.entries.isEmpty());
		assertTrue(log.getNotices(web.lobby).isEmpty());
	}

	private EventLog.Clock clock() {
		return new EventLog.Clock() {
			@Override public long now() {
				return web.now;
			}
		};
	}

	@Test
	public void testRenameNamesTheNoticesAnew() {
		web.service.simulateMemberJoined(web.lobby, WebFixture.BOB, null);
		assertTrue(RoomPageTest.text(web.lobbyPage()).contains("?|BOB1 joined #lobby"));
		web.service.simulateRename(WebFixture.BOB, "bob");
		String text = RoomPageTest.text(web.lobbyPage());
		assertTrue(text, text.contains("bob|BOB1 joined #lobby"));
		assertFalse(text, text.contains("?|BOB1"));
	}

	@Test
	public void testRenameOfWhoSetTheTopicIsNotAChange() {
		// The service tells the topic again when the name of its member changes.
		ChatMember unknown = new ChatMember(WebFixture.BOB, null, "?|BOB1");
		ChatMember bob = new ChatMember(WebFixture.BOB, "bob", "bob|BOB1");
		web.log.topicChanged(100, web.lobby, new ChatTopic(web.lobby, "News", unknown, web.now));
		int count = web.log.getNotices(web.lobby).size();
		web.log.memberRenamed(101, unknown, bob);
		web.log.topicChanged(102, web.lobby, new ChatTopic(web.lobby, "News", bob, web.now));
		assertEquals(count, web.log.getNotices(web.lobby).size());
		// The page still hears of it, and renews its topic.
		assertEquals(102, web.log.getUpdates(web.lobby, 101, 102).seq);
	}

	@Test
	public void testTopicSetBeforeTheJoinIsNotAChange() {
		ChatMember bob = new ChatMember(WebFixture.BOB, "bob", "bob|BOB1");
		RoomName news = RoomName.parse("news");
		web.now += 24 * 60 * 60 * 1000;
		web.service.join(news);
		long joined = web.now;
		web.log.topicChanged(100, news, new ChatTopic(news, "Old", bob,
			joined - EventLog.TOPIC_AGE_MILLIS - 1));
		web.log.topicChanged(101, news, new ChatTopic(news, "New", bob, joined));
		List<Notice> notices = web.log.getNotices(news);
		assertEquals("The topic is now: Old (set by bob|BOB1)",
			RoomPageTest.text(LogLines.text(notices.get(notices.size() - 2), news)));
		assertEquals("bob|BOB1 changed the topic to: New",
			RoomPageTest.text(LogLines.text(notices.get(notices.size() - 1), news)));
	}

	@Test
	public void testOlderClearedTopic() {
		ChatMember bob = new ChatMember(WebFixture.BOB, "bob", "bob|BOB1");
		web.log.topicChanged(100, web.lobby, new ChatTopic(web.lobby, "", bob, 1000));
		List<Notice> notices = web.log.getNotices(web.lobby);
		assertEquals("There is no topic now.", LogLines.text(notices.get(notices.size() - 1),
			web.lobby));
	}
}
