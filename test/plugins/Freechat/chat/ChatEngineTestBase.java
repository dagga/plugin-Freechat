/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import plugins.Freechat.chat.EngineFakes.ControlledRandom;
import plugins.Freechat.chat.EngineFakes.Directory;
import plugins.Freechat.chat.EngineFakes.Fetch;
import plugins.Freechat.chat.EngineFakes.Insert;
import plugins.Freechat.chat.EngineFakes.Lookup;
import plugins.Freechat.chat.EngineFakes.Member;
import plugins.Freechat.chat.EngineFakes.Transport;
import plugins.Freechat.engine.ManualExecutor;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.Topic;
import plugins.Freechat.store.StateStore;

/** The fixture of the tests of {@link ChatEngine}: fakes, a real store, and helpers. */
public abstract class ChatEngineTestBase {

	static final RoomName ROOM = RoomName.parse("hyphanet");
	static final long SECOND = TimeUnit.SECONDS.toMillis(1);
	static final long MINUTE = TimeUnit.MINUTES.toMillis(1);

	/** Own identities of the node. */
	static final Member ALICE = new Member("alice", 1);
	static final Member BOB = new Member("bob", 2);
	/** Other members. */
	static final Member CAROL = new Member("carol", 3);
	static final Member DAVE = new Member("dave", 4);

	/** An event executor whose jobs run when the test says, on the test's thread. */
	static final class ManualEvents implements Executor {
		final List<Runnable> queue = new ArrayList<Runnable>();
		boolean shutdown = false;

		@Override public void execute(Runnable job) {
			if(shutdown)
				throw new RejectedExecutionException("Shut down");
			queue.add(job);
		}

		/** @return Whether any job ran. */
		boolean runAll() {
			boolean ran = !queue.isEmpty();
			while(!queue.isEmpty())
				queue.remove(0).run();
			return ran;
		}
	}

	/** Records the events as short lines with the nicknames, and checks their seqs and
	 *  thread. */
	class Recorder implements ChatListener {
		final List<String> events = new ArrayList<String>();
		long lastSeq = 0;

		private void add(long seq, String event) {
			assertFalse("An event on the engine's thread", executor.isEngineThread());
			assertEquals("The seq of " + event, lastSeq + 1, seq);
			lastSeq = seq;
			events.add(event);
		}

		@Override public void memberJoined(long seq, RoomName room, ChatMember member) {
			add(seq, "joined " + room + " " + name(member));
		}

		@Override public void memberLeft(long seq, RoomName room, ChatMember member,
				Departure departure) {
			add(seq, "left " + room + " " + name(member) + " " + departure);
		}

		@Override public void memberRenamed(long seq, ChatMember previous, ChatMember member) {
			assertEquals(previous.getID(), member.getID());
			add(seq, "renamed " + name(previous) + " " + name(member));
		}

		@Override public void messageAdded(long seq, ChatMessage message) {
			add(seq, "added " + message.getRoom() + " " + name(message.getAuthor()) + " "
				+ message.getText() + " " + message.getState());
		}

		@Override public void messageUpdated(long seq, ChatMessage message) {
			add(seq, "updated " + message.getText() + " " + message.getState()
				+ (message.getFailure() != null ? " " + message.getFailure() : ""));
		}

		@Override public void topicChanged(long seq, RoomName room, ChatTopic topic) {
			add(seq, "topic " + room + " " + (topic == null ? "none"
				: topic.getText() + " by " + name(topic.getSetBy())));
		}

		@Override public void roomJoined(long seq, RoomName room) {
			add(seq, "roomJoined " + room);
		}

		@Override public void roomLeft(long seq, RoomName room) {
			add(seq, "roomLeft " + room);
		}

		@Override public void ownPresenceChanged(long seq, RoomName room,
				RoomView.OwnPresence presence) {
			add(seq, "presence " + room + " " + presence);
		}

		@Override public void statusChanged(long seq, ChatStatus status) {
			assertEquals("The status is complete at its event", seq, status.getEventSeq());
			add(seq, "status " + describe(status));
		}

		@Override public void ignoreListChanged(long seq, Set<ChatMember> ignored) {
			List<String> names = new ArrayList<String>();
			for(ChatMember member : ignored)
				names.add(name(member));
			add(seq, "ignored " + names);
		}

		@Override public void serviceStopping(long seq) {
			add(seq, "stopping");
		}

		/** The events since the last call. */
		List<String> take() {
			List<String> taken = new ArrayList<String>(events);
			events.clear();
			return taken;
		}
	}

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	final ManualExecutor executor = new ManualExecutor();
	final ManualEvents events = new ManualEvents();
	final Transport transport = new Transport();
	final Directory directory = new Directory();
	final ControlledRandom random = new ControlledRandom();
	final Recorder recorder = new Recorder();
	File storeDirectory;
	StateStore store;
	ChatEngine engine;

