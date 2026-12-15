/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

import freenet.clients.fcp.FCPPluginConnection;
import freenet.clients.fcp.FCPPluginMessage;
import freenet.pluginmanager.FredPluginFCPMessageHandler.ClientSideFCPMessageHandler;
import freenet.pluginmanager.PluginNotFoundException;
import freenet.support.SimpleFieldSet;
import plugins.Freechat.wot.WoTReplies.FakeIdentity;
import plugins.Freechat.wot.WoTReplies.FakeScore;

/**
 * Tests {@link WoTClient} against a fake WoT: a {@link WoTClient.Connector} and
 * {@link FCPPluginConnection} which record the messages sent, and whose replies the tests
 * deliver as fred does, through the handler given to the connector.
 */
public final class WoTClientTest {

	/** Stands for the WoT plugin and the connections to it. */
	private static final class FakeWoT implements WoTClient.Connector {
		/** The loaded WoT, compared by identity; null if WoT is not loaded. */
		Object loaded = new Object();
		final List<FakeConnection> connections = new ArrayList<FakeConnection>();

		@Override
		public Object getLoadedWoT() throws PluginNotFoundException {
			if(loaded == null)
				throw new PluginNotFoundException(WoTClient.WOT_PLUGIN_NAME);
			return loaded;
		}

		@Override
		public FCPPluginConnection connect(ClientSideFCPMessageHandler handler)
				throws PluginNotFoundException {
			getLoadedWoT();
			FakeConnection c = new FakeConnection(handler);
			connections.add(c);
			return c;
		}

		FakeConnection last() {
			return connections.get(connections.size() - 1);
		}
	}

	private static final class FakeConnection implements FCPPluginConnection {
		final ClientSideFCPMessageHandler handler;
		final List<FCPPluginMessage> sent = new ArrayList<FCPPluginMessage>();
		boolean closed;

		FakeConnection(ClientSideFCPMessageHandler handler) {
			this.handler = handler;
		}

		@Override
		public void send(FCPPluginMessage message) throws IOException {
			if(closed)
				throw new IOException("The server plugin has been unloaded.");
			sent.add(message);
		}

		@Override
		public void send(SendDirection direction, FCPPluginMessage message) throws IOException {
			assertSame(SendDirection.ToServer, direction);
			send(message);
		}

		@Override
		public FCPPluginMessage sendSynchronous(SendDirection direction,
				FCPPluginMessage message, long timeoutNanoSeconds) {
			throw new UnsupportedOperationException("WoTClient must not block");
		}

		@Override
		public FCPPluginMessage sendSynchronous(FCPPluginMessage message,
				long timeoutNanoSeconds) {
			throw new UnsupportedOperationException("WoTClient must not block");
		}

		@Override
		public UUID getID() {
			return UUID.randomUUID();
		}

		FCPPluginMessage lastSent() {
			return sent.get(sent.size() - 1);
		}

		/** Delivers the reply as fred does, and checks that the client does not reply. */
		void reply(FCPPluginMessage reply) {
			assertNull(handler.handlePluginFCPMessage(this, reply));
		}

		void replyToLast(SimpleFieldSet params) {
			reply(WoTReplies.reply(lastSent(), params));
		}
	}

	private final FakeWoT wot = new FakeWoT();
	private WoTClient client =
		new WoTClient(wot, TimeUnit.SECONDS.toMillis(30), TimeUnit.MINUTES.toMillis(10));

	@After
	public void tearDown() {
		client.terminate();
	}

	private static <T> T get(CompletableFuture<T> future) throws Exception {
		assertTrue("The future must be complete", future.isDone());
		try {
			return future.get();
		} catch(ExecutionException e) {
			throw (Exception)e.getCause();
		}
	}

	private static void assertFails(WoTException.Kind kind, CompletableFuture<?> future)
			throws Exception {
		try {
			get(future);
			fail("Expected " + kind);
		} catch(WoTException e) {
			assertSame(kind, e.getKind());
		}
	}

