/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import freenet.support.Logger;
import plugins.Freechat.Version;
import plugins.Freechat.chat.ChatException;
import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatOwnIdentity;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.ChatTopic;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.protocol.TextRules;

/**
 * What one IRC client sees and does: its registration, its commands, and the events of the
 * {@link ChatService} turned into IRC. Every method runs on the worker of its
 * {@link IrcConnection}, one at a time, so nothing here is shared with another thread.
 *
 * <h3>Rooms and channels</h3>
 * Each joined room is the channel {@code #room}. Once registered, the client is put in every
 * room the user joined, from any interface: the user stays in the rooms when the client
 * disconnects, since presence is tied to the node, not to the client (doc/protocol.md section
 * 7.1). JOIN and PART join and leave the room for good, for every interface. QUIT and a lost
 * connection leave nothing. Many clients send PART when a channel window is closed: that
 * leaves the room for good. And clients which join their list of channels again when they
 * reconnect join again the rooms left meanwhile from another interface. A JOIN right after a
 * PART, as /cycle sends, joins the room again once it is left.
 *
 * When a channel opens, the client gets the topic (332, 333), the names (353, 366) and the
 * last messages of the room, at most {@link IrcServer.Limits#maxReplay}: if the client asked
 * for the {@code server-time} capability, as PRIVMSGs from their authors with their time;
 * otherwise as NOTICEs from the server which start with the date and time, so that the client
 * does not show old messages as new ones.
 *
 * <h3>Nicknames</h3>
 * The client's own nickname is local: the other members see the nickname of the user's WoT
 * identity, never the IRC one. The user's own messages, and the topics and presence of its
 * view identity ({@link ChatStatus#getViewIdentity()}, the target during a switch), are shown
 * with the client's own nickname, so that the client shows them as its own.
 * The members are shown by their display name made valid, see {@link NickRegistry}, as
 * {@code nick!member@<identity ID>}: the host is the full ID, which IRC ignore masks can use.
 *
 * <h3>Messages</h3>
 * PRIVMSG to a channel writes a message; a CTCP ACTION ({@code /me}) writes an action. No
 * other CTCP is ever published (section 4.4): it is dropped with a NOTICE. NOTICE from the
 * client is ignored and never published: clients send NOTICEs by themselves, for example in
 * answer to a CTCP, and RFC 1459 forbids answering them. Private messages are refused (issue
 * #9). The user's own messages come back from the service: the client which wrote one does not
 * get it twice, unless it asked for {@code echo-message}; the other clients get it. A message
 * whose insert failed or may have failed is shown as a NOTICE from the server.
 *
 * A live message which comes late, {@link IrcServer.Limits#lateMessageMillis} or more after its
 * time, carries that time in a {@code server-time} tag if the client asked for the capability:
 * the messages of a lost edition may come up to 25 min late (section 6). The others carry none:
 * their times are rounded to the minute, and the client's own time of reception is closer.
 *
 * <h3>KICK and bans</h3>
 * Freechat has no operators. KICK, and MODE {@code +b} with the mask of one member, only ignore
 * that member: on this node, in every room, without publishing anything nor changing any trust
 * of the Web of Trust. The member stays in the channel, since it is still present: no KICK is
 * sent back. MODE {@code -b} stops ignoring it, and the ban list of every channel is the list of
 * the members ignored. A mask names a member by its host, the identity ID, or else by its whole
 * nickname; one which may match several members is refused.
 *
 * <h3>Events</h3>
 * At registration the client gets the state of the service, {@link ChatStatus}: its identity,
 * its rooms and the members it ignores. The events which came meanwhile are kept, then those
 * which the state does not include, by their seq, are applied after it. In the same way, the
 * events of a room whose view is coming are kept, then applied after the view if it does not
 * include them. The other events of a room the client is not in are ignored: the view, asked
 * for later, includes them.
 *
 * <h3>Web pages</h3>
 * Any web page which the user's browser shows can send a request to the port: its body could
 * hold IRC lines which write as the user. Before registration, a client whose first line is an
 * HTTP request, or which sends a header line ({@code Name: value}), is dropped at once, and
 * then it may send only {@link IrcServer.Limits#maxLinesBeforeRegistration} lines. A browser
 * always sends the request line and its headers before the body. So is a client which sends a
 * line too long, such as a long request line, or a command with a control character: the first
 * message of TLS, which starts with one, holds data which a web page may choose.
 */
final class IrcSession {

	/** The name of the server, in the prefix of its own lines. */
	static final String SERVER = "irc.freechat";

	/** The host of the client's own prefix: the IRC user name and host are never published. */
	static final String OWN_HOST = "freechat";

	/** The user name of every member in its prefix. */
	static final String MEMBER_USER = "member";

	static final String SERVER_TIME = "server-time";
	static final String ECHO_MESSAGE = "echo-message";

	/** The IRCv3 capabilities which the server offers. */
	private static final Set<String> CAPABILITIES =
		new TreeSet<String>(java.util.Arrays.asList(ECHO_MESSAGE, SERVER_TIME));

	private static final String VERSION = "Freechat-" + Version.MARKETING_VERSION;

	/** The ISUPPORT tokens of RPL_ISUPPORT (005). */
	private static final String[] ISUPPORT = {
		"CHANTYPES=#", "CHANMODES=b,,,n", "NICKLEN=" + IrcNicks.MAX_LENGTH,
		"CHANNELLEN=" + (RoomName.MAX_LENGTH + 1), "TOPICLEN=" + TextRules.MAX_TOPIC_BYTES,
		"CASEMAPPING=ascii", "NETWORK=Freechat", "UTF8ONLY"};

	/** The welcome message, which must state the limits of section 7.3 of doc/protocol.md. */
	private static final String[] MOTD = {
		"Welcome to Freechat, the chat of Hyphanet.",
		"",
		"Each room is a channel #room. A message takes about 20 seconds",
		"to reach the other members: this is a half-minute chat.",
		"Other members see the nickname of your Web of Trust identity,",
		"not your IRC nickname. You stay in your rooms while the node",
		"runs, even when no IRC client is connected.",
		"",
		"PART, which many clients send when a channel window is closed,",
		"leaves the room for good, for every interface. A client which",
		"joins its channels again when it reconnects also joins again",
		"the rooms you left meanwhile from the web interface.",
		"",
		"There are no operators. KICK and ban (MODE +b) only make you",
		"ignore a member, in every room: nobody else is told, and your",
		"trust in it does not change. MODE -b stops ignoring it.",
		"",
		"What Freechat cannot hide:",
		"- Source tracing: an attacker near your node, tracing where",
		"  the inserts come from, can find which node uses an identity.",
		"- Switches of identity: the new identity appears 25 to 30 min",
		"  after the old one fell silent, and two identities of a node",
		"  are never present together. Switch rarely, at a restart.",
		"- Uptime: an identity is only present while its node runs. An",
		"  attacker who sees your node's IP address come and go can",
		"  match it with your presence over time.",
		"- Days of activity: anyone can read on which days (UTC) a",
		"  member was present in a room.",
		"- Long observation: comparing restarts with the moments one",
		"  identity disappears and another appears can link them over",
		"  weeks. Only two different nodes prevent it."};

