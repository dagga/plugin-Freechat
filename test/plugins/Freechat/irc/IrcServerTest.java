/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

/** The server end to end: real sockets on 127.0.0.1, the {@link FakeChatService} behind. */
public final class IrcServerTest {

	static final String OWN = "OWN1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	static final String OTHER_OWN = "OTH1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	static final String BOB = "BOB1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	static final String EVIL = "EVL1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	static final RoomName LOBBY = RoomName.parse("lobby");

	/** No test may hang the build, whatever goes wrong. */
	@Rule public final Timeout timeout = new Timeout(60, TimeUnit.SECONDS);

	final SlowViews service = new SlowViews();
	private IrcServer server;
	private final List<TestIrcClient> clients = new ArrayList<TestIrcClient>();

	@After public void stop() throws IOException {
		for(TestIrcClient client : clients)
			client.close();
		if(server != null)
			server.stop();
	}

	/** Starts a server, with an identity which publishes unless told otherwise. */
	private void start(String password, IrcServer.Limits limits, boolean identity)
			throws IOException {
		service.addOwnIdentity(OWN, "me", true);
		service.addOwnIdentity(OTHER_OWN, "other", true);
		if(identity)
			service.simulatePublishingIdentity(OWN);
		server = new IrcServer(service, InetAddress.getLoopbackAddress(), 0, password, limits);
		server.start();
	}

	private void start() throws IOException {
		start(null, new IrcServer.Limits(), true);
	}

	private TestIrcClient connect() throws IOException {
		TestIrcClient client = new TestIrcClient(server.getPort());
		clients.add(client);
		return client;
	}

	/** Connects, registers as alice and joins the lobby. */
	private TestIrcClient joined() throws IOException {
		TestIrcClient client = connect();
		client.register("alice");
		client.send("JOIN #lobby");
		client.expect(" 366 alice #lobby ");
		return client;
	}

	private void waitForCall(String call) {
		long end = System.currentTimeMillis() + TestIrcClient.TIMEOUT_MILLIS;
		while(!service.calls.contains(call)) {
			if(System.currentTimeMillis() > end)
				fail("Not called: " + call + "; calls: " + service.calls);
			Thread.yield();
		}
	}

	private static int count(List<String> lines, String text) {
		int n = 0;
		for(String line : lines) {
			if(line.contains(text))
				n++;
		}
		return n;
	}

	private static boolean anyContains(List<String> lines, String text) {
		for(String line : lines) {
			if(line.contains(text))
				return true;
		}
		return false;
	}

	@Test public void stopTellsTheClientsWhy() throws IOException {
		start();
		TestIrcClient registered = joined();
		TestIrcClient unregistered = connect();
		// Accepted, and not registered.
		unregistered.send("CAP LS 302");
		unregistered.expect(" CAP * LS ");
		server.stop("Settings changed");
		registered.expect("ERROR :Closing link: Settings changed");
		registered.expectClosed();
		unregistered.expect("ERROR :Closing link: Settings changed");
		unregistered.expectClosed();
	}

	@Test public void failedStartFreesThePort() throws IOException {
		int port;
		try(ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			port = probe.getLocalPort();
		}
		FakeChatService broken = new FakeChatService() {
			@Override public synchronized void addListener(ChatListener listener) {
				throw new IllegalStateException("No listener");
			}
		};
		IrcServer failing = new IrcServer(broken, InetAddress.getLoopbackAddress(), port, null,
			new IrcServer.Limits());
		try {
			failing.start();
			fail();
		} catch(IllegalStateException e) {
			assertEquals("No listener", e.getMessage());
		}
		assertEquals(-1, failing.getPort());
		try(ServerSocket again = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
			assertEquals(port, again.getLocalPort());
		}
		failing.stop();
	}

	@Test public void registersWithTheWelcome() throws IOException {
		start();
		TestIrcClient client = connect();
		client.register("alice");
		List<String> lines = client.received;
		assertTrue(anyContains(lines, ":irc.freechat 001 alice :Welcome to Freechat, alice"));
		assertTrue(anyContains(lines, " 005 alice CHANTYPES=# CHANMODES=b,,,n NICKLEN=50"
			+ " CHANNELLEN=33 TOPICLEN=200 CASEMAPPING=ascii "));
		assertTrue(anyContains(lines, " 372 alice :- - Source tracing"));
		client.expect("NOTICE alice :You chat as me|OWN1, the WoT identity " + OWN);
		client.send("CAP LIST");
		client.expect(" CAP alice LIST ");
		client.send("FOO bar");
		client.expect(":irc.freechat 421 alice FOO :Unknown command");
	}

	@Test public void refusesCommandsBeforeRegistration() throws IOException {
		start();
		TestIrcClient client = connect();
		client.send("JOIN #lobby");
		client.expect(" 451 * :You have not registered");
		client.send("PING :early");
		client.expect(":irc.freechat PONG irc.freechat early");
		client.send("NICK 9lives");
		client.expect(" 432 * 9lives :Erroneous nickname");
	}

	@Test public void joinsSendsAMessageAndAnAction() throws IOException {
		start();
		TestIrcClient client = connect();
		client.register("alice");
		client.send("JOIN #Lobby,#bad.name");
		List<String> lines = client.readUntil(" 366 alice #lobby ");
		assertTrue(anyContains(lines, ":alice!guest@freechat JOIN #lobby"));
		assertTrue(anyContains(lines, " 353 alice = #lobby :alice"));
		assertTrue(anyContains(lines, " 403 alice #bad.name :"));
		assertTrue(service.calls.contains("join(lobby)"));
		client.expect("NOTICE #lobby :You are not present in #lobby yet");

		client.send("PRIVMSG #lobby :hello world");
		client.send("PRIVMSG #lobby :\u0001ACTION waves\u0001");
		waitForCall("sendMessage(lobby, waves, true)");
		assertTrue(service.calls.contains("sendMessage(lobby, hello world, false)"));
		// The messages come back from the service, but the client which wrote them has them.
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		client.expect(" JOIN #lobby");
		assertFalse(anyContains(client.sync(), "PRIVMSG"));
	}

