/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import freenet.keys.FreenetURI;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import plugins.Freechat.engine.ReaderFakes.Directory;
import plugins.Freechat.engine.ReaderFakes.Fetch;
import plugins.Freechat.engine.ReaderFakes.Fetcher;
import plugins.Freechat.engine.ReaderFakes.Listener;
import plugins.Freechat.engine.ReaderFakes.Lookup;
import plugins.Freechat.engine.ReaderFakes.Lookups;
import plugins.Freechat.engine.ReaderFakes.Member;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.TransportFailure;

/**
 * Two members publish for an hour at random times, the editions arrive late and in any order, and
 * the requests take a random time and sometimes fail. Every run has its own seed, so that a
 * failure can be repeated.
 */
public final class RoomReaderRandomTest {

	private static final RoomName ROOM = RoomName.parse("hyphanet");
	private static final int SECOND = 1000;
	private static final int MINUTE = 60 * SECOND;
	private static final Member VIEW = new Member("view", 1);

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	/** An edition, which arrives some time after it was composed, or never. */
	private static final class Published {
		static final long NEVER = Long.MAX_VALUE;

		long arrival;
		boolean readable = true;
		byte[] data;
		/** The numbers of its new messages. */
		final List<Long> numbers = new ArrayList<Long>();
	}

	private static final class Author {
		final Member member;
		final Map<Long, Published> editions = new HashMap<Long, Published>();
		final List<Message> lastMessages = new ArrayList<Message>();
		/** The editions which a request asked for: ULPR brings no other one. */
		final Set<Long> requested = new HashSet<Long>();
		long nextEdition = 1;
		long nextNumber = 0;
		long nextTime;
		boolean lastOneLost = false;

		Author(Member member) {
			this.member = member;
		}
	}

	private final class Run {
		final String name;
		final boolean hostile;
		final Random random;
		final ManualExecutor executor = new ManualExecutor();
		final Fetcher fetcher = new Fetcher();
		final Lookups lookups = new Lookups();
		final Directory directory = new Directory();
		final Author[] authors = {
			new Author(new Member("alice", 2)), new Author(new Member("bob", 3)) };
		final Listener listener =
			new Listener(VIEW, authors[0].member, authors[1].member);
		final Map<Object, Long> answerTimes = new HashMap<Object, Long>();
		final Set<String> shown = new HashSet<String>();

		Run(int seed, boolean hostile) {
			name = (hostile ? "Hostile seed " : "Seed ") + seed;
			this.hostile = hostile;
			random = new Random(seed);
		}

		void run() throws Exception {
			directory.own.add(VIEW.own());
			StateStore store = new StateStore(new File(folder.getRoot(), name));
			store.switchIdentity(VIEW.id, new Random(1));
			store.joinRoom(ROOM.toString());
			for(Author author : authors) {
				store.recordMemberEdition(ROOM.toString(), author.member.id, 0,
					ManualExecutor.START);
				author.nextTime = executor.currentTimeMillis() + random.nextInt(MINUTE);
			}
			RoomReader reader = new RoomReader(executor, fetcher, lookups, directory, store,
				new Random(random.nextLong()), listener, Runnable::run);
			reader.start();
			executor.runReady();

			long end = executor.currentTimeMillis() + 60 * MINUTE;
			while(executor.currentTimeMillis() < end) {
				if(!directory.lastMemberReply().isDone()) {
					directory.lastMemberReply().complete(Arrays.asList(
						authors[0].member.identity(VIEW.id, 1),
						authors[1].member.identity(VIEW.id, 1)));
					executor.runReady();
				}
				for(Author author : authors) {
					if(author.nextTime <= executor.currentTimeMillis())
						publish(author);
				}
				answer();
				executor.advance(SECOND);
				for(String event : listener.take()) {
					if(event.startsWith("message"))
						assertTrue(name + ", shown twice: " + event, shown.add(event));
				}
			}
			if(!hostile)
				assertNothingLost(end - 15 * MINUTE);

			reader.terminate();
			executor.runReady();
			assertTrue(name, fetcher.pending().isEmpty() && fetcher.pendingLocal().isEmpty());
			int requests = fetcher.requests.size();
			executor.advance(60 * MINUTE);
			assertEquals(name, requests, fetcher.requests.size());
		}

		/** One edition in 12 is lost, but never two in a row, except for a hostile author. */
		void publish(Author author) {
			long now = executor.currentTimeMillis();
			author.nextTime = now + 3 * SECOND
				+ random.nextInt(random.nextInt(4) == 0 ? 9 * MINUTE : 40 * SECOND);
			Published edition = new Published();
			edition.arrival = now + 15 * SECOND + random.nextInt(50 * SECOND);
			int fate = random.nextInt(12);
			if(fate == 0)
				edition.arrival += random.nextInt(6 * MINUTE);
			if(fate == 1 && (hostile || (!author.lastOneLost && author.nextEdition > 6)))
				edition.arrival = Published.NEVER;
			author.lastOneLost = edition.arrival == Published.NEVER;
			if(hostile) {
				edition.readable = random.nextInt(4) != 0;
				if(random.nextInt(100) == 0)
					author.nextEdition = Long.MAX_VALUE - 5;
				else if(random.nextInt(10) == 0 && author.nextEdition < EditionFetcher.MAX_EDITION)
					author.nextEdition += random.nextInt(20);
				if(random.nextInt(30) == 0)
					author.nextNumber += 100000;
			}
			if(random.nextInt(30) == 0)
				author.nextNumber++; // A number stays unused.
			List<Message> messages = new ArrayList<Message>(author.lastMessages);
			for(int i = random.nextInt(4); i > 0; i--) {
				Message message = new Message(author.nextNumber, now / SECOND,
					"text" + author.nextNumber, false);
				edition.numbers.add(author.nextNumber++);
				messages.add(message);
				author.lastMessages.add(message);
			}
			while(author.lastMessages.size() > 2)
				author.lastMessages.remove(0);
			Presence presence = hostile && random.nextInt(12) == 0
				? Presence.LEAVING : Presence.HERE;
			edition.data = edition.readable ? EditionEncoder.encode(new Edition(ROOM, now / SECOND,
				presence, null, messages, Collections.<String>emptyList()))
				: "bad".getBytes(StandardCharsets.UTF_8);
			author.editions.put(author.nextEdition, edition);
			if(author.nextEdition < Long.MAX_VALUE)
				author.nextEdition++;
		}