	@Test
	public void testGetOwnIdentities() throws Exception {
		CompletableFuture<List<OwnIdentity>> result = client.getOwnIdentities();
		assertFalse(result.isDone());
		FakeConnection c = wot.last();
		FCPPluginMessage request = c.lastSent();
		assertFalse(request.isReplyMessage());
		assertEquals("GetOwnIdentities", request.params.get("Message"));

		c.replyToLast(WoTReplies.handleGetOwnIdentities(WoTReplyParserTest.alice(),
			WoTReplyParserTest.bob()));
		List<OwnIdentity> own = get(result);
		assertEquals(2, own.size());
		assertTrue(own.get(0).hasFreechatContext());
		assertFalse(own.get(1).hasFreechatContext());
		assertEquals(0, client.getPendingRequestCount());
	}

	@Test
	public void testAddFreechatContext() throws Exception {
		CompletableFuture<Void> result = client.addFreechatContext(WoTReplyParserTest.BOB_ID);
		FakeConnection c = wot.last();
		SimpleFieldSet params = c.lastSent().params;
		assertEquals("AddContext", params.get("Message"));
		assertEquals(WoTReplyParserTest.BOB_ID, params.get("Identity"));
		assertEquals("Freechat", params.get("Context"));

		c.replyToLast(WoTReplies.handleAddContext());
		assertNull(get(result));
	}

	@Test
	public void testGetMembersKeepsScoresOfZeroOrMore() throws Exception {
		CompletableFuture<List<Identity>> result =
			client.getMembers(WoTReplyParserTest.ALICE_ID);
		FakeConnection c = wot.last();
		SimpleFieldSet params = c.lastSent().params;
		assertEquals("GetIdentitiesByScore", params.get("Message"));
		assertEquals(WoTReplyParserTest.ALICE_ID, params.get("Truster"));
		assertEquals("+", params.get("Selection"));
		assertEquals("Freechat", params.get("Context"));
		assertEquals("false", params.get("WantTrustValues"));

		FakeIdentity alice = WoTReplyParserTest.alice();
		// WoT would not list the last two: the client drops them if it does.
		FakeIdentity noContext = new FakeIdentity(WoTReplyParserTest.BOB_ID, "bob",
			WoTReplyParserTest.requestURI(WoTReplyParserTest.BOB_ID, 1), null, "Freetalk");
		c.replyToLast(WoTReplies.handleGetIdentitiesByScore(
			new FakeScore(alice, WoTReplyParserTest.carol(), 50, 1, 40),
			new FakeScore(alice, WoTReplyParserTest.dave(), 0, 2, 16),
			new FakeScore(alice, noContext, 10, 2, 16),
			new FakeScore(alice, WoTReplyParserTest.dave(), -5, 2, 16)));

		List<Identity> members = get(result);
		assertEquals(2, members.size());
		assertEquals(WoTReplyParserTest.CAROL_ID, members.get(0).getID());
		assertEquals(50, members.get(0).getScore());
		assertEquals(WoTReplyParserTest.DAVE_ID, members.get(1).getID());
		assertEquals(0, members.get(1).getScore());
	}

	@Test
	public void testGetIdentity() throws Exception {
		CompletableFuture<Identity> result = client.getIdentity(WoTReplyParserTest.CAROL_ID,
			WoTReplyParserTest.ALICE_ID);
		FakeConnection c = wot.last();
		SimpleFieldSet params = c.lastSent().params;
		assertEquals("GetIdentity", params.get("Message"));
		assertEquals(WoTReplyParserTest.CAROL_ID, params.get("Identity"));
		assertEquals(WoTReplyParserTest.ALICE_ID, params.get("Truster"));

		FakeIdentity carol = WoTReplyParserTest.carol();
		c.replyToLast(WoTReplies.handleGetIdentity(carol,
			new FakeScore(WoTReplyParserTest.alice(), carol, 12, 2, 16)));
		Identity identity = get(result);
		assertEquals(WoTReplyParserTest.CAROL_ID, identity.getID());
		assertEquals(12, identity.getScore());
		assertTrue(identity.isAcceptedMember());
	}

