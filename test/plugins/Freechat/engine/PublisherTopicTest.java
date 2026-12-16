/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import freenet.support.Logger;
import freenet.support.Logger.LogLevel;
import freenet.support.LoggerHook;

import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.Topic;
import plugins.Freechat.store.OwnTopic;
import plugins.Freechat.store.PendingSwitch;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.wot.OwnIdentity;

/** The topic of the identity, kept by the store: doc/protocol.md section 5. */
public final class PublisherTopicTest extends PublisherTestBase {

	@Test
	public void topicIsStoredAndRepeatedAfterARestart() throws IOException {
		startPresent();
		executor.advance(MINUTE + 10 * SECOND);
		assertTrue(setTopic(ROOM, "news"));
		assertEquals(new OwnTopic("news", ManualExecutor.START + MINUTE + 10 * SECOND),
			store.getOwnTopic(ALICE.getID(), ROOM.toString()));
		executor.advance(2 * SECOND);
		Insert topic = inserter.last();
		assertEquals(new Topic("news", START_SECONDS + 60), topic.decode().getTopic());
		succeed(topic);

		restart(ALICE);
		Insert join = inserter.last();
		assertEquals(3, insertCount());
		assertTrue(join.presenceEdition);
		assertEquals(2, join.edition);
		assertEquals(new Topic("news", START_SECONDS + 60), join.decode().getTopic());
		succeed(join);
		executor.advance(Publisher.MAX_PRESENCE_INTERVAL);
		assertEquals(4, insertCount());
		assertEquals(new Topic("news", START_SECONDS + 60),
			inserter.last().decode().getTopic());
	}

	@Test
	public void topicBelongsToTheIdentityAcrossASwitchAndBack() throws IOException {
		startPresent();
		setTopic(ROOM, "alice's");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		assertNotNull(switchTo(BOB));
		store.raiseCounters(BOB.getID(), ROOM.toString(), 0, 0);
		executor.advance(StateStore.MEMBER_EXPIRY);
		Insert bobJoin = inserter.last();
		assertEquals(BOB.getInsertURI(), bobJoin.insertURI);
		assertNull(bobJoin.decode().getTopic());
		succeed(bobJoin);
		setTopic(ROOM, "bob's");
		executor.advance(2 * SECOND);
		assertEquals("bob's", inserter.last().decode().getTopic().getText());
		succeed(inserter.last());

		assertNotNull(switchTo(ALICE));
		executor.advance(StateStore.MEMBER_EXPIRY);
		Insert aliceJoin = inserter.last();
		assertEquals(ALICE.getInsertURI(), aliceJoin.insertURI);
		assertEquals(new Topic("alice's", START_SECONDS), aliceJoin.decode().getTopic());
		assertEquals("bob's", store.getOwnTopic(BOB.getID(), ROOM.toString()).getText());
	}

	@Test
	public void switchingBackAtOnceKeepsTheTopic() throws IOException {
		startPresent();
		setTopic(ROOM, "news");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		assertNotNull(switchTo(BOB));
		assertNull(switchTo(ALICE));
		Insert join = inserter.last();
		assertEquals(ALICE.getInsertURI(), join.insertURI);
		assertEquals(new Topic("news", START_SECONDS), join.decode().getTopic());
	}

	@Test
	public void joinAgainDuringTheLeavingInsertStartsWithoutTopic() throws IOException {
		startPresent();
		setTopic(ROOM, "news");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		assertTrue(part(ROOM));
		assertNull(store.getOwnTopic(ALICE.getID(), ROOM.toString()));
		Insert leaving = inserter.last();
		assertEquals(Presence.LEAVING, leaving.decode().getPresence());
		// The leaving edition still repeats the topic.
		assertEquals("news", leaving.decode().getTopic().getText());
		assertTrue(join(ROOM));
		succeed(leaving);
		Insert join = inserter.last();
		assertEquals(Presence.HERE, join.decode().getPresence());
		assertNull(join.decode().getTopic());
		assertNull(store.getOwnTopic(ALICE.getID(), ROOM.toString()));
		succeed(join);
		executor.advance(Publisher.MAX_PRESENCE_INTERVAL);
		assertTrue(inserter.last().presenceEdition);
		assertNull(inserter.last().decode().getTopic());
	}

	@Test
	public void joinAgainBeforeTheLeavingEditionStartsWithoutTopic() throws IOException {
		startPresent();
		setTopic(ROOM, "news");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		send(ROOM, "hello");
		executor.advance(2 * SECOND);
		Insert message = inserter.last();
		assertEquals("news", message.decode().getTopic().getText());
		part(ROOM);
		join(ROOM);
		succeed(message);
		// No leaving edition: the follow-up comes as usual, without the topic.
		executor.advance(Publisher.MAX_FOLLOW_UP_DELAY);
		assertEquals(4, insertCount());
		Insert followUp = inserter.last();
		assertEquals(Presence.HERE, followUp.decode().getPresence());
		assertNull(followUp.decode().getTopic());
		assertNull(store.getOwnTopic(ALICE.getID(), ROOM.toString()));
	}

