/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import plugins.Freechat.engine.ReaderFakes.Member;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.InvalidEditionException;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.OwnIdentity;

/**
 * Two nodes talk: what the {@link Publisher} of one inserts, the {@link RoomReader} of the other
 * one reads, over a {@link SimulatedFreenet}. Each scenario runs with several seeds, and the
 * rules which every conversation must respect are checked at its end, see
 * {@link Conversation#check()}.
 */
public final class ConversationTest {

	private static final RoomName ROOM = RoomName.parse("hyphanet");
	private static final long SECOND = 1000;
	private static final long MINUTE = 60 * SECOND;
	private static final int SEEDS = 12;

	private static final Member ALICE = new Member("alice", 2);
	private static final Member BOB = new Member("bob", 3);

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private final List<Conversation> conversations = new ArrayList<Conversation>();

	@After
	public void closeStores() throws IOException {
		for(Conversation conversation : conversations) {
			conversation.aliceStore.close();
			conversation.bobStore.close();
		}
	}

	/** Alice writes, Bob reads. */
	private final class Conversation implements ReaderListener, PublisherListener {
		final String name;
		final Random random;
		final ManualExecutor executor = new ManualExecutor();
		final SimulatedFreenet network;
		final File aliceDirectory;
		StateStore aliceStore;
		final StateStore bobStore;
		Publisher publisher;
		final RoomReader reader;

		/** When each message was sent and received, by text. */
		final Map<String, Long> sent = new LinkedHashMap<String, Long>();
		final Map<String, Long> received = new LinkedHashMap<String, Long>();
		final List<String> failures = new ArrayList<String>();
		final List<String> presence = new ArrayList<String>();
		/** The numbers of the attempts made before each restart of the publisher. */
		final Set<String> keysBeforeRestart = new HashSet<String>();
		final Set<String> inMemoryAtRestart = new HashSet<String>();
		private final Set<String> published = new HashSet<String>();
		private int nextMessage = 0;

		Conversation(String scenario, long seed) throws IOException {
			name = scenario + " seed " + seed;
			random = new Random(seed);
			network = new SimulatedFreenet(executor, seed + 1000);
			network.addMember(ALICE.id, ALICE.insertURI, ALICE.requestURI);
			network.addMember(BOB.id, BOB.insertURI, BOB.requestURI);

			aliceDirectory = folder.newFolder();
			aliceStore = new StateStore(aliceDirectory);
			aliceStore.switchIdentity(ALICE.id, random);
			aliceStore.joinRoom(ROOM.toString());
			aliceStore.raiseCounters(ALICE.id, ROOM.toString(), 1, 0);

			bobStore = new StateStore(folder.newFolder());
			bobStore.switchIdentity(BOB.id, random);
			bobStore.joinRoom(ROOM.toString());
			// Known in the room, so that Bob notices her return within about 10 min.
			bobStore.recordMemberEdition(ROOM.toString(), ALICE.id, 0, ManualExecutor.START);
			SimulatedFreenet.Node bobNode = network.new Node();
			reader = new RoomReader(executor, bobNode, bobNode, new Directory(), bobStore,
				random, this, new Executor() {
					@Override public void execute(Runnable command) {
						// The known members are not written to the disk.
					}
				});
			conversations.add(this);
			reader.start();
			startPublisher();
		}

		private void startPublisher() {
			SimulatedFreenet.Node node = network.new Node();
			publisher = new Publisher(executor, aliceStore, network, node, node,
				new SeenSource() {
					@Override public List<String> getPresentMembers(RoomName room) {
						return Collections.emptyList();
					}
				}, this, random);
			call(() -> {
				publisher.start(ALICE.own());
				return null;
			});
		}

		void restartPublisher() throws IOException {
			for(SimulatedFreenet.Attempt attempt : network.attempts)
				keysBeforeRestart.add(attempt.key);
			for(String text : sent.keySet())
				if(!published.contains(text))
					inMemoryAtRestart.add(text);
			call(() -> {
				publisher.terminate();
				return null;
			});
			aliceStore.close();
			aliceStore = new StateStore(aliceDirectory);
			startPublisher();
		}