	/** The node must not follow its own identities, for example the active one listed in the
	 *  "Seen" entries of another node. */
	@Test
	public void testGetOwnIdentityIsNoMember() throws Exception {
		CompletableFuture<Identity> result = client.getIdentity(WoTReplyParserTest.ALICE_ID,
			WoTReplyParserTest.ALICE_ID);
		FakeIdentity alice = WoTReplyParserTest.alice();
		wot.last().replyToLast(WoTReplies.handleGetIdentity(alice,
			new FakeScore(alice, alice, Integer.MAX_VALUE, 0, 100)));
		Identity identity = get(result);
		assertTrue(identity.isOwnIdentity());
		assertTrue(identity.hasContext("Freechat"));
		assertFalse(identity.isAcceptedMember());
	}

	@Test
	public void testUnknownIdentity() throws Exception {
		CompletableFuture<Identity> result = client.getIdentity(WoTReplyParserTest.DAVE_ID,
			WoTReplyParserTest.ALICE_ID);
		FakeConnection c = wot.last();
		c.reply(WoTReplies.errorMessageFCP(c.lastSent(),
			"plugins.WebOfTrust.exceptions.UnknownIdentityException: "
				+ WoTReplyParserTest.DAVE_ID));
		assertFails(WoTException.Kind.UNKNOWN_IDENTITY, result);
	}

	@Test
	public void testUnknownOwnIdentity() throws Exception {
		CompletableFuture<List<Identity>> result = client.getMembers(WoTReplyParserTest.CAROL_ID);
		FakeConnection c = wot.last();
		c.reply(WoTReplies.errorMessageFCP(c.lastSent(),
			"plugins.WebOfTrust.exceptions.UnknownIdentityException: "
				+ WoTReplyParserTest.CAROL_ID));
		assertFails(WoTException.Kind.UNKNOWN_OWN_IDENTITY, result);
	}

	/** A line feed would make SimpleFieldSet throw: the future fails instead, without asking
	 *  WoT. */
	@Test
	public void testInvalidIDs() throws Exception {
		assertFails(WoTException.Kind.UNKNOWN_IDENTITY,
			client.getIdentity("a\nMessage=RemoveContext", WoTReplyParserTest.ALICE_ID));
		assertFails(WoTException.Kind.UNKNOWN_OWN_IDENTITY,
			client.getIdentity(WoTReplyParserTest.CAROL_ID, "a\nb"));
		assertFails(WoTException.Kind.UNKNOWN_OWN_IDENTITY, client.getMembers(""));
		assertFails(WoTException.Kind.UNKNOWN_OWN_IDENTITY, client.addFreechatContext("a\rb"));
		assertTrue(wot.connections.isEmpty());
	}

	@Test
	public void testErrorReply() throws Exception {
		CompletableFuture<Void> result = client.addFreechatContext(WoTReplyParserTest.BOB_ID);
		FakeConnection c = wot.last();
		c.reply(WoTReplies.errorMessageFCP(c.lastSent(),
			"java.lang.RuntimeException: database closed"));
		assertFails(WoTException.Kind.ERROR, result);
	}

	@Test
	public void testBadReplyFailsOnlyItsRequest() throws Exception {
		CompletableFuture<List<OwnIdentity>> first = client.getOwnIdentities();
		CompletableFuture<List<Identity>> second = client.getMembers(WoTReplyParserTest.ALICE_ID);
		FakeConnection c = wot.last();
		SimpleFieldSet broken = WoTReplies.handleGetOwnIdentities(WoTReplyParserTest.alice());
		broken.removeValue("RequestURI0");
		c.reply(WoTReplies.reply(c.sent.get(0), broken));
		assertFails(WoTException.Kind.BAD_REPLY, first);
		assertFalse(second.isDone());

		c.reply(WoTReplies.reply(c.sent.get(1), WoTReplies.handleGetIdentitiesByScore()));
		assertTrue(get(second).isEmpty());
	}