	@Test
	public void topicWhichTheStoreFailedToWriteIsWrittenBeforeTheNextInsert()
			throws IOException {
		startPresent();
		setStoreWritable(false);
		assertTrue(setTopic(ROOM, "news"));
		assertNull(store.getOwnTopic(ALICE.getID(), ROOM.toString()));
		// The edition waits for the write, with growing delays.
		executor.advance(2 * SECOND);
		assertEquals(1, insertCount());
		executor.advance(shortestRetry(1));
		assertEquals(1, insertCount());
		setStoreWritable(true);
		executor.advance(shortestRetry(2));
		assertEquals(2, insertCount());
		assertEquals(new Topic("news", START_SECONDS), inserter.last().decode().getTopic());
		assertEquals(new OwnTopic("news", ManualExecutor.START),
			store.getOwnTopic(ALICE.getID(), ROOM.toString()));
	}

	@Test
	public void partWithAnUnwrittenTopicRepeatsItInTheLeavingEdition() throws IOException {
		startPresent();
		setStoreWritable(false);
		assertTrue(setTopic(ROOM, "news"));
		setStoreWritable(true);
		assertTrue(part(ROOM));
		Insert leaving = inserter.last();
		assertEquals(2, insertCount());
		assertEquals(Presence.LEAVING, leaving.decode().getPresence());
		assertEquals(new Topic("news", START_SECONDS), leaving.decode().getTopic());
		assertNull(store.getOwnTopic(ALICE.getID(), ROOM.toString()));
	}

	@Test
	public void unwrittenTopicInTheLeavingEditionKeepsATimeWhichNeverGoesBack()
			throws IOException {
		startPresent();
		setTopic(ROOM, "first");
		executor.advance(2 * SECOND);
		succeed(inserter.last());
		// The clock of the node moves back, then the store fails to write the new topic.
		executor.moveClock(-30 * MINUTE);
		setStoreWritable(false);
		assertTrue(setTopic(ROOM, "second"));
		setStoreWritable(true);
		assertTrue(part(ROOM));
		Insert leaving = inserter.last();
		assertEquals(Presence.LEAVING, leaving.decode().getPresence());
		// Readers keep the topic with the latest time: an earlier one would be ignored.
		assertEquals(new Topic("second", START_SECONDS),
			leaving.decode().getTopic());
	}

	@Test
	public void unwrittenTopicIsLoggedAsLostWhenTheIdentityStopsPublishing()
			throws IOException {
		startPresent();
		setStoreWritable(false);
		assertTrue(setTopic(ROOM, "news"));
		// A switch which the store already holds: the publisher writes nothing to switch.
		setStoreWritable(true);
		assertNotNull(store.switchIdentity(BOB.getID(), random));
		setStoreWritable(false);
		List<String> lost = logLostTopics(() -> {
			assertNotNull(switchTo(BOB));
		});
		assertEquals(1, lost.size());
		setStoreWritable(true);
		assertNull(store.getOwnTopic(ALICE.getID(), ROOM.toString()));
		assertEquals(1, insertCount());
	}

	@Test
	public void unwrittenTopicIsLoggedAsLostAtTermination() throws IOException {
		startPresent();
		setStoreWritable(false);
		assertTrue(setTopic(ROOM, "news"));
		List<String> lost = logLostTopics(() -> terminate());
		assertEquals(1, lost.size());
		setStoreWritable(true);
		assertNull(store.getOwnTopic(ALICE.getID(), ROOM.toString()));
		executor.advance(60 * MINUTE);
		assertEquals(1, insertCount());
	}

	/** Runs the code, and returns the errors of the publisher which say a topic is lost. */
	private static List<String> logLostTopics(Runnable code) {
		final List<String> lines = new ArrayList<String>();
		LoggerHook hook = new LoggerHook(LogLevel.MINIMAL) {
			@Override
			public void log(Object o, Class<?> source, String message, Throwable e,
					LogLevel priority) {
				if(source == Publisher.class && priority == LogLevel.ERROR
						&& message.endsWith("it is lost"))
					lines.add(message);
			}
		};
		LogLevel threshold = Logger.globalGetThresholdNew();
		Logger.globalAddHook(hook);
		Logger.globalSetThreshold(LogLevel.MINIMAL);
		try {
			code.run();
		} finally {
			Logger.globalSetThreshold(threshold);
			Logger.globalRemoveHook(hook);
			Logger.destroyChainIfEmpty();
		}
		return lines;
	}

	private boolean setTopic(final RoomName room, final String text) {
		return call(() -> publisher.setTopic(room, text));
	}

	private PendingSwitch switchTo(final OwnIdentity identity) {
		return call(() -> publisher.switchIdentity(identity));
	}
}
