/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import plugins.Freechat.chat.EngineFakes.ControlledRandom;
import plugins.Freechat.chat.EngineFakes.Directory;
import plugins.Freechat.chat.EngineFakes.Member;
import plugins.Freechat.chat.EngineFakes.Transport;
import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.engine.ManualExecutor;
import plugins.Freechat.engine.SingleThreadExecutor;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.store.StateStore;
import plugins.Freechat.transport.Cancellable;

/** The termination, on the engine's own thread and a real event thread. */
public final class ChatEngineShutdownTest {

	private static final RoomName ROOM = RoomName.parse("hyphanet");
	private static final Member ALICE = new Member("alice", 1);
	private static final Member CAROL = new Member("carol", 3);
	private static final long WAIT = TimeUnit.SECONDS.toMillis(10);

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	/** The order of the steps of the termination, as seen from the test's thread. */
	private final List<String> steps = Collections.synchronizedList(new ArrayList<String>());

	/** The engine's thread, which records its shutdown. */
	private final class RecordingExecutor implements EngineExecutor {
		final SingleThreadExecutor executor = new SingleThreadExecutor();

		@Override public void execute(Runnable job) {
			executor.execute(job);
		}

		@Override public Cancellable schedule(Runnable job, long delayMillis) {
			return executor.schedule(job, delayMillis);
		}

		@Override public long currentTimeMillis() {
			return executor.currentTimeMillis();
		}

		@Override public boolean isEngineThread() {
			return executor.isEngineThread();
		}

		@Override public void shutdown() {
			steps.add("executor shut down");
			executor.shutdown();
		}
	}

	@Test public void terminatesInTheOrderOfTheEngine() throws Exception {
		File directoryFile = folder.newFolder("freechat");
		StateStore store = new StateStore(directoryFile);
		store.switchIdentity(ALICE.id, new ControlledRandom());
		store.joinRoom(ROOM.toString());
		store.raiseCounters(ALICE.id, ROOM.toString(), 0, 0);
		final Transport transport = new Transport();
		Directory directory = new Directory();
		directory.own.add(ALICE.own(true));
		RecordingExecutor executor = new RecordingExecutor();
		ExecutorService events = Executors.newSingleThreadExecutor();
		final ChatEngine engine = new ChatEngine(executor, events, store, transport, transport,
			transport, directory, new ControlledRandom());
		final List<String> heard = Collections.synchronizedList(new ArrayList<String>());
		engine.addListener(new IgnoringListener() {
			@Override public void serviceStopping(long seq) {
				heard.add("stopping");
			}
		});
		engine.start();

		// The join edition is inserted, and the reader looks CAROL up.
		waitFor(transport.inserts);
		waitFor(directory.memberReplies);
		directory.lastMemberReply().complete(Arrays.asList(CAROL.identity(ALICE.id)));
		waitFor(transport.lookups);
		// The members to write at close().
		store.recordMemberEdition(ROOM.toString(), CAROL.id, 3, ManualExecutor.START);

		// A call which waits for WoT when the plugin stops.
		directory.ownWaits = true;
		CompletableFuture<List<ChatOwnIdentity>> waiting = engine.getOwnIdentities();
		waiting.whenComplete((result, failure) -> heard.add("future failed"));
		waitFor(directory.ownReplies);

		engine.terminate(new Runnable() {
			@Override public void run() {
				steps.add("transport stopped, after the engine: " + transport.allStopped());
			}
		});
		steps.add("returned");
		assertEquals(Arrays.asList("transport stopped, after the engine: true",
			"executor shut down", "returned"), steps);
		// The store was closed: the members are written.
		assertTrue(new File(directoryFile, "members.sfs").exists());

		try {
			waiting.get(WAIT, TimeUnit.MILLISECONDS);
			fail("The future did not fail");
		} catch(ExecutionException e) {
			assertEquals(ChatException.Kind.TERMINATED,
				((ChatException) e.getCause()).getKind());
		}
		events.shutdown();
		assertTrue(events.awaitTermination(WAIT, TimeUnit.MILLISECONDS));
		assertEquals(Arrays.asList("stopping", "future failed"), heard);

		// Later calls fail at once.
		try {
			engine.getStatus().get(WAIT, TimeUnit.MILLISECONDS);
			fail("A call after the termination succeeded");
		} catch(ExecutionException e) {
			assertEquals(ChatException.Kind.TERMINATED,
				((ChatException) e.getCause()).getKind());
		}
		store.close();
	}

	/** Waits until the list, filled on the engine's thread, is not empty. */
	private static void waitFor(List<?> list) throws InterruptedException {
		long end = System.currentTimeMillis() + WAIT;
		while(list.isEmpty()) {
			if(System.currentTimeMillis() > end)
				fail("Nothing came in time");
			Thread.sleep(10);
		}
	}

	/** A listener which ignores every event. */
	private static class IgnoringListener implements ChatListener {
		@Override public void memberJoined(long seq, RoomName room, ChatMember member) {}
		@Override public void memberLeft(long seq, RoomName room, ChatMember member,
				Departure departure) {}
		@Override public void memberRenamed(long seq, ChatMember previous, ChatMember member) {}
		@Override public void messageAdded(long seq, ChatMessage message) {}
		@Override public void messageUpdated(long seq, ChatMessage message) {}
		@Override public void topicChanged(long seq, RoomName room, ChatTopic topic) {}
		@Override public void roomJoined(long seq, RoomName room) {}
		@Override public void roomLeft(long seq, RoomName room) {}
		@Override public void ownPresenceChanged(long seq, RoomName room,
				RoomView.OwnPresence presence) {}
		@Override public void statusChanged(long seq, ChatStatus status) {}
		@Override public void ignoreListChanged(long seq, Set<ChatMember> ignored) {}
		@Override public void serviceStopping(long seq) {}
	}
}