	@Test public void echoesOwnMessagesWithEchoMessage() throws IOException {
		start();
		TestIrcClient client = connect();
		client.send("CAP LS");
		client.send("CAP REQ :echo-message");
		client.send("NICK alice");
		client.send("USER guest 0 * :x");
		client.expect(" CAP * ACK :echo-message");
		client.send("CAP END");
		client.expect(" 376 ");
		client.send("JOIN #lobby");
		client.expect(" 366 ");
		client.send("PRIVMSG #lobby :\u0001ACTION waves\u0001");
		client.expect(":alice!guest@freechat PRIVMSG #lobby :\u0001ACTION waves\u0001");
		client.send("CAP REQ :unknown-cap");
		client.expect(" CAP alice NAK :unknown-cap");
	}

	@Test public void showsOwnMessagesOfAnotherClient() throws IOException {
		start();
		TestIrcClient alice = joined();
		TestIrcClient other = connect();
		other.register("Alice2");
		other.expect(":Alice2!guest@freechat JOIN #lobby");
		alice.send("PRIVMSG #lobby :from alice");
		other.expect(":Alice2!guest@freechat PRIVMSG #lobby :from alice");
	}

	@Test public void showsTheMembersAndTheirMessages() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		client.expect(":bob|BOB1!member@" + BOB + " JOIN #lobby");
		service.simulateMessage(LOBBY, BOB, "hi alice", false);
		client.expect(":bob|BOB1!member@" + BOB + " PRIVMSG #lobby :hi alice");
		service.simulateMessage(LOBBY, BOB, "smiles", true);
		client.expect(":bob|BOB1!member@" + BOB + " PRIVMSG #lobby :\u0001ACTION smiles\u0001");
		client.send("NAMES #lobby");
		client.expect(" 353 alice = #lobby :alice bob|BOB1");
		client.send("WHOIS BOB|bob1");
		List<String> lines = client.readUntil(" 318 ");
		assertTrue(anyContains(lines, " 311 alice bob|BOB1 member " + BOB + " * :bob"));
		assertTrue(anyContains(lines, " 320 alice bob|BOB1 :is the WoT identity " + BOB));
		assertTrue(anyContains(lines, " 319 alice bob|BOB1 :#lobby"));
		client.send("WHOIS alice");
		client.expect(" 320 alice alice :is your identity me|OWN1, " + OWN);
		client.send("WHO #lobby");
		lines = client.readUntil(" 315 ");
		assertTrue(anyContains(lines, " 352 alice #lobby member " + BOB
			+ " irc.freechat bob|BOB1 H :0 bob"));
		client.send("LIST");
		client.expect(" 322 alice #lobby 2 :");
	}

	@Test public void mapsTopicsBothWays() throws IOException {
		start();
		TestIrcClient client = joined();
		client.send("TOPIC #lobby");
		client.expect(" 331 alice #lobby :No topic is set");
		client.send("TOPIC #lobby :Our topic");
		client.expect(":alice!guest@freechat TOPIC #lobby :Our topic");
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateTopic(LOBBY, BOB, "Bob's topic");
		client.expect(":bob|BOB1!member@" + BOB + " TOPIC #lobby :Bob's topic");
		client.send("TOPIC #lobby");
		client.expect(" 332 alice #lobby :Bob's topic");
		client.expect(" 333 alice #lobby bob|BOB1 :1767225600");
	}

	@Test public void aRenameDoesNotShowTheTopicAsSetAgain() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateTopic(LOBBY, BOB, "Bob's topic");
		client.expect(" TOPIC #lobby :Bob's topic");
		service.simulateRename(BOB, "robert");
		client.send("TOPIC #lobby");
		List<String> lines = client.readUntil(" 333 alice #lobby robert|BOB1 ");
		assertFalse(anyContains(lines, " TOPIC #lobby :"));
	}

	@Test public void showsTheTopicOnJoin() throws IOException {
		start();
		service.join(LOBBY);
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateTopic(LOBBY, BOB, "Welcome");
		TestIrcClient client = connect();
		client.register("alice");
		List<String> lines = client.readUntil(" 366 alice #lobby ");
		assertTrue(anyContains(lines, " 332 alice #lobby :Welcome"));
	}

	@Test public void partsOnlyOnPart() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMemberLeft(LOBBY, BOB, ChatListener.Departure.TIMED_OUT);
		client.expect(":bob|BOB1!member@" + BOB + " PART #lobby :Timed out: nothing read");
		client.send("PART #lobby :see you");
		client.expect(":alice!guest@freechat PART #lobby");
		assertTrue(service.calls.contains("part(lobby)"));
		client.send("PART #lobby");
		client.expect(" 442 alice #lobby :You're not on that channel");

		client.send("JOIN #lobby");
		client.expect(" 366 alice #lobby ");
		client.send("QUIT :bye");
		client.expect("ERROR :Closing link: Quit");
		client.expectClosed();
		// Presence is tied to the node: a QUIT parts nothing.
		assertEquals(1, countCalls("part(lobby)"));
		assertTrue(service.getStatus().join().getJoinedRooms().contains(LOBBY));
	}

	private int countCalls(String call) {
		int count = 0;
		synchronized(service.calls) {
			for(String c : service.calls) {
				if(c.equals(call))
					count++;
			}
		}
		return count;
	}

	@Test public void joinsTheRoomsOfTheUserOnConnect() throws IOException {
		start();
		service.join(RoomName.parse("alpha"));
		service.join(LOBBY);
		TestIrcClient client = connect();
		client.register("alice");
		client.expect(":alice!guest@freechat JOIN #alpha");
		client.expect(":alice!guest@freechat JOIN #lobby");
		// A room joined from another interface appears too.
		service.join(RoomName.parse("beta"));
		client.expect(":alice!guest@freechat JOIN #beta");
		service.part(RoomName.parse("beta"));
		client.expect(":alice!guest@freechat PART #beta");
	}

	@Test public void replaysTheLastMessagesAsNotices() throws IOException {
		start();
		service.join(LOBBY);
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMessage(LOBBY, BOB, "earlier", false);
		service.simulateMessage(LOBBY, BOB, "dances", true);
		TestIrcClient client = connect();
		client.register("alice");
		client.expect(":irc.freechat NOTICE #lobby :[");
		String last = client.received.get(client.received.size() - 1);
		assertTrue(last, last.endsWith("] <bob|BOB1> earlier"));
		assertTrue(client.readLine().endsWith("] * bob|BOB1 dances"));
	}

	@Test public void replaysTheLastMessagesWithServerTime() throws IOException {
		start();
		service.join(LOBBY);
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMessage(LOBBY, BOB, "earlier", false);
		TestIrcClient client = connect();
		client.send("CAP LS");
		client.send("CAP REQ :server-time");
		client.send("NICK alice");
		client.send("USER guest 0 * :x");
		client.send("CAP END");
		client.expect("@time=2026-01-01T00:00:00.000Z :bob|BOB1!member@" + BOB
			+ " PRIVMSG #lobby :earlier");
	}

	@Test public void appliesTheEventsAfterTheViewOnly() throws IOException {
		start();
		service.join(LOBBY);
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMessage(LOBBY, BOB, "one", false);
		service.delay = true;
		TestIrcClient client = connect();
		client.register("alice");
		waitForCall("getRoomView(lobby)");
		// Events while the view comes: the view does not include them.
		service.simulateMessage(LOBBY, BOB, "two", false);
		service.simulateMemberJoined(LOBBY, EVIL, "evil");
		assertFalse(anyContains(client.sync(), "#lobby"));
		service.release();
		List<String> lines = client.readUntil(" 366 alice #lobby ");
		assertTrue(anyContains(lines, " 353 alice = #lobby :alice bob|BOB1"));
		lines = client.readUntil("evil|EVL1!member@" + EVIL + " JOIN #lobby");
		lines.addAll(client.sync());
		assertEquals(1, count(client.received, "> one"));
		assertEquals(1, count(client.received, "PRIVMSG #lobby :two"));
		assertEquals(0, count(client.received, "bob|BOB1!member@" + BOB + " JOIN"));
		assertEquals(1, count(client.received, "evil|EVL1!member@" + EVIL + " JOIN"));
	}

	@Test public void showsNothingTwiceAfterPartAndJoin() throws IOException {
		start();
		TestIrcClient client = joined();
		// Events of the room before the view, then the view: nothing twice, nothing lost.
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMessage(LOBBY, BOB, "one", false);
		client.expect("PRIVMSG #lobby :one");
		client.send("PART #lobby");
		client.expect(" PART #lobby");
		client.send("JOIN #lobby");
		List<String> lines = client.readUntil(" 366 alice #lobby ");
		assertFalse(anyContains(lines, "bob|BOB1!member@" + BOB + " JOIN"));
		service.simulateMessage(LOBBY, BOB, "two", false);
		lines = client.readUntil("PRIVMSG #lobby :two");
		assertFalse(anyContains(lines, "PRIVMSG #lobby :one"));
	}

	@Test public void renamesMembers() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, null);
		client.expect(":_|BOB1!member@" + BOB + " JOIN #lobby");
		service.simulateRename(BOB, "bob");
		client.expect(":_|BOB1!member@" + BOB + " NICK bob|BOB1");
		client.send("NICK bob|BOB1");
		client.expect(" 433 alice bob|BOB1 :Nickname is already in use");
		client.send("NICK carol");
		client.expect(":alice!guest@freechat NICK carol");
		service.simulateMessage(LOBBY, BOB, "hi carol", false);
		client.expect(":bob|BOB1!member@" + BOB + " PRIVMSG #lobby :hi carol");
	}

	@Test public void makesHostileNamesAndTextsSafe() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, EVIL, "9 x\r\nQUIT :x");
		String line = client.expect(" JOIN #lobby");
		assertEquals(":_9_x__QUIT__x|EVL1!member@" + EVIL + " JOIN #lobby", line);
		service.simulateMessage(LOBBY, EVIL, "a\r\nKILL alice\u0000\u0001DCC SEND x\u0001 b",
			false);
		line = client.expect(" PRIVMSG #lobby :");
		assertEquals(":_9_x__QUIT__x|EVL1!member@" + EVIL + " PRIVMSG #lobby :aKILL aliceDCC SEND"
			+ " x b", line);
		service.simulateTopic(LOBBY, EVIL, "t\r\nQUIT");
		client.expect(" TOPIC #lobby :tQUIT");
		client.send("PRIVMSG #lobby :\u0001VERSION\u0001");
		client.expect("NOTICE #lobby :Only CTCP ACTION (/me) is sent to a room");
		client.sync();
		assertFalse(anyContains(service.calls, "VERSION"));
	}

	@Test public void refusesAnOversizedLineAndGoesOn() throws IOException {
		start();
		TestIrcClient client = joined();
		StringBuilder line = new StringBuilder("PRIVMSG #lobby :");
		while(line.length() < 2000)
			line.append("x");
		client.send(line.toString());
		client.expect(" 417 alice :Input line was too long");
		client.send("PRIVMSG #lobby :short");
		waitForCall("sendMessage(lobby, short, false)");
		assertFalse(anyContains(service.calls, "xxxx"));
	}

	@Test public void replacesInvalidUtf8() throws IOException {
		start();
		TestIrcClient client = joined();
		client.sendRaw(new byte[] {'P', 'R', 'I', 'V', 'M', 'S', 'G', ' ', '#', 'l', 'o', 'b',
			'b', 'y', ' ', ':', 'a', (byte) 0xff, 'b', '\r', '\n'});
		waitForCall("sendMessage(lobby, a\ufffdb, false)");
	}

	@Test public void refusesPrivateMessagesAndIgnoresNotices() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		client.send("PRIVMSG bob|BOB1 :secret");
		client.expect(" 531 alice bob|BOB1 :Private messages are not supported yet");
		client.send("PRIVMSG nobody :x");
		client.expect(" 401 alice nobody :No such nick/channel");
		client.send("NOTICE #lobby :automatic");
		client.send("PRIVMSG #elsewhere :x");
		client.expect(" 404 alice #elsewhere :Cannot send to channel");
		assertFalse(anyContains(service.calls, "automatic"));
	}

	@Test public void answersModeAndAway() throws IOException {
		start();
		TestIrcClient client = joined();
		client.send("MODE #lobby");
		client.expect(" 324 alice #lobby :+n");
		client.send("MODE #lobby b");
		client.expect(" 368 alice #lobby :End of channel ban list");
		client.send("MODE #lobby +o alice");
		client.expect(" 482 alice #lobby :Freechat has no channel operators");
		client.send("MODE alice");
		client.expect(" 221 alice :+");
		client.send("AWAY :lunch");
		client.expect(" 306 alice :You have been marked as being away");
		client.send("AWAY");
		client.expect(" 305 alice :");
	}

	@Test public void showsFailedMessagesAndProblems() throws IOException {
		start();
		TestIrcClient client = joined();
		client.send("PRIVMSG #lobby :lost");
		waitForCall("sendMessage(lobby, lost, false)");
		client.send("PART #lobby");
		client.expect("NOTICE alice :Not sent (you left the room first): lost");
		service.simulateProblem(ChatStatus.Problem.NETWORK_UNREACHABLE, true);
		client.expect("NOTICE alice :Problem: requests to the network keep failing.");
		service.simulateProblem(ChatStatus.Problem.NETWORK_UNREACHABLE, false);
		client.expect("NOTICE alice :Solved: requests to the network keep failing.");
	}

	@Test public void tellsOfAnIdentitySwitch() throws IOException {
		start();
		TestIrcClient client = joined();
		client.send("PRIVMSG #lobby :before");
		waitForCall("sendMessage(lobby, before, false)");
		service.setActiveIdentity(OTHER_OWN);
		client.expect("NOTICE alice :You chat as other|OTH1");
		client.expect("NOTICE alice :Identity switch from me|OWN1: you can read, but not write");
		client.send("PRIVMSG #lobby :during");
		client.expect(" 404 alice #lobby :Not sent: an identity switch is pending until about");
		service.simulateSwitchComplete();
		client.expect("NOTICE alice :The identity switch is over");
		client.send("WHOIS alice");
		client.expect(" 320 alice alice :is your identity other|OTH1, " + OTHER_OWN);
	}

	@Test public void tellsThatNoIdentityIsActive() throws IOException {
		start(null, new IrcServer.Limits(), false);
		TestIrcClient client = connect();
		client.register("alice");
		client.expect("NOTICE alice :No identity is active: choose one on the Freechat page");
		client.send("JOIN #lobby");
		client.expect(" 477 alice #lobby :Cannot join channel: No identity is active");
		assertFalse(service.calls.contains("join(lobby)"));
	}

	@Test public void tellsOfThePresence() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateOwnPresence(LOBBY, RoomView.OwnPresence.PRESENT);
		client.expect("NOTICE #lobby :You are now present in #lobby.");
	}

	@Test public void requiresThePassword() throws IOException {
		IrcServer.Limits limits = new IrcServer.Limits();
		limits.passwordFailureDelayMillis = 300;
		start("secret", limits, true);
		TestIrcClient wrong = connect();
		wrong.send("PASS wrong");
		wrong.send("NICK alice");
		wrong.send("USER guest 0 * :x");
		wrong.expect(" 464 alice :Password incorrect");
		wrong.expectClosed();
		TestIrcClient none = connect();
		none.send("NICK alice");
		none.send("USER guest 0 * :x");
		none.expect(" 464 alice :Password incorrect");
		// Every check waits after a wrong password, the right one too.
		long begin = System.nanoTime();
		TestIrcClient right = connect();
		right.send("PASS secret");
		right.send("NICK alice");
		right.send("USER guest 0 * :x");
		right.expect(" 001 alice ");
		assertTrue(System.nanoTime() - begin >= TimeUnit.MILLISECONDS.toNanos(250));
	}

	@Test public void acceptsTheRightPasswordAtOnce() throws IOException {
		start("secret", new IrcServer.Limits(), true);
		long begin = System.nanoTime();
		TestIrcClient right = connect();
		right.send("PASS secret");
		right.register("alice");
		assertTrue(System.nanoTime() - begin < TimeUnit.MILLISECONDS.toNanos(900));
	}

	/** A web page sends the request line and headers first: the body never counts. */
	private void assertRefused(String request) throws IOException {
		start();
		TestIrcClient browser = connect();
		browser.sendRaw(request.getBytes(StandardCharsets.UTF_8));
		browser.expectClosed();
		assertFalse(anyContains(browser.received, " 001 "));
		// The service got nothing: the server closed before reading the body.
		TestIrcClient client = connect();
		client.register("alice");
		client.sync();
		assertFalse(service.calls.toString(), service.calls.contains("join(attacker)"));
	}

	@Test public void refusesAnHttpPost() throws IOException {
		String body = "NICK x\r\nUSER x 0 * :x\r\nJOIN #attacker\r\n";
		assertRefused("POST / HTTP/1.1\r\nHost: 127.0.0.1:6667\r\n"
			+ "Origin: https://evil.example\r\nContent-Type: text/plain\r\n"
			+ "Content-Length: " + body.length() + "\r\n\r\n" + body);
	}

	@Test public void refusesAFormSentAsText() throws IOException {
		// <form enctype="text/plain"> with a field "NICK x" whose value is the rest.
		String body = "NICK x=\r\nUSER x 0 * :x\r\nJOIN #attacker\r\n\r\n";
		assertRefused("POST /irc HTTP/1.1\r\nHost: localhost:6667\r\n"
			+ "Content-Type: text/plain\r\nContent-Length: " + body.length() + "\r\n"
			+ "Origin: null\r\n\r\n" + body);
	}

	@Test public void refusesAWebSocket() throws IOException {
		assertRefused("GET /chat HTTP/1.1\r\nHost: 127.0.0.1:6667\r\nUpgrade: websocket\r\n"
			+ "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
			+ "Sec-WebSocket-Version: 13\r\nOrigin: https://evil.example\r\n\r\n"
			+ "JOIN #attacker\r\n");
	}

	@Test public void refusesAHeaderLine() throws IOException {
		assertRefused("NICK x\r\nHost: 127.0.0.1\r\nUSER x 0 * :x\r\nJOIN #attacker\r\n");
	}

	@Test public void limitsTheLinesBeforeRegistration() throws IOException {
		IrcServer.Limits limits = new IrcServer.Limits();
		limits.maxLinesBeforeRegistration = 5;
		start(null, limits, true);
		TestIrcClient client = connect();
		for(int i = 0; i < 6; i++)
			client.send("PING :p" + i);
		List<String> lines = client.readUntil("ERROR :Closing link: Too many lines");
		assertEquals(5, count(lines, " PONG "));
		client.expectClosed();
	}

	@Test public void dropsAnUnregisteredClientEvenIfItTalks() throws Exception {
		IrcServer.Limits limits = new IrcServer.Limits();
		limits.registrationTimeoutMillis = 500;
		limits.maxLinesBeforeRegistration = 1000;
		limits.tickMillis = 50;
		start(null, limits, true);
		TestIrcClient client = connect();
		for(int i = 0; ; i++) {
			assertTrue("Never dropped", i < 1000);
			client.send("PING :p" + i);
			String line = client.readLine();
			if(line.contains("ERROR :Closing link: Registration timeout"))
				break;
			assertTrue(line, line.endsWith(" p" + i));
			Thread.sleep(20);
		}
		client.expectClosed();
	}

	@Test public void limitsTheConnections() throws IOException {
		IrcServer.Limits limits = new IrcServer.Limits();
		limits.maxConnections = 2;
		start(null, limits, true);
		connect().register("a");
		connect().register("b");
		TestIrcClient third = connect();
		third.expect("ERROR :Too many connections");
		third.expectClosed();
	}

	@Test public void pingsAnIdleClientThenDropsIt() throws IOException {
		IrcServer.Limits limits = new IrcServer.Limits();
		limits.pingIntervalMillis = 500;
		limits.registrationTimeoutMillis = 1000;
		limits.tickMillis = 50;
		start(null, limits, true);
		TestIrcClient client = connect();
		client.register("alice");
		client.expect("PING irc.freechat");
		client.send("PONG irc.freechat");
		client.expect("PING irc.freechat");
		client.expect("ERROR :Closing link: Ping timeout");
		client.expectClosed();
		TestIrcClient silent = connect();
		silent.expect("ERROR :Closing link: Registration timeout");
	}

	/** Only complete lines count: a client which sends a byte at times is dropped too. */
	@Test public void dropsAClientWhichNeverEndsALine() throws Exception {
		IrcServer.Limits limits = new IrcServer.Limits();
		limits.pingIntervalMillis = 500;
		limits.tickMillis = 50;
		start(null, limits, true);
		final TestIrcClient client = connect();
		client.register("alice");
		Thread trickle = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for(int i = 0; i < 200; i++) {
						client.sendRaw(new byte[] {'a'});
						Thread.sleep(50);
					}
				} catch(IOException e) {
					// Closed by the server.
				} catch(InterruptedException e) {
					// Done.
				}
			}
		});
		trickle.setDaemon(true);
		trickle.start();
		try {
			client.expect("ERROR :Closing link: Ping timeout");
		} finally {
			trickle.interrupt();
		}
	}

	@Test public void closesTheClientsWhenTheServiceStops() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateStop();
		client.expect("ERROR :Closing link: Freechat is stopping");
		client.expectClosed();
	}

	@Test public void dropsASlowClientWithoutBlockingTheService() throws IOException {
		IrcServer.Limits limits = new IrcServer.Limits();
		limits.maxQueuedJobs = 50;
		limits.sendBufferSize = 4096;
		start(null, limits, true);
		TestIrcClient slow = new TestIrcClient(server.getPort(), 4096);
		clients.add(slow);
		slow.register("slow");
		slow.send("JOIN #lobby");
		slow.expect(" 366 slow #lobby ");
		TestIrcClient fast = joined();
		// The slow client reads nothing more. The events go on, each in little time, until the
		// server drops it; then they still go to the other client.
		StringBuilder text = new StringBuilder();
		while(text.length() < 390)
			text.append("flood ");
		long start = System.nanoTime();
		int sent = 0;
		while(server.getConnectionCount() > 1) {
			if(++sent > 100000)
				fail("The slow client was never dropped");
			service.simulateMessage(LOBBY, BOB, text.toString(), false);
			if(sent % 20 == 0)
				fast.sync();
		}
		long millis = (System.nanoTime() - start) / 1000000;
		assertTrue("Took " + millis + " ms", millis < TestIrcClient.TIMEOUT_MILLIS);
		service.simulateMessage(LOBBY, BOB, "still here", false);
		fast.expect("PRIVMSG #lobby :still here");
		slow.expectClosed();
	}

	@Test public void stopClosesEverything() throws Exception {
		start();
		TestIrcClient registered = joined();
		TestIrcClient unregistered = connect();
		unregistered.send("NICK half");
		server.stop();
		registered.expectClosed();
		unregistered.expectClosed();
		assertEquals(0, server.getConnectionCount());
		for(Thread thread : allThreads()) {
			assertFalse(thread.getName(), thread.getName().startsWith("Freechat IRC"));
		}
		try {
			new TestIrcClient(server.getPort()).close();
			fail("Still listening");
		} catch(IOException e) {
			// Expected.
		}
		server.stop(); // Twice does nothing.
	}

	private static List<Thread> allThreads() {
		Thread[] threads = new Thread[Thread.activeCount() + 16];
		int count = Thread.enumerate(threads);
		List<Thread> alive = new ArrayList<Thread>();
		for(int i = 0; i < count; i++) {
			if(threads[i].isAlive())
				alive.add(threads[i]);
		}
		return alive;
	}

	@Test public void listensOnLoopbackByDefault() throws IOException {
		service.addOwnIdentity(OWN, "me", true);
		server = new IrcServer(service, 0, null);
		server.start();
		assertTrue(server.getPort() > 0);
		assertTrue(server.getAddress().isLoopbackAddress());
		TestIrcClient client = connect();
		client.register("alice");
	}

	@Test public void requiresAPasswordBeyondLoopback() throws IOException {
		InetAddress any = InetAddress.getByName("0.0.0.0");
		try {
			new IrcServer(service, any, 0, null);
			fail("No password required");
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		try {
			new IrcServer(service, any, 0, "");
			fail("No password required");
		} catch(IllegalArgumentException e) {
			// Expected.
		}
		new IrcServer(service, any, 0, "secret"); // Not started.
	}

	@Test public void showsAnUpdateWhileTheViewComes() throws IOException {
		start();
		service.join(LOBBY);
		service.delay = true;
		TestIrcClient client = connect();
		client.register("alice");
		waitForCall("getRoomView(lobby)");
		// Another interface writes, then the message fails, while the view comes.
		ChatMessage written = service.sendMessage(LOBBY, "from web", false).join().get(0);
		service.simulateMessageState(written, ChatMessage.State.FAILED,
			ChatMessage.Failure.INSERT_FAILED);
		client.sync();
		service.release();
		client.expect(" 366 alice #lobby ");
		client.expect("PRIVMSG #lobby :from web");
		client.expect("NOTICE #lobby :Not sent");
	}

	/** /cycle sends PART then JOIN at once: the user is in the room after. */
	@Test public void joinsAgainAfterAPart() throws IOException {
		start();
		TestIrcClient client = joined();
		client.sendRaw("PART #lobby\r\nJOIN #lobby\r\n".getBytes(StandardCharsets.UTF_8));
		client.expect(":alice!guest@freechat PART #lobby");
		client.expect(":alice!guest@freechat JOIN #lobby");
		client.expect(" 366 alice #lobby ");
		assertTrue(service.getStatus().join().getJoinedRooms().contains(LOBBY));
	}

	/** A view asked for before a PART and a JOIN is obsolete: the next one is shown. */
	@Test public void dropsTheViewOfAnEarlierJoin() throws IOException {
		start();
		service.delay = true;
		TestIrcClient client = connect();
		client.register("alice");
		client.send("JOIN #lobby");
		waitForCall("getRoomView(lobby)");
		client.send("PART #lobby");
		waitForCall("part(lobby)");
		client.sync();
		service.afterJoin = new Runnable() {
			@Override public void run() {
				service.simulateMemberJoined(LOBBY, BOB, "bob");
			}
		};
		client.send("JOIN #lobby");
		long end = System.currentTimeMillis() + TestIrcClient.TIMEOUT_MILLIS;
		while(service.heldCount() < 2) {
			assertTrue("The second view was not asked for", System.currentTimeMillis() < end);
			Thread.yield();
		}
		service.release();
		List<String> lines = client.readUntil(" 366 alice #lobby ");
		assertTrue(lines.toString(), anyContains(lines, " 353 alice = #lobby :alice bob|BOB1"));
		client.sync();
		assertEquals(1, count(client.received, ":alice!guest@freechat JOIN #lobby"));
	}

	/** With echo-message, nothing is kept to hide the echo: it would hide a later message. */
	@Test public void keepsNothingToHideWithEchoMessage() throws IOException {
		start();
		TestIrcClient client = connect();
		client.send("CAP LS");
		client.send("CAP REQ :echo-message");
		client.send("NICK alice");
		client.send("USER guest 0 * :x");
		client.send("CAP END");
		client.expect(" 376 ");
		client.send("JOIN #lobby");
		client.expect(" 366 alice #lobby ");
		client.send("PRIVMSG #lobby :same");
		client.expect(":alice!guest@freechat PRIVMSG #lobby :same");
		client.send("CAP REQ :-echo-message");
		client.expect(" CAP alice ACK :-echo-message");
		// The same text from another interface is not this client's echo.
		service.sendMessage(LOBBY, "same", false).join();
		client.expect(":alice!guest@freechat PRIVMSG #lobby :same");
	}

	@Test(expected = IllegalStateException.class)
	public void startsOnce() throws IOException {
		start();
		server.start();
	}

	@Test public void sendsFailedStatesAsNotices() throws IOException {
		start();
		TestIrcClient client = joined();
		client.send("PRIVMSG #lobby :maybe");
		waitForCall("sendMessage(lobby, maybe, false)");
		ChatMessage sent = service.getRoomView(LOBBY).join().getMessages().get(0);
		service.simulateMessageState(sent, ChatMessage.State.UNCERTAIN,
			ChatMessage.Failure.INSERT_FAILED);
		client.expect("NOTICE #lobby :Perhaps not sent (the insert failed): maybe");
	}

	/** A long request line is no way around the check, nor is the first message of TLS. */
	@Test public void refusesALongLineAndTlsBeforeRegistration() throws IOException {
		StringBuilder path = new StringBuilder();
		while(path.length() < 600)
			path.append("x");
		String body = "\r\nNICK x\r\nUSER x 0 * :x\r\nJOIN #attacker\r\n";
		assertRefused("POST /" + path + " HTTP/1.1" + body);
		server.stop();
		// A ClientHello, whose session ticket was chosen by the web page.
		assertRefused("\u0016\u0003\u0001\u0002\u0000\u0001\u0000 ticket" + body);
	}

	/** Connects as alice with the capabilities, and joins the lobby. */
	private TestIrcClient joinedWith(String capabilities) throws IOException {
		TestIrcClient client = connect();
		client.send("CAP LS 302");
		client.send("CAP REQ :" + capabilities);
		client.send("NICK alice");
		client.send("USER guest 0 * :x");
		client.send("CAP END");
		client.send("JOIN #lobby");
		client.expect(" 366 alice #lobby ");
		return client;
	}

	@Test public void showsTheTimeOfALateMessage() throws IOException {
		start();
		TestIrcClient client = joinedWith("server-time");
		TestIrcClient without = joined();
		long minute = 60 * 1000;
		long late = (System.currentTimeMillis() / minute - 10) * minute;
		service.setTime(late);
		service.simulateMessage(LOBBY, BOB, "late", false);
		String line = client.expect("PRIVMSG #lobby :late");
		assertEquals("@time=" + java.time.Instant.ofEpochMilli(late).toString().replace("Z",
			".000Z") + " :_|BOB1!member@" + BOB + " PRIVMSG #lobby :late", line);
		line = without.expect("PRIVMSG #lobby :late");
		assertTrue(line, line.startsWith(":_|BOB1!"));
		// A message in time carries none: its time is rounded down to the minute.
		service.setTime(System.currentTimeMillis());
		service.simulateMessage(LOBBY, BOB, "in time", false);
		line = client.expect("PRIVMSG #lobby :in time");
		assertTrue(line, line.startsWith(":_|BOB1!"));
	}

	@Test public void kickOnlyIgnoresTheMember() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMemberJoined(LOBBY, EVIL, "evil");
		client.send("KICK #lobby BOB|bob1,evil|EVL1 :my secret reason");
		client.expect("NOTICE alice :You ignore bob|BOB1 (" + BOB + "): its messages and topics");
		client.expect("NOTICE alice :You ignore evil|EVL1 (" + EVIL + ")");
		service.simulateMessage(LOBBY, BOB, "hidden", false);
		client.send("NAMES #lobby");
		// They are still present: the client is not told that they left.
		client.expect(" 353 alice = #lobby :alice bob|BOB1 evil|EVL1");
		client.sync();
		assertFalse(anyContains(client.received, "hidden"));
		assertFalse(anyContains(client.received, " KICK #lobby "));
		assertEquals(1, countCalls("ignore(" + BOB + ")"));
		assertFalse(anyContains(service.calls, "secret"));
		client.send("KICK #lobby bob|BOB1");
		client.expect("NOTICE alice :You ignore bob|BOB1 (" + BOB + ") already.");
	}

	@Test public void refusesOtherKicks() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMemberLeft(LOBBY, BOB, ChatListener.Departure.LEFT);
		service.simulateMemberJoined(LOBBY, OTHER_OWN, "other");
		client.send("KICK #lobby");
		client.expect(" 461 alice KICK :Not enough parameters");
		client.send("KICK #elsewhere bob|BOB1");
		client.expect(" 442 alice #elsewhere :You're not on that channel");
		client.send("KICK #lobby nobody");
		client.expect(" 401 alice nobody :No such nick/channel");
		client.send("KICK #lobby bob|BOB1");
		client.expect(" 441 alice bob|BOB1 #lobby :They aren't on that channel");
		client.send("KICK #lobby alice");
		client.expect("NOTICE #lobby :You cannot ignore your own identity.");
		client.send("KICK #lobby other|OTH1");
		client.expect("NOTICE alice :You cannot ignore your own identity.");
		client.sync();
		assertFalse(service.calls.toString(), anyContains(service.calls, "ignore("));
	}

	@Test public void bansAreTheIgnoreList() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		service.simulateMemberJoined(LOBBY, EVIL, "evil");
		client.send("MODE #lobby +bb *!member@" + BOB + " evil|EVL1!*@*");
		client.expect("NOTICE alice :You ignore bob|BOB1 (" + BOB + ")");
		client.expect(":alice!guest@freechat MODE #lobby +b *!*@" + BOB);
		client.expect(":alice!guest@freechat MODE #lobby +b *!*@" + EVIL);
		client.send("MODE #lobby +b");
		client.expect(" 367 alice #lobby :*!*@" + BOB);
		client.expect(" 367 alice #lobby :*!*@" + EVIL);
		client.expect(" 368 alice #lobby :End of channel ban list");
		// A client which connects later, and never met the member, can stop ignoring it.
		service.simulateMemberLeft(LOBBY, BOB, ChatListener.Departure.LEFT);
		TestIrcClient later = connect();
		later.register("later");
		later.expect(" 366 later #lobby ");
		later.send("MODE #lobby -b *!*@" + BOB);
		later.expect("NOTICE later :You no longer ignore bob|BOB1");
		later.expect(":later!guest@freechat MODE #lobby -b *!*@" + BOB);
		client.expect("NOTICE alice :You no longer ignore bob|BOB1");
		assertEquals(1, service.getStatus().join().getIgnored().size());
	}

	/** A mask which may match several members, or none, changes nothing. */
	@Test public void refusesWideBans() throws IOException {
		start();
		TestIrcClient client = joined();
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		for(String mask : new String[] {"*!*@*", "*", "*!member@*", "bob*!*@*", "nobody",
				"*!*@" + EVIL, "*!*@BOB1*", "bob|BOB1!*@" + EVIL, "alice"}) {
			client.send("MODE #lobby +b " + mask);
			client.expect("NOTICE #lobby :No ban changed for " + mask + ": ");
		}
		client.send("MODE #lobby +bo bob|BOB1 bob|BOB1");
		client.expect(" 482 alice #lobby :Freechat has no channel operators");
		client.send("MODE #elsewhere +b bob|BOB1");
		client.expect(" 442 alice #elsewhere :You're not on that channel");
		client.sync();
		assertFalse(service.calls.toString(), anyContains(service.calls, "ignore("));
	}

	/** The welcome states every limit of section 7.3 of doc/protocol.md. */
	@Test public void statesTheLimitsInTheWelcome() throws IOException {
		start();
		TestIrcClient client = connect();
		client.register("alice");
		for(String limit : new String[] {"Source tracing", "Switches of identity", "Uptime",
				"Days of activity", "Long observation"})
			assertEquals(limit, 1, count(client.received, " 372 alice :- - " + limit + ": "));
	}

	/**
	 * A session as a usual client plays it, with what such a client gives away by itself: the
	 * service gets the room, the texts and the topic, and nothing else of the client.
	 */
	@Test public void aWholeSessionPublishesNothingOfTheClient() throws IOException {
		start();
		TestIrcClient client = connect();
		client.send("CAP LS 302");
		client.send("NICK leaknick");
		client.send("USER leakuser leakhost leakserver :Leak Realname");
		client.expect(" CAP * LS :echo-message server-time");
		client.send("CAP REQ :echo-message server-time");
		client.expect(" CAP leaknick ACK :echo-message server-time");
		client.send("CAP END");
		client.expect(" 376 leaknick ");
		client.send("MODE leaknick +i");
		client.send("JOIN #lobby");
		client.expect(" 366 leaknick #lobby ");
		client.send("MODE #lobby");
		client.send("WHO #lobby");
		client.expect(" 315 leaknick #lobby ");
		service.simulateMemberJoined(LOBBY, BOB, "bob");
		client.expect(":bob|BOB1!member@" + BOB + " JOIN #lobby");
		client.send("PRIVMSG #lobby :hello");
		client.expect(":leaknick!leakuser@freechat PRIVMSG #lobby :hello");
		client.send("PRIVMSG #lobby :\u0001ACTION waves\u0001");
		client.expect(" PRIVMSG #lobby :\u0001ACTION waves\u0001");
		client.send("TOPIC #lobby :A topic");
		client.expect(" TOPIC #lobby :A topic");
		// What a client answers to a CTCP, or sends for a file: neither is published.
		client.send("PRIVMSG #lobby :\u0001DCC SEND leakfile 2130706433 5000 1\u0001");
		client.expect("NOTICE #lobby :Only CTCP ACTION (/me) is sent to a room");
		client.send("PRIVMSG bob|BOB1 :\u0001DCC CHAT chat 2130706433 5000 leak\u0001");
		client.expect(" 531 leaknick bob|BOB1 ");
		client.send("NOTICE bob|BOB1 :\u0001VERSION leakclient 1.0\u0001");
		client.send("NOTICE #lobby :\u0001TIME leaktime\u0001");
		client.send("AWAY :leakaway");
		client.send("WHOIS bob|BOB1");
		client.expect(" 318 leaknick bob|BOB1 ");
		client.send("PART #lobby :leakreason");
		client.expect(" PART #lobby");
		client.send("QUIT :leakquit");
		client.expect("ERROR :Closing link: Quit");
		client.expectClosed();
		assertEquals(1, countCalls("sendMessage(lobby, hello, false)"));
		assertEquals(1, countCalls("sendMessage(lobby, waves, true)"));
		assertEquals(1, countCalls("setTopic(lobby, A topic)"));
		assertEquals(1, countCalls("part(lobby)"));
		assertFalse(service.calls.toString(), service.calls.toString().toLowerCase()
			.contains("leak"));
		assertFalse(client.received.toString(), anyContains(client.received, "Realname"));
	}
}