	/**
	 * The methods of HTTP: a first line which starts with one comes from a web browser or a web
	 * page, never from an IRC client.
	 */
	private static final Set<String> HTTP_METHODS = new TreeSet<String>(java.util.Arrays.asList(
		"GET", "POST", "PUT", "HEAD", "OPTIONS", "DELETE", "PATCH", "CONNECT", "TRACE"));

	static final String NO_IDENTITY = "No identity is active: choose one on the Freechat page of"
		+ " the node's web interface. Until then you cannot join rooms or write.";

	static final String IGNORE_SELF = "You cannot ignore your own identity.";

	/** The most own messages waiting to come back from the service, see {@link #sent}. */
	private static final int MAX_SENT = 256;

	/** The most own messages whose state is followed, see {@link #ownMessages}. */
	private static final int MAX_OWN_MESSAGES = 1000;

	private static final DateTimeFormatter SERVER_TIME_FORMAT =
		DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

	private static final DateTimeFormatter REPLAY_TIME_FORMAT =
		DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

	/** A channel the client is in: a room it got the view of. */
	private static final class Channel {
		final RoomName room;
		final String name;
		/** The IDs of the members present, the user's own identity not included. */
		final Set<String> members = new LinkedHashSet<String>();
		ChatTopic topic;
		RoomView.OwnPresence presence;

		Channel(RoomName room) {
			this.room = room;
			this.name = channelName(room);
		}
	}

	/** A room whose view is coming. */
	private static final class Opening {
		/** Tells this opening from an earlier one of the same room, whose view is obsolete. */
		final long generation;
		/** The events which came meanwhile. */
		final List<Deferred> events = new ArrayList<Deferred>();

		Opening(long generation) {
			this.generation = generation;
		}
	}

	/** An event of a room whose view is coming, with its seq. */
	private static final class Deferred {
		final long seq;
		final Runnable event;

		Deferred(long seq, Runnable event) {
			this.seq = seq;
			this.event = event;
		}
	}

	/** One of the user's messages which this client wrote, until the service gives it back. */
	private static final class Sent {
		final RoomName room;
		final String text;
		final boolean action;

		Sent(RoomName room, String text, boolean action) {
			this.room = room;
			this.text = text;
			this.action = action;
		}
	}

	private final IrcConnection connection;
	private final ChatService service;
	private final IrcServer server;
	private final IrcServer.Limits limits;

	private boolean registered = false;
	/** The lines the client sent before it registered. */
	private int linesBeforeRegistration = 0;
	/** Whether the password check waits, after another client gave a wrong password. */
	private boolean passwordCheckWaits = false;
	private String pass;
	private String nick;
	private String user;
	private boolean capNegotiating = false;
	private final Set<String> capabilities = new TreeSet<String>();
	private NickRegistry nicks;
	private ChatStatus status;

	private final Map<RoomName, Channel> channels = new TreeMap<RoomName, Channel>();
	/**
	 * The rooms whose view was asked for, with the events which came for them meanwhile: those
	 * which the view does not include are applied after it.
	 */
	private final Map<RoomName, Opening> opening = new TreeMap<RoomName, Opening>();
	/** The number of the last {@link Opening}. */
	private long openings = 0;
	/** The rooms which the client asked to leave and which are not left yet. */
	private final Set<RoomName> parting = new TreeSet<RoomName>();
	/** The members the user ignores, or null until the service told. */
	private Set<ChatMember> ignored;
	/**
	 * The events which came before the first state of the service, with their seqs; null once
	 * it came.
	 */
	private List<Deferred> beforeStatus = new ArrayList<Deferred>();
	/** The messages which this client wrote, oldest first, see {@link Sent}. */
	private final ArrayDeque<Sent> sent = new ArrayDeque<Sent>();
	/**
	 * The IDs of the user's own messages which this client was shown and which may still
	 * change state, oldest first: the updates of the others are ignored.
	 */
	private final Set<Long> ownMessages = new LinkedHashSet<Long>();

	IrcSession(IrcConnection connection, IrcServer server, IrcServer.Limits limits) {
		this.connection = connection;
		this.server = server;
		this.service = server.getService();
		this.limits = limits;
	}

	boolean isRegistered() {
		return registered;
	}

	// Output

	private void send(String line) {
		connection.send(line);
	}

	private void send(List<String> lines) {
		for(String line : lines)
			connection.send(line);
	}

	/** The client's nickname as the target of the server's replies, {@code *} before NICK. */
	private String me() {
		if(nicks != null)
			return nicks.getOwnNick();
		return nick != null ? nick : "*";
	}

	private void numeric(String code, String... params) {
		String[] all = new String[params.length + 1];
		all[0] = me();
		System.arraycopy(params, 0, all, 1, params.length);
		send(IrcLine.formatTrailing(SERVER, code, all));
	}

	/** A NOTICE from the server to the client. */
	private void notice(String text) {
		notice(me(), text);
	}

	/** A NOTICE from the server to the client or to one of its channels. */
	private void notice(String target, String text) {
		send(IrcLine.formatText(SERVER, "NOTICE", target, text, false));
	}

	private String ownPrefix() {
		return me() + "!" + user + "@" + OWN_HOST;
	}

	private String prefixOf(ChatMember member) {
		if(isOwnIdentity(member))
			return ownPrefix();
		return nicks.nickOf(member) + "!" + MEMBER_USER + "@" + member.getID();
	}

	private String nickOf(ChatMember member) {
		return isOwnIdentity(member) ? me() : nicks.nickOf(member);
	}

	/** @return Whether the member is the identity the client logs in as, see ownIdentity(). */
	private boolean isOwnIdentity(ChatMember member) {
		ChatMember own = ownIdentity();
		return own != null && own.equals(member);
	}

	/**
	 * @return The identity the client is logged in as and shown with its own nickname: the
	 *     view identity, the target during a switch; null if none was chosen or the status is
	 *     not known yet.
	 */
	private ChatMember ownIdentity() {
		return status != null ? status.getViewIdentity() : null;
	}

	static String channelName(RoomName room) {
		return "#" + room;
	}

	/** Removes any control character from a text of the network, which should have none. */
	private static String clean(String text) {
		return TextRules.sanitize(text);
	}

	// Registration and connection