		<T> T call(final Callable<T> code) {
			final List<T> result = new ArrayList<T>();
			executor.execute(new Runnable() {
				@Override public void run() {
					try {
						result.add(code.call());
					} catch(Exception e) {
						throw new AssertionError(name, e);
					}
				}
			});
			advance(0);
			return result.get(0);
		}

		/** Lets the time pass, and checks the number of inserts in flight on the way. */
		void advance(long millis) {
			long end = executor.elapsedMillis() + millis;
			while(true) {
				long next = executor.delayToNext();
				if(next < 0 || executor.elapsedMillis() + next > end)
					break;
				executor.advance(next);
				assertTrue(name, network.running() <= Publisher.MAX_INSERTS_IN_FLIGHT);
			}
			executor.advance(end - executor.elapsedMillis());
		}

		/** Until Bob sees Alice. */
		void meet() {
			for(int i = 0; i < 40 && presence.isEmpty(); i++)
				advance(MINUTE);
			assertEquals(name, Arrays.asList("joined"), presence);
		}

		/** Sends one message of at least the given size. */
		void send(int bytes) {
			StringBuilder text = new StringBuilder("message " + nextMessage++ + " ");
			while(text.length() < bytes)
				text.append((char) ('a' + text.length() % 26));
			final String line = text.toString();
			sent.put(line, executor.elapsedMillis());
			assertNotNull(name, call(() -> publisher.sendMessage(ROOM, line, false)));
		}

		/** Sends messages separated by the gap &plusmn; 50 %. */
		void talk(int messages, long gap, int bytes) {
			for(int i = 0; i < messages; i++) {
				advance(gap / 2 + random.nextInt((int) gap));
				send(bytes);
			}
		}

		void part() {
			assertTrue(name, call(() -> publisher.part(ROOM)));
		}

		/** The latencies of the messages received, from their sending, sorted. */
		List<Long> latencies() {
			List<Long> latencies = new ArrayList<Long>();
			for(Map.Entry<String, Long> entry : received.entrySet())
				latencies.add(entry.getValue() - sent.get(entry.getKey()));
			Collections.sort(latencies);
			return latencies;
		}

		/**
		 * What holds for every conversation, once it is quiet:
		 * <ul>
		 * <li>each message is received exactly once, except one whose every edition was lost or
		 *     hidden, see {@link #carriedTexts()}, or which was not published when the node
		 *     stopped;</li>
		 * <li>each message sent was published, and none was reported as failed;</li>
		 * <li>an edition is inserted again with other data only as section 5 allows.</li>
		 * </ul>
		 */
		void check() {
			// A presence edition may be in flight.
			for(int i = 0; i < 600 && network.running() > 0; i++)
				advance(SECOND);
			assertFalse(name, aliceStore.isInsertInFlight(ALICE.id, ROOM.toString()));
			assertEquals(name, Collections.<String>emptyList(), failures);
			Set<String> carried = carriedTexts();
			for(String text : sent.keySet()) {
				String message = name + ": " + text.substring(0, Math.min(14, text.length()))
					+ " sent at " + (sent.get(text) - ManualExecutor.START) / SECOND;
				if(!inMemoryAtRestart.contains(text))
					assertTrue(message + " was not published", published.contains(text));
				if(carried.contains(text))
					assertTrue(message + " was not received", received.containsKey(text));
				else
					assertTrue(message + " was in no edition which could be found",
						inMemoryAtRestart.contains(text) || !network.lost.isEmpty()
							|| !keysBeforeRestart.isEmpty());
			}
			checkKeys();
		}

		/**
		 * The texts of the editions which could be found, up to two missing ones in a row: those
		 * hide the member until it expires (section 6), whether they were lost or whether the
		 * node stopped before it inserted them again.
		 */
		private Set<String> carriedTexts() {
			long last = -1;
			for(SimulatedFreenet.Attempt attempt : network.attempts)
				last = Math.max(last, attempt.edition);
			Set<String> carried = new HashSet<String>();
			int missing = 0;
			for(long edition = 1; edition <= last && missing < 2; edition++) {
				byte[] data = network.findable(network.key(ALICE.requestURI, ROOM.toString(),
					edition));
				missing = data == null ? missing + 1 : 0;
				if(data != null)
					carried.addAll(texts(data));
			}
			return carried;
		}