	@Before
	public void setUpEngine() throws IOException {
		storeDirectory = folder.newFolder("freechat");
		store = new StateStore(storeDirectory);
		directory.own.add(ALICE.own(true));
		directory.own.add(BOB.own(true));
		engine = new ChatEngine(executor, events, store, transport, transport, transport,
			directory, random);
		engine.addListener(recorder);
	}

	@After
	public void closeStore() throws IOException {
		store.close();
	}

	// Helpers ----------------------------------------------------------------------------------

	/** Runs the jobs and the events which are due, until none is left. */
	void settle() {
		do {
			executor.runReady();
		} while(events.runAll());
	}

	/** Lets time pass, running what falls due. */
	void advance(long millis) {
		executor.advance(millis);
		settle();
	}

	<T> T get(CompletableFuture<T> future) {
		settle();
		assertTrue("Not complete", future.isDone());
		return future.join();
	}

	ChatException.Kind failure(CompletableFuture<?> future) {
		settle();
		assertTrue("Not complete", future.isDone());
		try {
			future.join();
		} catch(CompletionException e) {
			if(e.getCause() instanceof ChatException)
				return ((ChatException) e.getCause()).getKind();
			throw new AssertionError("Not a ChatException", e.getCause());
		}
		fail("Did not fail");
		return null;
	}

	/** Starts with an empty store, and makes ALICE the identity in use. */
	void startWithAlice() {
		engine.start();
		settle();
		get(engine.setActiveIdentity(ALICE.id));
		recorder.take();
	}

	/** Joins the room with the identity in use, and gets its join edition inserted. */
	void joinPresent(Member own) {
		get(engine.join(ROOM));
		answerCounterCheck(own);
		succeed(onlyInsert());
	}

	/** The publisher's lookup of its own latest edition, for its first insert in the room. */
	void answerCounterCheck(Member own) {
		List<Lookup> lookups = transport.pendingLookups(own.requestURI);
		assertEquals("Counter checks of " + own.name, 1, lookups.size());
		lookups.get(0).noneFound();
		settle();
	}

	Insert onlyInsert() {
		List<Insert> running = transport.runningInserts();
		assertEquals("Running inserts", 1, running.size());
		return running.get(0);
	}

	void succeed(Insert insert) {
		insert.succeed(executor.currentTimeMillis());
		settle();
	}

	/** Gives the reader the members which the view identity accepts. */
	void acceptMembers(String view, Member... members) {
		assertEquals(view, directory.memberViews.get(directory.memberViews.size() - 1));
		List<plugins.Freechat.wot.Identity> list =
			new ArrayList<plugins.Freechat.wot.Identity>();
		for(Member member : members)
			list.add(member.identity(view));
		directory.lastMemberReply().complete(list);
		settle();
	}

	/** Gives the reader the next edition of a member, after its first lookup if needed. */
	void receive(Member member, byte[] edition) {
		List<Lookup> lookups = transport.pendingLookups(member.requestURI);
		if(!lookups.isEmpty()) {
			lookups.get(0).found(0);
			settle();
		}
		List<Fetch> fetches = transport.pendingFetches(member.requestURI);
		assertEquals("Fetches of " + member.name, 1, fetches.size());
		fetches.get(0).fetched(edition);
		settle();
	}

	long nowSeconds() {
		return TimeUnit.MILLISECONDS.toSeconds(executor.currentTimeMillis());
	}

	byte[] here(Topic topic, Message... messages) {
		return EditionEncoder.encode(new Edition(ROOM, nowSeconds(), Presence.HERE, topic,
			Arrays.asList(messages), Collections.<String>emptyList()));
	}

	byte[] leaving() {
		return EditionEncoder.encode(new Edition(ROOM, nowSeconds(), Presence.LEAVING, null,
			Collections.<Message>emptyList(), Collections.<String>emptyList()));
	}

	Message message(long number, String text) {
		return new Message(number, nowSeconds() / 60 * 60, text, false);
	}

	static String name(ChatMember member) {
		return member == null ? "-" : member.getNickname() == null ? "?"
			: member.getNickname();
	}

	static String describe(ChatStatus status) {
		return "view " + name(status.getViewIdentity()) + ", publishing "
			+ name(status.getPublishingIdentity()) + ", previous "
			+ name(status.getPreviousIdentity()) + ", problems " + status.getProblems();
	}

	static List<String> texts(RoomView view) {
		List<String> texts = new ArrayList<String>();
		for(ChatMessage message : view.getMessages())
			texts.add(name(message.getAuthor()) + ": " + message.getText() + " "
				+ message.getState());
		return texts;
	}
}