	/** Handles a line of the client. */
	void handle(IrcLine line) {
		String command = line.getCommand();
		if(!registered && !acceptBeforeRegistration(command))
			return;
		if(command.equals("CAP"))
			cap(line);
		else if(command.equals("PASS"))
			pass(line);
		else if(command.equals("NICK"))
			nick(line);
		else if(command.equals("USER"))
			user(line);
		else if(command.equals("PING")) {
			if(line.get(0) == null)
				numeric("409", "No origin specified");
			else
				send(IrcLine.format(SERVER, "PONG", SERVER, line.get(0)));
		} else if(command.equals("PONG")) {
			// Any line shows that the client is alive.
		} else if(command.equals("QUIT"))
			connection.close("Quit");
		else if(!registered)
			numeric("451", "You have not registered");
		else
			handleRegistered(line);
	}

	/**
	 * Refuses what is not an IRC client before it registers, see the class comment.
	 *
	 * @return False if the connection was closed: nothing more is read from it.
	 */
	private boolean acceptBeforeRegistration(String command) {
		linesBeforeRegistration++;
		String printable = IrcLine.removeControls(command);
		if((linesBeforeRegistration == 1 && HTTP_METHODS.contains(command))
				|| command.endsWith(":") || !printable.equals(command)) {
			Logger.warning(this, "Refused a client of the IRC server which speaks HTTP or TLS,"
				+ " maybe a web page: "
				+ (printable.length() > 20 ? printable.substring(0, 20) : printable));
			connection.closeNow(null);
			return false;
		}
		if(linesBeforeRegistration > limits.maxLinesBeforeRegistration) {
			connection.close("Too many lines before registration");
			return false;
		}
		return true;
	}

	private void handleRegistered(IrcLine line) {
		String command = line.getCommand();
		if(command.equals("JOIN"))
			join(line);
		else if(command.equals("PART"))
			part(line);
		else if(command.equals("PRIVMSG"))
			privmsg(line);
		else if(command.equals("NOTICE")) {
			// Ignored, see the class comment.
		} else if(command.equals("TOPIC"))
			topic(line);
		else if(command.equals("KICK"))
			kick(line);
		else if(command.equals("NAMES"))
			names(line);
		else if(command.equals("LIST"))
			list();
		else if(command.equals("WHO"))
			who(line);
		else if(command.equals("WHOIS"))
			whois(line);
		else if(command.equals("MODE"))
			mode(line);
		else if(command.equals("AWAY")) {
			if(line.get(0) != null && !line.get(0).isEmpty())
				numeric("306", "You have been marked as being away");
			else
				numeric("305", "You are no longer marked as being away");
		} else
			numeric("421", command, "Unknown command");
	}

	/** A line was too long: it was dropped. No IRC client sends one before it registers. */
	void lineTooLong() {
		if(!registered) {
			connection.close("Line too long before registration");
			return;
		}
		numeric("417", "Input line was too long");
	}

	/** Nothing came from the client for a while. */
	void ping() {
		send(IrcLine.format(null, "PING", SERVER));
	}

	private void cap(IrcLine line) {
		String sub = line.get(0) != null ? IrcLine.toUpperCase(line.get(0)) : null;
		if(sub == null) {
			numeric("461", "CAP", "Not enough parameters");
		} else if(sub.equals("LS")) {
			if(!registered)
				capNegotiating = true;
			send(IrcLine.formatTrailing(SERVER, "CAP", me(), "LS", join(CAPABILITIES, " ")));
		} else if(sub.equals("LIST")) {
			send(IrcLine.formatTrailing(SERVER, "CAP", me(), "LIST", join(capabilities, " ")));
		} else if(sub.equals("REQ")) {
			if(!registered)
				capNegotiating = true;
			String requested = line.get(1) != null ? line.get(1).trim() : "";
			boolean known = true;
			for(String capability : requested.split(" +")) {
				String name = capability.startsWith("-") ? capability.substring(1) : capability;
				if(!CAPABILITIES.contains(name))
					known = false;
			}
			if(!known || requested.isEmpty()) {
				send(IrcLine.formatTrailing(SERVER, "CAP", me(), "NAK", requested));
				return;
			}
			for(String capability : requested.split(" +")) {
				if(capability.startsWith("-"))
					capabilities.remove(capability.substring(1));
				else
					capabilities.add(capability);
			}
			send(IrcLine.formatTrailing(SERVER, "CAP", me(), "ACK", requested));
		} else if(sub.equals("END")) {
			capNegotiating = false;
			tryRegister();
		} else
			numeric("410", sub, "Invalid CAP command");
	}

	private void pass(IrcLine line) {
		if(registered)
			numeric("462", "You may not reregister");
		else if(line.get(0) == null)
			numeric("461", "PASS", "Not enough parameters");
		else
			pass = line.get(0);
	}

	private void nick(IrcLine line) {
		String wanted = line.get(0);
		if(wanted == null || wanted.isEmpty()) {
			numeric("431", "No nickname given");
			return;
		}
		if(!IrcNicks.isValid(wanted)) {
			numeric("432", wanted, "Erroneous nickname");
			return;
		}
		if(!registered) {
			nick = wanted;
			tryRegister();
			return;
		}
		if(wanted.equals(nicks.getOwnNick()))
			return;
		String oldPrefix = ownPrefix();
		if(!nicks.setOwnNick(wanted)) {
			numeric("433", wanted, "Nickname is already in use");
			return;
		}
		send(IrcLine.format(oldPrefix, "NICK", wanted));
	}