		private void checkKeys() {
			Map<String, SimulatedFreenet.Attempt> last =
				new HashMap<String, SimulatedFreenet.Attempt>();
			for(SimulatedFreenet.Attempt attempt : network.attempts) {
				SimulatedFreenet.Attempt before = last.put(attempt.key, attempt);
				if(before == null || keysBeforeRestart.contains(attempt.key))
					continue;
				String message = name + ": edition " + attempt.edition + " at "
					+ (attempt.start - ManualExecutor.START) / SECOND;
				assertEquals(message + " inserted again after a success or a collision",
					TransportFailure.Kind.TRANSIENT, before.failure);
				if(Arrays.equals(before.data, attempt.data))
					continue;
				long oldest = before.start;
				for(String text : texts(before.data))
					oldest = Math.min(oldest, sent.get(text));
				assertTrue(message + " changed too early",
					attempt.start - oldest > Publisher.MAX_MESSAGE_DELAY);
			}
		}

		private List<String> texts(byte[] data) {
			List<String> texts = new ArrayList<String>();
			try {
				for(Message message : EditionDecoder.decode(data, ROOM,
						executor.currentTimeMillis() / 1000).getMessages())
					texts.add(message.getText());
			} catch(InvalidEditionException e) {
				throw new AssertionError(name, e);
			}
			return texts;
		}

		// The reading side.

		@Override public void memberJoined(RoomName room, String identityID) {
			presence.add("joined");
		}

		@Override public void memberLeft(RoomName room, String identityID,
				Departure departure) {
			presence.add("left " + departure);
		}

		@Override public void messageReceived(IncomingMessage message) {
			Long before = received.put(message.getText(), executor.elapsedMillis());
			assertEquals(name + ": received twice: " + message.getText(), null, before);
		}

		@Override public void topicChanged(RoomName room, IncomingTopic topic) {
		}

		@Override public void problemStarted(Problem problem, String detail) {
		}

		@Override public void problemEnded(Problem problem) {
		}

		// The publishing side.

		@Override public void messageQueued(OutgoingMessage message) {
		}

		@Override public void messagePublished(OutgoingMessage message, long number,
				long messageTime, long insertTime) {
			assertTrue(name + ": published twice", published.add(message.getText()));
		}

		@Override public void messageFailed(OutgoingMessage message, FailureReason reason) {
			failures.add(message.getText() + " " + reason);
		}

		@Override public void ownPresenceChanged(RoomName room, OwnPresence presence) {
		}
	}

	/** WoT of Bob's node, where Alice is the only member. */
	private static final class Directory implements MemberDirectory {
		@Override public CompletableFuture<List<Identity>> getMembers(String view) {
			return CompletableFuture.completedFuture(
				Arrays.asList(ALICE.identity(BOB.id, 10)));
		}

		@Override public CompletableFuture<Identity> getIdentity(String id, String view) {
			return CompletableFuture.completedFuture(null);
		}

		@Override public CompletableFuture<List<OwnIdentity>> getOwnIdentities() {
			return CompletableFuture.completedFuture(Arrays.asList(BOB.own()));
		}
	}

	/** What a scenario changes in the network. */
	private interface Setup {
		void apply(SimulatedFreenet network);
	}

	private Conversation met(String scenario, long seed, Setup setup) throws IOException {
		Conversation conversation = new Conversation(scenario, seed);
		conversation.meet();
		setup.apply(conversation.network);
		return conversation;
	}

	private static long percentile(List<Long> sorted, int percent) {
		return sorted.get(Math.min(sorted.size() - 1, sorted.size() * percent / 100));
	}

	private static void assertLatency(String scenario, List<Long> latencies, long median,
			long p90) {
		Collections.sort(latencies);
		String text = scenario + ": median " + percentile(latencies, 50) / 1000.0 + " s, p90 "
			+ percentile(latencies, 90) / 1000.0 + " s, max "
			+ percentile(latencies, 100) / 1000.0 + " s";
		assertTrue(text, percentile(latencies, 50) <= median);
		assertTrue(text, percentile(latencies, 90) <= p90);
	}