	@Test
	public void testNotLoaded() throws Exception {
		wot.loaded = null;
		assertFails(WoTException.Kind.NOT_LOADED, client.getOwnIdentities());
		assertTrue(wot.connections.isEmpty());
		assertEquals(0, client.getPendingRequestCount());

		wot.loaded = new Object();
		CompletableFuture<List<OwnIdentity>> result = client.getOwnIdentities();
		wot.last().replyToLast(WoTReplies.handleGetOwnIdentities());
		assertTrue(get(result).isEmpty());
	}

	/** Waits for the timeout of a request, and returns the FCP message which it sent. */
	private FCPPluginMessage awaitTimeout(CompletableFuture<?> result) throws Exception {
		FCPPluginMessage request = wot.last().lastSent();
		try {
			result.get(10, TimeUnit.SECONDS);
			fail();
		} catch(ExecutionException e) {
			assertSame(WoTException.Kind.TIMEOUT, ((WoTException)e.getCause()).getKind());
		}
		return request;
	}

	@Test
	public void testTimeout() throws Exception {
		client.terminate();
		client = new WoTClient(wot, 50, TimeUnit.MINUTES.toMillis(10));
		CompletableFuture<List<OwnIdentity>> result = client.getOwnIdentities();
		FCPPluginMessage request = awaitTimeout(result);
		assertEquals(0, client.getPendingRequestCount());

		// The late reply is ignored.
		wot.last().reply(WoTReplies.reply(request, WoTReplies.handleGetOwnIdentities()));
		assertFails(WoTException.Kind.TIMEOUT, result);
	}

	/** After a timeout, the thread of fred which handles the request may still wait for the
	 *  lock of WoT: nothing is sent until WoT replied to it. */
	@Test
	public void testBusyAfterTimeoutUntilTheLateReply() throws Exception {
		client.terminate();
		client = new WoTClient(wot, 50, TimeUnit.MINUTES.toMillis(10));
		FCPPluginMessage late = awaitTimeout(client.getOwnIdentities());
		FakeConnection c = wot.last();

		assertFails(WoTException.Kind.BUSY, client.getOwnIdentities());
		assertFails(WoTException.Kind.BUSY, client.getMembers(WoTReplyParserTest.ALICE_ID));
		assertFails(WoTException.Kind.BUSY,
			client.getIdentity(WoTReplyParserTest.CAROL_ID, WoTReplyParserTest.ALICE_ID));
		assertEquals(1, c.sent.size());

		c.reply(WoTReplies.reply(late, WoTReplies.handleGetOwnIdentities()));
		CompletableFuture<List<OwnIdentity>> result = client.getOwnIdentities();
		assertEquals(2, c.sent.size());
		c.replyToLast(WoTReplies.handleGetOwnIdentities());
		assertTrue(get(result).isEmpty());
	}

	/** A request which was sent before the timeout keeps waiting for its reply, and callers
	 *  still share it. */
	@Test
	public void testBusyDoesNotFailTheRequestsSentBefore() throws Exception {
		client.terminate();
		client = new WoTClient(wot, 1000, TimeUnit.MINUTES.toMillis(10));
		CompletableFuture<List<OwnIdentity>> first = client.getOwnIdentities();
		Thread.sleep(500);
		CompletableFuture<List<Identity>> second = client.getMembers(WoTReplyParserTest.ALICE_ID);
		awaitTimeout(first);
		assertFalse(second.isDone());
		CompletableFuture<List<Identity>> shared =
			client.getMembers(WoTReplyParserTest.ALICE_ID);
		wot.last().reply(WoTReplies.reply(wot.last().sent.get(1),
			WoTReplies.handleGetIdentitiesByScore()));
		assertTrue(get(second).isEmpty());
		assertTrue(get(shared).isEmpty());
		// Still busy: the reply to the request which timed out has not arrived.
		assertFails(WoTException.Kind.BUSY, client.getOwnIdentities());
	}

