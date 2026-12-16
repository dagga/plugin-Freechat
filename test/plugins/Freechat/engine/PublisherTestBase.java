/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import freenet.crypt.DummyRandomSource;
import freenet.keys.InsertableClientSSK;
import freenet.support.Base64;
import plugins.Freechat.engine.FakeEditionInserter.Insert;
import plugins.Freechat.engine.PublisherListener.FailureReason;
import plugins.Freechat.engine.PublisherListener.OwnPresence;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.wot.OwnIdentity;

/** The fixture of the tests of {@link Publisher}: fakes, a real store, and helpers. */
public abstract class PublisherTestBase {

	static final RoomName ROOM = RoomName.parse("hyphanet");
	static final RoomName OTHER_ROOM = RoomName.parse("freechat-dev");
	static final long SECOND = 1000;
	static final long MINUTE = 60 * SECOND;
	/** {@link ManualExecutor#START} in seconds: a whole minute. */
	static final long START_SECONDS = ManualExecutor.START / 1000;

	static final OwnIdentity ALICE = identity(1);
	static final OwnIdentity BOB = identity(2);

	/** A {@link Random} whose {@link #nextInt(int)} returns the same fraction of its bound:
	 *  0 gives the shortest delays, 1 the longest. */
	static final class ControlledRandom extends Random {
		private static final long serialVersionUID = 1L;
		double fraction = 0;

		@Override public int nextInt(int bound) {
			return (int) Math.round(fraction * (bound - 1));
		}
	}

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	final ManualExecutor executor = new ManualExecutor();
	final FakeEditionInserter inserter = new FakeEditionInserter();
	final FakeLatestEditionLookup lookup = new FakeLatestEditionLookup();
	final FakeEditionFetcher fetcher = new FakeEditionFetcher();
	final ControlledRandom random = new ControlledRandom();
	/** What the {@link SeenSource} returns, by room. */
	final Map<RoomName, List<String>> present = new HashMap<RoomName, List<String>>();
	/** What the listener received, as text. */
	final List<String> events = new ArrayList<String>();
	/** The message times of {@link PublisherListener#messagePublished}, in order. */
	final List<Long> publishedTimes = new ArrayList<Long>();
	StateStore store;
	/** The directory of the store. */
	File storeDirectory;
	Publisher publisher;
	private SeenSource seen;
	private PublisherListener listener;

	@Before
	public void setUpPublisher() throws IOException {
		storeDirectory = folder.newFolder("freechat");
		store = new StateStore(storeDirectory);
		seen = new SeenSource() {
			@Override public List<String> getPresentMembers(RoomName room) {
				List<String> ids = present.get(room);
				return ids == null ? Collections.<String>emptyList() : ids;
			}
		};
		listener = new PublisherListener() {
			@Override public void messageQueued(OutgoingMessage message) {
				events.add("queued " + message.getText());
			}

			@Override public void messagePublished(OutgoingMessage message, long number,
					long messageTime, long insertTime) {
				events.add("published " + message.getText() + " #" + number);
				publishedTimes.add(messageTime);
			}

			@Override public void messageFailed(OutgoingMessage message, FailureReason reason) {
				events.add("failed " + message.getText() + " " + reason);
			}

			@Override public void ownPresenceChanged(RoomName room, OwnPresence presence) {
				events.add(room + " " + presence);
			}
		};
		publisher = new Publisher(executor, store, inserter, lookup, fetcher, seen, listener,
			random);
	}

	/**
	 * Restarts as the node would: terminates the publisher, closes the store, then opens the
	 * store again from its directory and starts a new publisher with the identity.
	 */
	void restart(OwnIdentity identity) throws IOException {
		terminate();
		store.close();
		store = new StateStore(storeDirectory);
		publisher = new Publisher(executor, store, inserter, lookup, fetcher, seen, listener,
			random);
		start(identity);
	}

	@After
	public void closeStore() throws IOException {
		setStoreWritable(true);
		store.close();
	}