	// Scenarios ------------------------------------------------------------------------------

	/** With one insert at a time, the median is 53 s and the 90th percentile 76 s here. */
	@Test
	public void activeConversation() throws IOException {
		List<Long> latencies = new ArrayList<Long>();
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("active", seed, network -> {});
			conversation.talk(25, 20 * SECOND, 100);
			conversation.advance(5 * MINUTE);
			conversation.check();
			assertEquals(25, conversation.received.size());
			latencies.addAll(conversation.latencies());
		}
		assertLatency("active", latencies, 36 * SECOND, 45 * SECOND);
	}

	@Test
	public void messagesAfterSilences() throws IOException {
		List<Long> latencies = new ArrayList<Long>();
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("silences", seed, network -> {});
			conversation.talk(6, 12 * MINUTE, 100);
			conversation.advance(5 * MINUTE);
			conversation.check();
			latencies.addAll(conversation.latencies());
		}
		assertLatency("silences", latencies, 36 * SECOND, 45 * SECOND);
	}

	/** Two texts fill an edition: nothing, or nearly nothing, is repeated. */
	@Test
	public void largeMessagesArrivingOutOfOrder() throws IOException {
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("large", seed, network -> {
				network.reception = 60 * SECOND;
				network.receptionJitter = 50 * SECOND;
				network.insertDuration = 120 * SECOND;
				network.insertJitter = 50 * SECOND;
			});
			conversation.talk(25, 15 * SECOND, 400);
			conversation.advance(12 * MINUTE);
			conversation.check();
			assertEquals(conversation.name, 25, conversation.received.size());
		}
	}

	@Test
	public void burstsLongerThanAnEdition() throws IOException {
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("bursts", seed, network -> {
				network.receptionJitter = 20 * SECOND;
			});
			for(int burst = 0; burst < 3; burst++) {
				for(int i = 0; i < 18; i++)
					conversation.send(350);
				conversation.advance(4 * MINUTE);
			}
			conversation.advance(12 * MINUTE);
			conversation.check();
			assertEquals(conversation.name, 54, conversation.received.size());
		}
	}

	@Test
	public void lostEditions() throws IOException {
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("lost", seed, network -> {
				network.receptionJitter = 15 * SECOND;
				network.insertJitter = 30 * SECOND;
				network.lostRate = 0.2;
			});
			conversation.talk(20, 20 * SECOND, 60);
			conversation.talk(3, 6 * MINUTE, 60);
			conversation.advance(15 * MINUTE);
			conversation.check();
			assertFalse(conversation.name, conversation.network.lost.isEmpty());
			assertTrue(conversation.name, conversation.received.size() >= 22);
		}
	}

	@Test
	public void overloadedRequests() throws IOException {
		List<Long> latencies = new ArrayList<Long>();
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("overload", seed, network -> {
				network.overloadRate = 0.2;
			});
			conversation.talk(15, 20 * SECOND, 100);
			conversation.talk(4, 8 * MINUTE, 100);
			conversation.advance(8 * MINUTE);
			conversation.check();
			assertTrue(conversation.network.overloads > 0);
			latencies.addAll(conversation.latencies());
		}
		assertLatency("overload", latencies, 60 * SECOND, 120 * SECOND);
	}

	@Test
	public void failedInserts() throws IOException {
		for(int seed = 0; seed < 2 * SEEDS; seed++) {
			Conversation conversation = met("failures", seed, network -> {
				network.receptionJitter = 15 * SECOND;
				network.insertJitter = 30 * SECOND;
				network.insertFailureRate = 0.3;
			});
			conversation.talk(20, 20 * SECOND, seed % 2 == 0 ? 100 : 400);
			conversation.network.insertFailureRate = 0;
			conversation.advance(20 * MINUTE);
			conversation.check();
			assertEquals(conversation.name, 20, conversation.received.size());
		}
	}

	/** For some minutes, every insert fails, and half of them reach the network all the same: some
	 *  editions are composed again, and collide with their earlier attempt. */
	@Test
	public void insertsFailingForLong() throws IOException {
		int collisions = 0;
		for(int seed = 0; seed < 2 * SEEDS; seed++) {
			Conversation conversation = met("outage", seed, network -> {
				network.receptionJitter = 15 * SECOND;
				network.insertJitter = 30 * SECOND;
			});
			conversation.talk(4, 20 * SECOND, 100);
			conversation.network.insertFailureRate = 1;
			conversation.talk(6, 70 * SECOND, 100);
			conversation.network.insertFailureRate = 0;
			conversation.talk(4, 20 * SECOND, 100);
			conversation.advance(25 * MINUTE);
			conversation.check();
			assertEquals(conversation.name, 14, conversation.received.size());
			for(SimulatedFreenet.Attempt attempt : conversation.network.attempts)
				if(attempt.failure == TransportFailure.Kind.COLLISION)
					collisions++;
		}
		assertTrue("The scenario must reach the collisions", collisions > 0);
	}

	@Test
	public void restartInTheMiddle() throws IOException {
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("restart", seed, network -> {
				network.receptionJitter = 15 * SECOND;
				network.insertJitter = 30 * SECOND;
			});
			conversation.talk(8, 20 * SECOND, 100);
			conversation.restartPublisher();
			conversation.talk(8, 30 * SECOND, 100);
			conversation.advance(20 * MINUTE);
			conversation.check();
			assertEquals(conversation.name, Arrays.asList("joined"), conversation.presence);
			assertTrue(conversation.name, conversation.received.size() >= 8);
		}
	}

	/** The edition numbers which the failed inserts used are found again after the restart. Seeds
	 *  12 and 24 once lost messages and showed some twice: the editions in flight at the stop
	 *  were looked up too early, and a collision renumbered messages already published. */
	@Test
	public void restartWhileInsertsFail() throws IOException {
		for(int seed = 0; seed < 2 * SEEDS + 1; seed++) {
			Conversation conversation = met("restart after failures", seed, network -> {
				network.receptionJitter = 15 * SECOND;
				network.insertJitter = 30 * SECOND;
			});
			conversation.talk(5, 20 * SECOND, 100);
			conversation.network.insertFailureRate = 0.6;
			conversation.talk(5, 20 * SECOND, 100);
			conversation.restartPublisher();
			conversation.network.insertFailureRate = 0;
			conversation.talk(5, 30 * SECOND, 100);
			conversation.advance(20 * MINUTE);
			conversation.check();
			assertTrue(conversation.name, conversation.received.size() >= 5);
		}
	}

	@Test
	public void leavingThenComingBack() throws IOException {
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("back", seed, network -> {
				network.receptionJitter = 15 * SECOND;
				network.insertJitter = 30 * SECOND;
			});
			conversation.talk(4, 15 * SECOND, 100);
			conversation.part();
			// Before, during or after the insert of the leaving edition.
			conversation.advance(seed * 15 * SECOND);
			assertTrue(conversation.name,
				conversation.call(() -> conversation.publisher.join(ROOM)));
			// Nothing can be sent while the leaving edition is in flight.
			conversation.advance(3 * MINUTE);
			conversation.talk(4, 20 * SECOND, 100);
			conversation.advance(25 * MINUTE);
			conversation.check();
			assertEquals(conversation.name, 8, conversation.received.size());
			assertEquals(conversation.name, "joined",
				conversation.presence.get(conversation.presence.size() - 1));
		}
	}

	@Test
	public void leavingRightAfterAMessage() throws IOException {
		for(int seed = 0; seed < SEEDS; seed++) {
			Conversation conversation = met("leaving", seed, network -> {
				network.receptionJitter = 15 * SECOND;
				network.insertJitter = 30 * SECOND;
			});
			conversation.talk(6, 15 * SECOND, seed % 2 == 0 ? 100 : 400);
			conversation.part();
			conversation.advance(15 * MINUTE);
			conversation.check();
			assertEquals(conversation.name, 6, conversation.received.size());
			assertEquals(conversation.name, Arrays.asList("joined", "left LEAVING"),
				conversation.presence);
		}
	}
}