	/** A reply may be lost, for example when WoT is unloaded: being busy ends after a while. */
	@Test
	public void testBusyEndsAfterADelay() throws Exception {
		client.terminate();
		client = new WoTClient(wot, 50, 1000);
		awaitTimeout(client.getOwnIdentities());
		assertFails(WoTException.Kind.BUSY, client.getOwnIdentities());
		Thread.sleep(1200);
		client.getOwnIdentities();
		assertEquals(2, wot.last().sent.size());
	}

	/** A reloaded WoT is a new one, whose lock nobody waits for. */
	@Test
	public void testBusyEndsWhenWoTIsReloaded() throws Exception {
		client.terminate();
		client = new WoTClient(wot, 50, TimeUnit.MINUTES.toMillis(10));
		awaitTimeout(client.getOwnIdentities());
		assertFails(WoTException.Kind.BUSY, client.getOwnIdentities());
		wot.loaded = new Object();
		client.getOwnIdentities();
		assertEquals(2, wot.connections.size());
		assertEquals(1, wot.last().sent.size());
	}

	/** Equal requests in flight are sent once, so that WoT keeps one thread of fred waiting
	 *  for them, not one per caller. */
	@Test
	public void testEqualRequestsAreSentOnce() throws Exception {
		String alice = WoTReplyParserTest.ALICE_ID;
		String bob = WoTReplyParserTest.BOB_ID;
		String carol = WoTReplyParserTest.CAROL_ID;
		CompletableFuture<Identity> carolForAlice1 = client.getIdentity(carol, alice);
		CompletableFuture<Identity> carolForAlice2 = client.getIdentity(carol, alice);
		CompletableFuture<Identity> carolForBob = client.getIdentity(carol, bob);
		CompletableFuture<List<Identity>> members1 = client.getMembers(alice);
		CompletableFuture<List<Identity>> members2 = client.getMembers(alice);
		CompletableFuture<List<OwnIdentity>> own1 = client.getOwnIdentities();
		CompletableFuture<List<OwnIdentity>> own2 = client.getOwnIdentities();
		FakeConnection c = wot.last();
		assertEquals(4, c.sent.size());
		assertEquals(4, client.getPendingRequestCount());

		FakeIdentity carolIdentity = WoTReplyParserTest.carol();
		c.reply(WoTReplies.reply(c.sent.get(0), WoTReplies.handleGetIdentity(carolIdentity,
			new FakeScore(WoTReplyParserTest.alice(), carolIdentity, 3, 1, 40))));
		assertEquals(3, get(carolForAlice1).getScore());
		assertSame(get(carolForAlice1), get(carolForAlice2));
		assertFalse(carolForBob.isDone());

		c.reply(WoTReplies.errorMessageFCP(c.sent.get(2),
			"java.lang.RuntimeException: database closed"));
		assertFails(WoTException.Kind.ERROR, members1);
		assertFails(WoTException.Kind.ERROR, members2);

		c.reply(WoTReplies.reply(c.sent.get(3), WoTReplies.handleGetOwnIdentities(
			WoTReplyParserTest.alice())));
		assertSame(get(own1), get(own2));
		try {
			get(own1).clear();
			fail("A shared list must be unmodifiable");
		} catch(UnsupportedOperationException e) {
			// Expected
		}

		// Once answered, a request is sent again.
		client.getOwnIdentities();
		assertEquals(5, c.sent.size());
	}

	/** Each caller gets a future of its own: one who cancels it does not fail the others. */
	@Test
	public void testCancellingASharedRequestDoesNotFailTheOthers() throws Exception {
		CompletableFuture<List<OwnIdentity>> first = client.getOwnIdentities();
		CompletableFuture<List<OwnIdentity>> second = client.getOwnIdentities();
		first.cancel(false);
		wot.last().replyToLast(WoTReplies.handleGetOwnIdentities());
		assertTrue(get(second).isEmpty());
	}