	private void user(IrcLine line) {
		if(registered) {
			numeric("462", "You may not reregister");
			return;
		}
		if(line.size() < 4) {
			numeric("461", "USER", "Not enough parameters");
			return;
		}
		StringBuilder clean = new StringBuilder();
		for(char c : line.get(0).toCharArray()) {
			if(clean.length() < 10 && ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
					|| (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'))
				clean.append(c);
		}
		user = clean.length() > 0 ? clean.toString() : "user";
		tryRegister();
	}

	private void tryRegister() {
		if(registered || nick == null || user == null || capNegotiating || passwordCheckWaits)
			return;
		if(server.hasPassword()) {
			// After a wrong password, every check waits: guessing takes a second per try.
			long wait = server.passwordDelayMillis();
			if(wait > 0) {
				passwordCheckWaits = true;
				connection.postLater(new Runnable() {
					@Override public void run() {
						passwordCheckWaits = false;
						tryRegister();
					}
				}, wait);
				return;
			}
			if(!server.checkPassword(pass)) {
				server.passwordFailed();
				numeric("464", "Password incorrect");
				connection.close("Bad password");
				return;
			}
		}
		nicks = new NickRegistry(nick);
		registered = true;
		connection.setRegistered();
		numeric("001", "Welcome to Freechat, " + nick);
		numeric("002", "Your host is " + SERVER + ", running version " + VERSION);
		numeric("003", "This server is the Freechat plugin of your Hyphanet node");
		numeric("004", SERVER, VERSION, "i", "bn");
		String[] isupport = new String[ISUPPORT.length + 1];
		System.arraycopy(ISUPPORT, 0, isupport, 0, ISUPPORT.length);
		isupport[ISUPPORT.length] = "are supported by this server";
		numeric("005", isupport);
		numeric("375", "- " + SERVER + " Message of the day -");
		for(String line : MOTD)
			numeric("372", "- " + line);
		numeric("376", "End of /MOTD command.");

		whenDone(service.getStatus(), new Result<ChatStatus>() {
			@Override public void done(ChatStatus result, Throwable failure) {
				if(failure != null)
					connection.close("Freechat is not available: " + describe(failure));
				else
					started(result);
			}
		});
	}

	/**
	 * Shows the state of Freechat which the service gave at registration and puts the client
	 * in the user's rooms, then applies the events which the state does not include.
	 */
	private void started(ChatStatus first) {
		List<Deferred> events = beforeStatus;
		beforeStatus = null;
		statusChanged(first.getEventSeq(), first);
		ignored = first.getIgnored();
		for(RoomName room : first.getJoinedRooms())
			open(room);
		for(Deferred deferred : events) {
			if(deferred.seq > first.getEventSeq())
				deferred.event.run();
		}
	}

	/**
	 * Applies an event of the service, or keeps it until the first state comes, see
	 * {@link #started}.
	 */
	void event(long seq, Runnable event) {
		if(beforeStatus == null)
			event.run();
		else if(beforeStatus.size() >= limits.maxQueuedJobs)
			connection.close("Too many events");
		else
			beforeStatus.add(new Deferred(seq, event));
	}

	// The service's futures

	/** What to do with the result of a future of the service, on the worker. */
	interface Result<T> {
		/** @param failure The cause of the failure, unwrapped, or null. */
		void done(T result, Throwable failure);
	}

	/** Runs the result on the worker once the future completes, whichever thread does it. */
	private <T> void whenDone(CompletableFuture<T> future, final Result<T> result) {
		future.whenComplete((value, failure) -> connection.post(
			() -> result.done(failure == null ? value : null, unwrap(failure))));
	}

	private static Throwable unwrap(Throwable failure) {
		while((failure instanceof CompletionException || failure instanceof ExecutionException)
				&& failure.getCause() != null)
			failure = failure.getCause();
		return failure;
	}

	private static ChatException.Kind kindOf(Throwable failure) {
		return failure instanceof ChatException ? ((ChatException) failure).getKind() : null;
	}

	/** Why the service refused, for the user. */
	static String describe(Throwable failure) {
		ChatException.Kind kind = kindOf(failure);
		if(kind == null) {
			if(failure instanceof IllegalArgumentException && failure.getMessage() != null)
				return clean(failure.getMessage());
			return "internal error";
		}
		switch(kind) {
		case NOT_READY:
			return "Freechat is starting, try again in a moment";
		case NO_ACTIVE_IDENTITY:
			return NO_IDENTITY;
		case SWITCH_PENDING:
			return "an identity switch is pending: you can write once it ends";
		case NO_FREECHAT_CONTEXT:
			return "the identity must first be enabled for Freechat in the web interface";
		case NOT_JOINED:
			return "you are not in this room";
		case UNKNOWN_IDENTITY:
			return "the Web of Trust does not know this identity";
		case WOT_UNAVAILABLE:
			return "the Web of Trust plugin does not answer";
		case STORAGE_FAILURE:
			return "Freechat cannot write its state files: nothing changed";
		case TERMINATED:
			return "Freechat is stopping";
		default:
			return kind.toString();
		}
	}

	// Channels

	/** Parses a channel name, or answers ERR_NOSUCHCHANNEL and returns null. */
	private RoomName parseChannel(String name) {
		if(!name.startsWith("#")) {
			numeric("403", name, "No such channel: Freechat rooms are channels starting with #");
			return null;
		}
		try {
			return RoomName.parse(name);
		} catch(IllegalArgumentException e) {
			numeric("403", name, clean(e.getMessage()));
			return null;
		}
	}

	private void join(IrcLine line) {
		if(line.get(0) == null) {
			numeric("461", "JOIN", "Not enough parameters");
			return;
		}
		if(line.get(0).equals("0")) {
			notice("JOIN 0 is not supported: leave each room with PART.");
			return;
		}
		for(String name : line.get(0).split(",")) {
			if(name.isEmpty())
				continue;
			final RoomName room = parseChannel(name);
			if(room == null)
				continue;
			// A room being left is joined again once it is left: the service runs the calls
			// in order, and so the results.
			if((channels.containsKey(room) || opening.containsKey(room))
					&& !parting.contains(room))
				continue;
			if(status != null)
				join(room, status);
			else {
				whenDone(service.getStatus(), new Result<ChatStatus>() {
					@Override public void done(ChatStatus result, Throwable failure) {
						if(failure != null)
							joinFailed(room, failure);
						else
							join(room, status != null ? status : result);
					}
				});
			}
		}
	}

	/** Joins a room, unless no identity was chosen: it could neither read nor write. */
	private void join(final RoomName room, ChatStatus known) {
		if(known.getViewIdentity() == null) {
			numeric("477", channelName(room), "Cannot join channel: " + NO_IDENTITY);
			return;
		}
		whenDone(service.join(room), new Result<Void>() {
			@Override public void done(Void result, Throwable failure) {
				if(failure == null)
					open(room);
				else
					joinFailed(room, failure);
			}
		});
	}

	private void joinFailed(RoomName room, Throwable failure) {
		if(kindOf(failure) == ChatException.Kind.NO_ACTIVE_IDENTITY)
			numeric("477", channelName(room), "Cannot join channel: " + NO_IDENTITY);
		else if(failure instanceof IllegalArgumentException)
			numeric("403", channelName(room), describe(failure));
		else
			numeric("437", channelName(room), "Cannot join channel now: " + describe(failure));
	}

	private void part(IrcLine line) {
		if(line.get(0) == null) {
			numeric("461", "PART", "Not enough parameters");
			return;
		}
		// The reason is not published: a leaving edition has none.
		for(String name : line.get(0).split(",")) {
			if(name.isEmpty())
				continue;
			final RoomName room = parseChannel(name);
			if(room == null)
				continue;
			if(!channels.containsKey(room) && !opening.containsKey(room)) {
				numeric("442", channelName(room), "You're not on that channel");
				continue;
			}
			parting.add(room);
			whenDone(service.part(room), new Result<Void>() {
				@Override public void done(Void result, Throwable failure) {
					parting.remove(room);
					if(failure == null)
						close(room);
					else
						notice("Cannot leave " + channelName(room) + ": " + describe(failure));
				}
			});
		}
	}

	/** Asks for the view of a joined room, then opens its channel. Does nothing if it is. */
	private void open(final RoomName room) {
		if(channels.containsKey(room) || opening.containsKey(room))
			return;
		final long generation = ++openings;
		opening.put(room, new Opening(generation));
		whenDone(service.getRoomView(room), new Result<RoomView>() {
			@Override public void done(RoomView view, Throwable failure) {
				opened(room, generation, view, failure);
			}
		});
	}

	/**
	 * Keeps an event of a room whose view is coming, to apply it after the view if the view
	 * does not include it.
	 *
	 * @return Whether it was kept: the caller then does nothing more.
	 */
	private boolean deferred(RoomName room, long seq, Runnable event) {
		Opening open = opening.get(room);
		if(open == null)
			return false;
		if(open.events.size() >= limits.maxQueuedJobs)
			connection.close("Too many events");
		else
			open.events.add(new Deferred(seq, event));
		return true;
	}

	private void opened(RoomName room, long generation, RoomView view, Throwable failure) {
		Opening open = opening.get(room);
		if(open == null || open.generation != generation)
			return; // Left meanwhile, and maybe opened again: this view is obsolete.
		opening.remove(room);
		List<Deferred> events = open.events;
		if(failure != null) {
			if(kindOf(failure) != ChatException.Kind.NOT_JOINED)
				notice("Cannot show " + channelName(room) + ": " + describe(failure));
			return;
		}
		Channel channel = new Channel(room);
		channel.topic = view.getTopic();
		channel.presence = view.getOwnPresence();
		for(ChatMember member : view.getMembers()) {
			nicks.nickOf(member);
			channel.members.add(member.getID());
		}
		channels.put(room, channel);
		send(IrcLine.format(ownPrefix(), "JOIN", channel.name));
		if(channel.topic != null && !channel.topic.getText().isEmpty())
			sendTopic(channel);
		sendNames(channel);
		replay(channel, view.getMessages());
		if(channel.presence == RoomView.OwnPresence.WAITING)
			noticeWaiting(channel);
		for(Deferred deferred : events) {
			if(deferred.seq > view.getEventSeq())
				deferred.event.run();
		}
	}

	/** Closes the channel of a room which the user left. */
	private void close(RoomName room) {
		opening.remove(room);
		Channel channel = channels.remove(room);
		if(channel != null)
			send(IrcLine.format(ownPrefix(), "PART", channel.name));
		for(Iterator<Sent> i = sent.iterator(); i.hasNext(); ) {
			if(i.next().room.equals(room))
				i.remove();
		}
	}

	private void sendTopic(Channel channel) {
		numeric("332", channel.name, clean(channel.topic.getText()));
		numeric("333", channel.name, nickOf(channel.topic.getSetBy()),
			Long.toString(channel.topic.getTime() / 1000));
	}

	private void sendNames(Channel channel) {
		String header = IrcLine.format(SERVER, "353", me(), "=", channel.name, "");
		int room = IrcLine.MAX_BYTES - TextRules.utf8Length(header);
		StringBuilder names = new StringBuilder(me());
		for(String id : channel.members) {
			String name = nicks.nickOf(nicks.getMemberByID(id));
			if(names.length() + 1 + name.length() > room) {
				numeric("353", "=", channel.name, names.toString());
				names.setLength(0);
			} else if(names.length() > 0)
				names.append(' ');
			names.append(name);
		}
		numeric("353", "=", channel.name, names.toString());
		numeric("366", channel.name, "End of /NAMES list.");
	}

	private void replay(Channel channel, List<ChatMessage> messages) {
		int start = Math.max(0, messages.size() - limits.maxReplay);
		for(ChatMessage message : messages.subList(start, messages.size())) {
			follow(message);
			String text = clean(message.getText());
			if(capabilities.contains(SERVER_TIME)) {
				sendWithTime(message.getTime(), IrcLine.formatText(
					prefixOf(message.getAuthor()), "PRIVMSG", channel.name, text,
					message.isAction()));
			} else {
				String time = formatTime(message.getTime());
				String author = message.isOwn() ? me() : nickOf(message.getAuthor());
				notice(channel.name, "[" + time + "] "
					+ (message.isAction() ? "* " + author + " " : "<" + author + "> ") + text);
			}
			noticeFailure(message);
		}
	}

	/** Sends the lines of a message with its time, for a client which has server-time. */
	private void sendWithTime(long time, List<String> lines) {
		String tags = "@time=" + IrcLine.escapeTagValue(SERVER_TIME_FORMAT.format(
			Instant.ofEpochMilli(time))) + " ";
		for(String line : lines)
			send(tags + line);
	}

	private void noticeWaiting(Channel channel) {
		notice(channel.name, "You are not present in " + channel.name + " yet: what you write"
			+ " waits for the delay at startup or for the identity switch to end.");
	}

	private void names(IrcLine line) {
		if(line.get(0) == null) {
			for(Channel channel : channels.values())
				sendNames(channel);
			if(channels.isEmpty())
				numeric("366", "*", "End of /NAMES list.");
			return;
		}
		for(String name : line.get(0).split(",")) {
			Channel channel = channelOf(name);
			if(channel != null)
				sendNames(channel);
			else
				numeric("366", name, "End of /NAMES list.");
		}
	}

	/** @return The open channel of that name, or null, without answering anything. */
	private Channel channelOf(String name) {
		if(!name.startsWith("#") || !RoomName.isValid(IrcNicks.fold(name.substring(1))))
			return null;
		return channels.get(RoomName.parse(name));
	}

	private void list() {
		numeric("321", "Channel", "Users  Name");
		for(Channel channel : channels.values()) {
			String topic = channel.topic != null ? clean(channel.topic.getText()) : "";
			numeric("322", channel.name, Integer.toString(channel.members.size() + 1), topic);
		}
		numeric("323", "End of /LIST");
	}

	private void topic(IrcLine line) {
		if(line.get(0) == null) {
			numeric("461", "TOPIC", "Not enough parameters");
			return;
		}
		final RoomName room = parseChannel(line.get(0));
		if(room == null)
			return;
		Channel channel = channels.get(room);
		if(channel == null) {
			numeric("442", channelName(room), "You're not on that channel");
			return;
		}
		if(line.size() < 2) {
			if(channel.topic == null || channel.topic.getText().isEmpty())
				numeric("331", channel.name, "No topic is set");
			else
				sendTopic(channel);
			return;
		}
		// The service removes the control characters and cuts the text.
		whenDone(service.setTopic(room, line.get(1)), new Result<Void>() {
			@Override public void done(Void result, Throwable failure) {
				if(failure != null) {
					notice("Cannot set the topic of " + channelName(room) + ": "
						+ describe(failure));
				}
			}
		});
	}

	// Messages

	private void privmsg(IrcLine line) {
		if(line.get(0) == null || line.get(0).isEmpty()) {
			numeric("411", "No recipient given (PRIVMSG)");
			return;
		}
		if(line.get(1) == null) {
			numeric("412", "No text to send");
			return;
		}
		for(String target : line.get(0).split(",")) {
			if(target.isEmpty())
				continue;
			if(target.startsWith("#"))
				privmsgChannel(target, line.get(1));
			else if(nicks.isOwnNick(target) || nicks.getMember(target) != null) {
				numeric("531", target, "Private messages are not supported yet: write in a"
					+ " room");
			} else
				numeric("401", target, "No such nick/channel");
		}
	}

	private void privmsgChannel(String target, String text) {
		final RoomName room = parseChannel(target);
		if(room == null)
			return;
		if(!channels.containsKey(room)) {
			numeric("404", channelName(room), "Cannot send to channel: you are not in it");
			return;
		}
		final boolean action = TextRules.isCtcpAction(text);
		if(text.startsWith("\u0001") && !action) {
			notice(channelName(room), "Only CTCP ACTION (/me) is sent to a room: the CTCP was"
				+ " dropped.");
			return;
		}
		// The CTCP ACTION is decoded here: the service gets the text alone, sanitized and cut
		// as it will publish it, so that it comes back the same, see takeSent().
		List<String> parts = TextRules.toMessageTexts(text);
		if(parts.isEmpty() || (parts.size() == 1 && parts.get(0).isEmpty() && !action)) {
			numeric("412", "No text to send");
			return;
		}
		StringBuilder whole = new StringBuilder();
		// With echo-message the client gets all of its messages back: nothing to remember.
		final boolean echo = capabilities.contains(ECHO_MESSAGE);
		final List<Sent> parted = new ArrayList<Sent>(parts.size());
		for(String part : parts) {
			whole.append(part);
			if(!echo) {
				Sent s = new Sent(room, part, action);
				parted.add(s);
				sent.addLast(s);
			}
		}
		while(sent.size() > MAX_SENT)
			sent.removeFirst();
		whenDone(service.sendMessage(room, whole.toString(), action),
				new Result<List<ChatMessage>>() {
			@Override public void done(List<ChatMessage> result, Throwable failure) {
				if(failure == null)
					return;
				// Only this call's: the others may still come back. By identity, since another
				// call may have written the same text.
				for(Sent s : parted) {
					for(Iterator<Sent> i = sent.iterator(); i.hasNext(); ) {
						if(i.next() == s) {
							i.remove();
							break;
						}
					}
				}
				if(kindOf(failure) == ChatException.Kind.SWITCH_PENDING && status != null
						&& status.isSwitching()) {
					numeric("404", channelName(room), "Not sent: an identity switch is pending"
						+ " until about " + formatTime(status.getSwitchTime())
						+ ": you can read, but not write, until then");
				} else
					numeric("404", channelName(room), "Not sent: " + describe(failure));
			}
		});
	}

	/**
	 * @return Whether this client wrote the message: it is then forgotten, so that the
	 *     client does not get it twice.
	 */
	private boolean takeSent(ChatMessage message) {
		for(Iterator<Sent> i = sent.iterator(); i.hasNext(); ) {
			Sent s = i.next();
			if(s.room.equals(message.getRoom()) && s.action == message.isAction()
					&& s.text.equals(message.getText())) {
				i.remove();
				return true;
			}
		}
		return false;
	}

	/** Shows that one of the user's messages failed, or may have. */
	private void noticeFailure(ChatMessage message) {
		String what;
		if(message.getState() == ChatMessage.State.FAILED)
			what = "Not sent";
		else if(message.getState() == ChatMessage.State.UNCERTAIN)
			what = "Perhaps not sent";
		else
			return;
		String text = clean(message.getText());
		if(text.length() > 50)
			text = text.substring(0, 50) + "...";
		Channel channel = channels.get(message.getRoom());
		notice(channel != null ? channel.name : me(), what + " (" + describe(message.getFailure())
			+ "): " + text);
	}

	static String describe(ChatMessage.Failure failure) {
		if(failure == null)
			return "no reason given";
		switch(failure) {
		case INSERT_FAILED:
			return "the insert failed";
		case IDENTITY_SWITCHED:
			return "you switched to another identity first";
		case ROOM_LEFT:
			return "you left the room first";
		default:
			return failure.toString();
		}
	}

	// Queries

	private void who(IrcLine line) {
		String mask = line.get(0) != null ? line.get(0) : "*";
		if(mask.startsWith("#")) {
			Channel channel = channelOf(mask);
			if(channel != null) {
				whoReply(channel.name, null);
				for(String id : channel.members)
					whoReply(channel.name, nicks.getMemberByID(id));
			}
		} else if(nicks.isOwnNick(mask))
			whoReply("*", null);
		else if(nicks.getMember(mask) != null)
			whoReply("*", nicks.getMember(mask));
		numeric("315", mask, "End of /WHO list.");
	}

	/** @param member The member, or null for the client itself. */
	private void whoReply(String channel, ChatMember member) {
		if(member == null)
			numeric("352", channel, user, OWN_HOST, SERVER, me(), "H", "0 " + ownRealName());
		else {
			numeric("352", channel, MEMBER_USER, member.getID(), SERVER, nicks.nickOf(member),
				"H", "0 " + realName(member));
		}
	}

	private String ownRealName() {
		ChatMember own = ownIdentity();
		return own != null ? realName(own) : "No identity";
	}

	private static String realName(ChatMember member) {
		return member.getNickname() != null ? clean(member.getNickname()) : "?";
	}

	private void whois(IrcLine line) {
		String targets = line.size() > 0 ? line.get(line.size() - 1) : null;
		if(targets == null || targets.isEmpty()) {
			numeric("431", "No nickname given");
			return;
		}
		for(String target : targets.split(",")) {
			if(nicks.isOwnNick(target)) {
				numeric("311", me(), user, OWN_HOST, "*", ownRealName());
				ChatMember own = ownIdentity();
				numeric("320", me(), own != null
					? "is your identity " + clean(own.getDisplayName()) + ", " + own.getID()
					: "has no identity yet");
			} else {
				ChatMember member = nicks.getMember(target);
				if(member == null) {
					numeric("401", target, "No such nick/channel");
					numeric("318", target, "End of /WHOIS list.");
					continue;
				}
				String name = nicks.nickOf(member);
				numeric("311", name, MEMBER_USER, member.getID(), "*", realName(member));
				StringBuilder in = new StringBuilder();
				for(Channel channel : channels.values()) {
					if(channel.members.contains(member.getID()))
						in.append(in.length() > 0 ? " " : "").append(channel.name);
				}
				if(in.length() > 0)
					numeric("319", name, in.toString());
				numeric("320", name, "is the WoT identity " + member.getID());
				target = name;
			}
			numeric("312", nicks.isOwnNick(target) ? me() : target, SERVER, "Freechat");
			numeric("318", nicks.isOwnNick(target) ? me() : target, "End of /WHOIS list.");
		}
	}

	private void mode(IrcLine line) {
		String target = line.get(0);
		if(target == null) {
			numeric("461", "MODE", "Not enough parameters");
			return;
		}
		if(target.startsWith("#")) {
			RoomName room = parseChannel(target);
			if(room == null)
				return;
			channelMode(room, line);
		} else if(nicks.isOwnNick(target)) {
			if(line.size() == 1)
				numeric("221", "+");
			// Setting a user mode is accepted and does nothing.
		} else
			numeric("502", "Cannot change mode for other users");
	}

	/** The modes of a channel: only the bans can change, see the class comment. */
	private void channelMode(RoomName room, IrcLine line) {
		String name = channelName(room);
		String modes = line.get(1);
		if(modes == null || modes.isEmpty()) {
			numeric("324", name, "+n");
			return;
		}
		for(char mode : modes.toCharArray()) {
			if("+-b".indexOf(mode) < 0) {
				numeric("482", name, "Freechat has no channel operators");
				return;
			}
		}
		boolean add = true;
		int next = 2;
		for(char mode : modes.toCharArray()) {
			if(mode != 'b') {
				add = mode == '+';
				continue;
			}
			String mask = line.get(next++);
			if(mask == null) {
				sendBans(name);
				return;
			}
			if(!channels.containsKey(room)) {
				numeric("442", name, "You're not on that channel");
				return;
			}
			ChatMember member = memberOfMask(mask);
			if(member == null) {
				notice(name, "No ban changed for " + clean(mask) + ": give the nickname of one"
					+ " member, or *!*@ and its identity ID.");
			} else
				setIgnored(member, add, room);
		}
	}

	/** The ban list of any channel: the members ignored, in every room. */
	private void sendBans(String channel) {
		if(ignored != null) {
			for(ChatMember member : ignored)
				numeric("367", channel, banMask(member));
		}
		numeric("368", channel, "End of channel ban list");
	}

	private static String banMask(ChatMember member) {
		return "*!*@" + member.getID();
	}

	/**
	 * @return The only member which a ban mask names, among those which the client met and
	 *     those ignored: by its host if it gives one, which clients may start with {@code *} or
	 *     {@code *.}, else by its nickname. Null if there is none, or if the mask is wider.
	 */
	private ChatMember memberOfMask(String mask) {
		int at = mask.lastIndexOf('@');
		String host = mask.substring(at + 1);
		if(host.startsWith("*"))
			host = host.substring(1);
		if(host.startsWith("."))
			host = host.substring(1);
		ChatMember member = nicks.getMemberByID(host);
		if(member == null && ignored != null) {
			for(ChatMember candidate : ignored) {
				if(candidate.getID().equals(host))
					member = candidate;
			}
		}
		if(member != null || (at >= 0 && !host.isEmpty()))
			return member;
		String nick = at >= 0 ? mask.substring(0, at) : mask;
		int user = nick.indexOf('!');
		return nicks.getMember(user >= 0 ? nick.substring(0, user) : nick);
	}

	/** KICK only ignores the members, see the class comment. The reason is dropped. */
	private void kick(IrcLine line) {
		if(line.size() < 2) {
			numeric("461", "KICK", "Not enough parameters");
			return;
		}
		RoomName room = parseChannel(line.get(0));
		if(room == null)
			return;
		Channel channel = channels.get(room);
		if(channel == null) {
			numeric("442", channelName(room), "You're not on that channel");
			return;
		}
		for(String target : line.get(1).split(",")) {
			if(target.isEmpty())
				continue;
			ChatMember member = nicks.getMember(target);
			if(nicks.isOwnNick(target))
				notice(channel.name, IGNORE_SELF);
			else if(member == null)
				numeric("401", target, "No such nick/channel");
			else if(!channel.members.contains(member.getID()))
				numeric("441", target, channel.name, "They aren't on that channel");
			else
				setIgnored(member, true, null);
		}
	}

	/**
	 * Ignores a member, unless it is one of the user's own identities, or stops ignoring it. The
	 * event of the service then tells the user, see {@link #ignoreListChanged}.
	 *
	 * @param banned The room whose ban list changes, to confirm it to the client, or null.
	 */
	private void setIgnored(final ChatMember member, final boolean ignore,
			final RoomName banned) {
		if(!ignore) {
			changeIgnored(member, false, banned);
			return;
		}
		if(isOwnIdentity(member)) {
			notice(IGNORE_SELF);
			return;
		}
		whenDone(service.getOwnIdentities(), new Result<List<ChatOwnIdentity>>() {
			@Override public void done(List<ChatOwnIdentity> result, Throwable failure) {
				// Without the Web of Trust, only the identity in use is known as the user's.
				if(failure == null) {
					for(ChatOwnIdentity own : result) {
						if(own.getMember().equals(member)) {
							notice(IGNORE_SELF);
							return;
						}
					}
				}
				changeIgnored(member, true, banned);
			}
		});
	}

	private void changeIgnored(final ChatMember member, final boolean ignore,
			final RoomName banned) {
		if(ignored != null && ignored.contains(member) == ignore) {
			// No event will come: nothing changes.
			notice("You " + (ignore ? "ignore " + displayOf(member) + " already."
				: "do not ignore " + displayOf(member) + "."));
		}
		whenDone(ignore ? service.ignore(member.getID()) : service.unignore(member.getID()),
				new Result<Void>() {
			@Override public void done(Void result, Throwable failure) {
				if(failure != null) {
					notice("Cannot " + (ignore ? "ignore " : "stop ignoring ")
						+ displayOf(member) + ": " + describe(failure));
				} else if(banned != null && channels.containsKey(banned)) {
					send(IrcLine.format(ownPrefix(), "MODE", channelName(banned),
						ignore ? "+b" : "-b", banMask(member)));
				}
			}
		});
	}

	// The events of the service, each with its seq

	void memberJoined(final long seq, final RoomName room, final ChatMember member) {
		if(deferred(room, seq, () -> memberJoined(seq, room, member)))
			return;
		Channel channel = channels.get(room);
		if(channel == null || isOwnIdentity(member) || !channel.members.add(member.getID()))
			return;
		send(IrcLine.format(prefixOf(member), "JOIN", channel.name));
	}

	void memberLeft(final long seq, final RoomName room, final ChatMember member,
			final ChatListener.Departure departure) {
		if(deferred(room, seq, () -> memberLeft(seq, room, member, departure)))
			return;
		Channel channel = channels.get(room);
		if(channel == null || !channel.members.remove(member.getID()))
			return;
		// A PART, not a QUIT: the member may still be in other rooms.
		String reason;
		switch(departure) {
		case TIMED_OUT:
			reason = "Timed out: nothing read from it in this room for 25 min";
			break;
		case NOT_ACCEPTED:
			reason = "No longer accepted by your Web of Trust";
			break;
		default:
			reason = "Left";
		}
		send(IrcLine.formatTrailing(prefixOf(member), "PART", channel.name, reason));
	}

	/** For all rooms, like a NICK: the rooms whose view is coming get the new name with it. */
	void memberRenamed(long seq, ChatMember previous, ChatMember member) {
		if(nicks.getMemberByID(member.getID()) == null || isOwnIdentity(member)) {
			// Never shown yet, or shown with the client's own nickname, which stays.
			nicks.rename(member);
			return;
		}
		String oldPrefix = prefixOf(member);
		String oldNick = nicks.nickOf(member);
		String newNick = nicks.rename(member);
		if(oldNick.equals(newNick))
			return;
		for(Channel channel : channels.values()) {
			if(channel.members.contains(member.getID())) {
				send(IrcLine.format(oldPrefix, "NICK", newNick));
				return;
			}
		}
	}

	void messageAdded(final long seq, final ChatMessage message) {
		if(deferred(message.getRoom(), seq, () -> messageAdded(seq, message)))
			return;
		Channel channel = channels.get(message.getRoom());
		if(channel == null)
			return;
		follow(message);
		if(message.isOwn() && !capabilities.contains(ECHO_MESSAGE) && takeSent(message))
			return;
		String prefix = message.isOwn() ? ownPrefix() : prefixOf(message.getAuthor());
		List<String> lines = IrcLine.formatText(prefix, "PRIVMSG", channel.name,
			clean(message.getText()), message.isAction());
		if(capabilities.contains(SERVER_TIME) && System.currentTimeMillis() - message.getTime()
				>= limits.lateMessageMillis)
			sendWithTime(message.getTime(), lines);
		else
			send(lines);
	}

	/**
	 * Also after the room was left: the outcome of the last messages is still told. An update
	 * of a message which this client was not shown is ignored.
	 */
	void messageUpdated(final long seq, final ChatMessage message) {
		// The view of an opening room may include the message: wait for it, so that it is
		// followed first.
		if(deferred(message.getRoom(), seq, () -> messageUpdated(seq, message)))
			return;
		if(message.getState() == ChatMessage.State.QUEUED || !ownMessages.remove(message.getID()))
			return;
		noticeFailure(message);
	}

	/** Follows the state of one of the user's messages which is shown, until it is final. */
	private void follow(ChatMessage message) {
		if(message.getState() != ChatMessage.State.QUEUED)
			return;
		ownMessages.add(message.getID());
		if(ownMessages.size() > MAX_OWN_MESSAGES) {
			Iterator<Long> oldest = ownMessages.iterator();
			oldest.next();
			oldest.remove();
		}
	}

	void topicChanged(final long seq, final RoomName room, final ChatTopic topic) {
		if(deferred(room, seq, () -> topicChanged(seq, room, topic)))
			return;
		Channel channel = channels.get(room);
		if(channel == null)
			return;
		ChatTopic previous = channel.topic;
		channel.topic = topic;
		if(topic == null) {
			if(previous != null && !previous.getText().isEmpty())
				send(IrcLine.formatTrailing(SERVER, "TOPIC", channel.name, ""));
		} else if(!topic.equals(previous)) { // Else only the member who set it was renamed.
			send(IrcLine.formatTrailing(prefixOf(topic.getSetBy()), "TOPIC", channel.name,
				clean(topic.getText())));
		}
	}

	void roomJoined(long seq, RoomName room) {
		open(room);
	}

	void roomLeft(long seq, RoomName room) {
		close(room);
	}

	void ownPresenceChanged(final long seq, final RoomName room,
			final RoomView.OwnPresence presence) {
		if(deferred(room, seq, () -> ownPresenceChanged(seq, room, presence)))
			return;
		Channel channel = channels.get(room);
		if(channel == null || channel.presence == presence)
			return;
		RoomView.OwnPresence previous = channel.presence;
		channel.presence = presence;
		if(presence == RoomView.OwnPresence.WAITING)
			noticeWaiting(channel);
		else if(presence == RoomView.OwnPresence.PRESENT
				&& previous == RoomView.OwnPresence.WAITING)
			notice(channel.name, "You are now present in " + channel.name + ".");
	}

	void statusChanged(long seq, ChatStatus newStatus) {
		ChatStatus previous = status;
		status = newStatus;
		ChatMember own = newStatus.getViewIdentity();
		ChatMember previousOwn = previous != null ? previous.getViewIdentity() : null;
		if(previous == null || !sameID(own, previousOwn)) {
			if(own == null)
				notice(NO_IDENTITY);
			else {
				notice("You chat as " + clean(own.getDisplayName()) + ", the WoT identity "
					+ own.getID() + ". The other members see this name, not your IRC"
					+ " nickname.");
			}
		}
		if(newStatus.isSwitching() && (previous == null || !previous.isSwitching()
				|| previous.getSwitchTime() != newStatus.getSwitchTime())) {
			notice("Identity switch from " + clean(newStatus.getPreviousIdentity()
				.getDisplayName()) + ": you can read, but not write, until about "
				+ formatTime(newStatus.getSwitchTime()) + ".");
		} else if(!newStatus.isSwitching() && previous != null && previous.isSwitching())
			notice("The identity switch is over: you can write again.");
		for(ChatStatus.Problem problem : newStatus.getProblems()) {
			if(previous == null || !previous.getProblems().contains(problem))
				notice("Problem: " + describe(problem));
		}
		if(previous != null) {
			for(ChatStatus.Problem problem : previous.getProblems()) {
				if(!newStatus.getProblems().contains(problem))
					notice("Solved: " + describe(problem));
			}
		}
	}

	/**
	 * IRC cannot hide what a client already shows: the user is told instead. The members
	 * stay in the channels, since they are still present.
	 */
	void ignoreListChanged(long seq, Set<ChatMember> newIgnored) {
		Set<ChatMember> previous = ignored;
		ignored = newIgnored;
		if(previous == null)
			return;
		for(ChatMember member : newIgnored) {
			if(!previous.contains(member)) {
				notice("You ignore " + displayOf(member) + ": its messages and topics are no"
					+ " longer shown, in any room. Only your node knows.");
			}
		}
		for(ChatMember member : previous) {
			if(!newIgnored.contains(member))
				notice("You no longer ignore " + displayOf(member) + ".");
		}
	}

	/** The IRC nickname of a member, with the full ID: for a member the client may not see. */
	private String displayOf(ChatMember member) {
		return nicks.nickOf(member) + " (" + member.getID() + ")";
	}

	private String formatTime(long millis) {
		return REPLAY_TIME_FORMAT.format(Instant.ofEpochMilli(millis));
	}

	private static boolean sameID(ChatMember a, ChatMember b) {
		return a == null ? b == null : a.equals(b);
	}

	static String describe(ChatStatus.Problem problem) {
		switch(problem) {
		case WOT_UNAVAILABLE:
			return "the Web of Trust plugin does not answer: is it loaded?";
		case IDENTITY_UNKNOWN:
			return "the Web of Trust does not know your identity any more.";
		case NETWORK_UNREACHABLE:
			return "requests to the network keep failing.";
		default:
			return problem.toString();
		}
	}

	private static String join(Set<String> words, String separator) {
		StringBuilder result = new StringBuilder();
		for(String word : words)
			result.append(result.length() > 0 ? separator : "").append(word);
		return result.toString();
	}
}