	/** Makes every write of the store fail, or succeed again. */
	void setStoreWritable(boolean writable) {
		if(!storeDirectory.setWritable(writable))
			throw new AssertionError("Cannot change the permissions of " + storeDirectory);
	}

	/** An own identity with real keys, whose ID is the Base64 of its routing key as in WoT. */
	static OwnIdentity identity(long seed) {
		InsertableClientSSK key =
			InsertableClientSSK.createRandom(new DummyRandomSource(seed), "WebOfTrust");
		String id = Base64.encode(key.getURI().getRoutingKey());
		return new OwnIdentity(id, "test" + seed,
			key.getURI().setKeyType("USK").setSuggestedEdition(0),
			key.getInsertURI().setKeyType("USK").setSuggestedEdition(0),
			Collections.singletonList("Freechat"));
	}

	/** Runs the code in a job, as the engine's thread, and the jobs which are due after it. */
	@SuppressWarnings("unchecked")
	<T> T call(final Callable<T> code) {
		final Object[] result = new Object[1];
		executor.execute(new Runnable() {
			@Override public void run() {
				try {
					result[0] = code.call();
				} catch(RuntimeException e) {
					throw e;
				} catch(Exception e) {
					throw new RuntimeException(e);
				}
			}
		});
		executor.runReady();
		return (T) result[0];
	}

	/** Makes the identity the one in use in the store, before {@link #start(OwnIdentity)}. */
	void useIdentity(OwnIdentity identity) throws IOException {
		store.switchIdentity(identity.getID(), random);
	}

	/** Joins the room in the store, with a record of the identity: no counter check. */
	void knownRoom(OwnIdentity identity, RoomName room) throws IOException {
		store.joinRoom(room.toString());
		store.raiseCounters(identity.getID(), room.toString(), 0, 0);
	}

	void start(final OwnIdentity identity) {
		call(new Callable<Void>() {
			@Override public Void call() {
				publisher.start(identity);
				return null;
			}
		});
	}

	/** ALICE in ROOM, known, started with a delay of 0, the join edition 0 inserted. */
	void startPresent() throws IOException {
		useIdentity(ALICE);
		knownRoom(ALICE, ROOM);
		start(ALICE);
		assertEquals(1, inserter.inserts.size());
		succeed(inserter.last());
		events.clear();
	}

	List<OutgoingMessage> send(final RoomName room, final String text) {
		return call(new Callable<List<OutgoingMessage>>() {
			@Override public List<OutgoingMessage> call() {
				return publisher.sendMessage(room, text, false);
			}
		});
	}

	boolean join(final RoomName room) {
		return call(new Callable<Boolean>() {
			@Override public Boolean call() throws IOException {
				return publisher.join(room);
			}
		});
	}

	boolean part(final RoomName room) {
		return call(new Callable<Boolean>() {
			@Override public Boolean call() throws IOException {
				return publisher.part(room);
			}
		});
	}

	void terminate() {
		call(new Callable<Void>() {
			@Override public Void call() {
				publisher.terminate();
				return null;
			}
		});
	}

	/** Ends the insert with success now, and runs what follows. */
	void succeed(Insert insert) {
		insert.succeed(executor.currentTimeMillis());
		executor.runReady();
	}

	void fail(Insert insert, plugins.Freechat.transport.TransportFailure.Kind kind) {
		insert.fail(kind);
		executor.runReady();
	}

	int insertCount() {
		return inserter.inserts.size();
	}

	/** The delay of a retry after so many failures, with the shortest jitter: the delay which
	 *  {@link ControlledRandom} gives with a fraction of 0. */
	static long shortestRetry(int failures) {
		long base = Publisher.baseRetryDelay(failures);
		return base - base / 5;
	}

	/** The texts of the messages of the edition, with their numbers: "0:hello". */
	static List<String> messages(Insert insert) {
		List<String> result = new ArrayList<String>();
		for(Message message : insert.decode().getMessages())
			result.add(message.getNumber() + ":" + message.getText());
		return result;
	}
}