	/** An Error of the parser must not leave the callers waiting for ever. */
	@Test
	public void testErrorOfTheParserFailsTheRequest() throws Exception {
		SimpleFieldSet params = new SimpleFieldSet(true);
		params.putOverwrite("Message", "Ping");
		CompletableFuture<Object> result = client.request(params, "Ping", "Pong", null, null,
				new WoTClient.ReplyParser<Object>() {
			@Override
			public Object parse(SimpleFieldSet reply) {
				throw new OutOfMemoryError("Test");
			}
		});
		FakeConnection c = wot.last();
		SimpleFieldSet pong = new SimpleFieldSet(true);
		pong.putOverwrite("Message", "Pong");
		try {
			c.replyToLast(pong);
			fail();
		} catch(OutOfMemoryError e) {
			// fred catches and logs it.
		}
		assertFails(WoTException.Kind.BAD_REPLY, result);
		assertEquals(0, client.getPendingRequestCount());
	}

	@Test
	public void testOneConnectionForSeveralRequests() throws Exception {
		client.getOwnIdentities();
		client.getMembers(WoTReplyParserTest.ALICE_ID);
		assertEquals(1, wot.connections.size());
		assertEquals(2, wot.last().sent.size());
		assertEquals(2, client.getPendingRequestCount());
	}

	@Test
	public void testDisconnected() throws Exception {
		client.getOwnIdentities();
		FakeConnection first = wot.last();
		first.closed = true;
		assertFails(WoTException.Kind.DISCONNECTED,
			client.getMembers(WoTReplyParserTest.ALICE_ID));
		assertEquals(1, client.getPendingRequestCount()); // The first one waits for its reply

		CompletableFuture<List<Identity>> result = client.getMembers(WoTReplyParserTest.ALICE_ID);
		FakeConnection second = wot.last();
		assertNotSame(first, second);
		second.replyToLast(WoTReplies.handleGetIdentitiesByScore());
		assertTrue(get(result).isEmpty());
	}

	@Test
	public void testReconnectsWhenWoTIsReloaded() throws Exception {
		client.getOwnIdentities();
		FakeConnection first = wot.last();
		wot.loaded = new Object();
		client.getMembers(WoTReplyParserTest.ALICE_ID);
		assertEquals(2, wot.connections.size());
		assertEquals(1, first.sent.size());
		assertEquals(1, wot.last().sent.size());
	}

	@Test
	public void testTerminate() throws Exception {
		CompletableFuture<List<OwnIdentity>> pending = client.getOwnIdentities();
		FakeConnection c = wot.last();
		FCPPluginMessage request = c.lastSent();
		client.terminate();
		assertFails(WoTException.Kind.TERMINATED, pending);
		assertFails(WoTException.Kind.TERMINATED, client.getOwnIdentities());
		assertFails(WoTException.Kind.TERMINATED,
			client.getMembers(WoTReplyParserTest.ALICE_ID));
		assertEquals(1, c.sent.size());
		assertEquals(1, wot.connections.size()); // No new connection after the termination

		c.reply(WoTReplies.reply(request, WoTReplies.handleGetOwnIdentities()));
		assertFails(WoTException.Kind.TERMINATED, pending);
	}

	/** WoT only sends messages of its own for subscriptions, which Freechat does not use. */
	@Test
	public void testRefusesMessagesWhichAreNoReply() {
		client.getOwnIdentities();
		FakeConnection c = wot.last();
		SimpleFieldSet params = new SimpleFieldSet(true);
		params.putOverwrite("Message", "IdentityChangedNotification");
		FCPPluginMessage reply =
			c.handler.handlePluginFCPMessage(c, FCPPluginMessage.construct(params, null));
		assertNotNull(reply);
		assertEquals(Boolean.FALSE, reply.success);
		assertEquals(1, client.getPendingRequestCount());
	}
}