		Author author(FreenetURI uri) {
			return authors[0].member.requestURI.equals(uri) ? authors[0] : authors[1];
		}

		/** Answers what is due, until nothing is: an answer may start the next request. */
		void answer() {
			for(int answers = 0; ; answers++) {
				assertTrue(name + ", requests without a delay", answers < 200);
				if(!answerOne())
					return;
				executor.runReady();
				checkState();
			}
		}

		private boolean isDue(Object request, int longest) {
			if(!answerTimes.containsKey(request)) {
				answerTimes.put(request,
					executor.currentTimeMillis() + random.nextInt(longest));
			}
			return answerTimes.get(request) <= executor.currentTimeMillis();
		}

		private boolean answerOne() {
			for(Fetch look : fetcher.pendingLocal()) {
				if(!isDue(look, 200))
					continue;
				look.answered = true;
				List<Fetch> before = fetcher.pending();
				int requests = fetcher.requests.size() + lookups.requests.size();
				Author author = author(look.uri);
				Published edition = author.requested.contains(look.edition)
					? arrived(author, look.edition) : null;
				deliver(look, edition);
				executor.runReady();
				assertEquals(name + ", a local look started a request", requests,
					fetcher.requests.size() + lookups.requests.size());
				assertEquals(name + ", a local look ended a request", before,
					fetcher.pending());
				return true;
			}
			for(Fetch fetch : fetcher.pending()) {
				Author author = author(fetch.uri);
				author.requested.add(fetch.edition);
				Published edition = arrived(author, fetch.edition);
				if(!isDue(fetch, random.nextInt(10) == 0 ? MINUTE : 12 * SECOND)
						&& edition == null)
					continue;
				fetch.answered = true;
				if(edition == null && random.nextInt(20) == 0) {
					fetch.callback.onFailed(fetch.edition,
						new TransportFailure(TransportFailure.Kind.TRANSIENT, "test"));
				} else
					deliver(fetch, edition);
				return true;
			}
			for(Author author : authors) {
				for(Lookup lookup : lookups.pending(author.member, ROOM)) {
					if(!isDue(lookup, MINUTE))
						continue;
					lookup.answered = true;
					long latest = -1;
					for(long number : author.editions.keySet()) {
						if(number >= lookup.edition && arrived(author, number) != null)
							latest = Math.max(latest, number);
					}
					if(latest < 0)
						lookup.callback.onNoneFound();
					else
						lookup.callback.onFound(latest);
					return true;
				}
			}
			return false;
		}

		private Published arrived(Author author, long number) {
			Published edition = author.editions.get(number);
			return edition != null && edition.arrival <= executor.currentTimeMillis()
				? edition : null;
		}

		private void deliver(Fetch fetch, Published edition) {
			if(edition == null)
				fetch.callback.onNotFound(fetch.edition);
			else if(!edition.readable && fetch.edition % 2 == 0) {
				fetch.callback.onFailed(fetch.edition,
					new TransportFailure(TransportFailure.Kind.FATAL, "test"));
			} else
				fetch.callback.onFetched(fetch.edition, edition.data);
		}

		/** One request at a time for each member, and something always goes on. */
		private void checkState() {
			for(Author author : authors) {
				int running = fetcher.pending(author.member, ROOM).size()
					+ lookups.pending(author.member, ROOM).size();
				assertTrue(name + ", requests: " + running, running <= 1);
			}
			assertTrue(name, fetcher.pendingLocal().size() <= authors.length);
			assertFalse(name, executor.delayToNext() < 0);
		}

		private void assertNothingLost(long until) {
			for(Author author : authors) {
				for(Map.Entry<Long, Published> entry : author.editions.entrySet()) {
					if(entry.getValue().arrival > until)
						continue;
					for(long number : entry.getValue().numbers) {
						assertTrue(name + ", lost: message " + number + " of edition "
							+ entry.getKey() + " of " + author.member.name,
							shown.contains("message #hyphanet " + author.member.name + " "
								+ number + " text" + number));
					}
				}
			}
		}
	}

	/** Every message of an edition which arrived is shown, once. */
	@Test
	public void noMessageIsLostNorShownTwice() throws Exception {
		for(int seed = 0; seed < 25; seed++)
			new Run(seed, false).run();
	}

	/** Gaps, unreadable editions, departures and absurd numbers neither stop the reader nor make
	 *  it request without a delay. */
	@Test
	public void hostileMembersCauseNeitherALoopNorASecondRequest() throws Exception {
		for(int seed = 0; seed < 25; seed++)
			new Run(seed, true).run();
	}
}
