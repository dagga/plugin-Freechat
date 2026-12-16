/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatOwnIdentity;
import plugins.Freechat.chat.ChatService;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.ChatTopic;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.ui.CommandLine;

/**
 * What the forms of the rooms do: the input line of a room, joining and leaving. Every POST
 * comes here: it checks the form password, calls the {@link ChatService}, and tells the user
 * the outcome in the log of the room, or in the status window, as an IRC client does. Then it
 * sends the browser to the page to show, so that reloading it does not post again.
 *
 * Only an explicit request of the user leaves a room: the /part command or a Leave button.
 * What happened is told where the user lands: in the room whose input line asked, or in the
 * status window of the room list once the room shown is left.
 */
final class Actions {

	/** The field which says what a form does. */
	static final String ACTION = "action";
	/** The input line of a room, in the field {@link #LINE}. */
	static final String SAY = "say";
	/** Join the room of the field {@link WebInterface#ROOM}. */
	static final String JOIN = "join";
	/** Leave the room of the field {@link WebInterface#ROOM}. */
	static final String PART = "part";
	/** Choose the identity of the field {@link #IDENTITY}: use it, or switch to it. */
	static final String USE = "use";
	/** Add the Freechat context to the identity of the field {@link #IDENTITY}. */
	static final String ENABLE = "enable";
	/** Ignore the member which the field {@link #TARGET} names. */
	static final String IGNORE = "ignore";
	/** Stop ignoring the member of the field {@link #IDENTITY}. */
	static final String UNIGNORE = "unignore";
	/** The field of an identity ID. */
	static final String IDENTITY = "identity";
	/** The field of a member as the user names it. */
	static final String TARGET = "target";
	/** The field which confirms a switch of identity, "1" if checked. */
	static final String CONFIRM = "confirm";
	/**
	 * The field of the "Go back" buttons, "1": the choice goes back to the identity of before a
	 * switch, which may be over since the page was shown.
	 */
	static final String BACK = "back";
	/** The field of the input line. */
	static final String LINE = "line";
	/** The field which keeps the automatic reload of the room page, "1" if on. */
	static final String AUTO = "auto";
	/**
	 * The most characters of the input line: a long line is sent as several messages, and four
	 * bytes a character still fit in {@link Form#MAX_LENGTH}.
	 */
	static final int MAX_LINE_CHARS = Form.MAX_LENGTH / 4 - 96;

	/** The keys of the lines of {@code /help}, in order. */
	static final String[] HELP = { "Help.Intro", "Help.Join", "Help.Part", "Help.Me",
		"Help.Topic", "Help.Ignore", "Help.Unignore", "Help.Slash", "Help.Help" };

	private final ChatService service;
	private final EventLog log;
	private final String formPassword;

	Actions(ChatService service, EventLog log, String formPassword) {
		this.service = service;
		this.log = log;
		this.formPassword = formPassword;
	}

	/** Handles a POST of any form of Freechat. */
	Reply post(Form form) {
		if(!isFormPassword(form.get(WebInterface.FORM_PASSWORD)))
			return Reply.forbidden();
		String action = form.get(ACTION);
		switch(action) {
			case USE:
				use(form.get(IDENTITY), "1".equals(form.get(CONFIRM)),
					"1".equals(form.get(BACK)));
				return Reply.seeOther(WebInterface.IDENTITY_PATH);
			case ENABLE:
				enable(form.get(IDENTITY));
				return Reply.seeOther(WebInterface.IDENTITY_PATH);
			case IGNORE:
				return ignoreFromList(form.get(TARGET));
			case UNIGNORE:
				unignoreFromList(form.get(IDENTITY));
				return Reply.seeOther(WebInterface.IGNORED_PATH);
			default:
				break;
		}
		boolean auto = "1".equals(form.get(AUTO));
		RoomName room;
		try {
			room = RoomName.parse(form.get(WebInterface.ROOM));
		} catch(IllegalArgumentException e) {
			// Only the join form has a room typed by the user; the others have a hidden field.
			if(JOIN.equals(action))
				log.addError(null, Text.get("Error.RoomName", "reason", e.getMessage()));
			return Reply.seeOther(WebInterface.PATH);
		}
		switch(action) {
			case SAY:
				return say(room, form.get(LINE), auto);
			case JOIN:
				return join(null, room, auto);
			case PART:
				return part(null, room, status(), auto);
			default:
				return Reply.seeOther(WebInterface.PATH);
		}
	}

	/**
	 * Checks the form password of a POST, for the pages which handle their own forms too.
	 * Compares in constant time, so that the time of the answer tells nothing of it.
	 */
	boolean isFormPassword(String received) {
		if(received == null || received.isEmpty() || formPassword == null)
			return false;
		return MessageDigest.isEqual(received.getBytes(StandardCharsets.UTF_8),
			formPassword.getBytes(StandardCharsets.UTF_8));
	}

	/** @return Where to go after a form of a room: back to it. */
	static String roomLocation(RoomName room, boolean auto) {
		return Html.roomPath(room) + (auto ? "&" + AUTO + "=1" : "");
	}

	/** @return The status, or null if it cannot be read now. */
	private ChatStatus status() {
		try {
			return Calls.await(service.getStatus());
		} catch(Calls.Failure e) {
			return null;
		}
	}

	/** Carries out the input line of a room. */
	private Reply say(RoomName room, String line, boolean auto) {
		CommandLine command = CommandLine.parse(line);
		if(command.getKind() == CommandLine.Kind.NONE)
			return Reply.seeOther(roomLocation(room, auto));
		ChatStatus status = status();
		if(status != null && !status.getJoinedRooms().contains(room)) {
			// A page of a room left meanwhile: the room has no log any more.
			log.addError(null, Text.get("Error.NotInRoom", "room", Html.channel(room)));
			return Reply.seeOther(WebInterface.PATH);
		}
		switch(command.getKind()) {
			case NONE:
				break;
			case MESSAGE:
			case ACTION:
				send(room, command);
				break;
			case JOIN:
				return join(room, command.getRoom(), auto);
			case PART:
				return part(room, command.getRoom() != null ? command.getRoom() : room, status,
					auto);
			case SHOW_TOPIC:
				showTopic(room);
				break;
			case TOPIC:
				try {
					Calls.await(service.setTopic(room, withoutCtcp(command.getText())));
				} catch(Calls.Failure e) {
					log.addError(room, e.getMessage());
				}
				break;
			case IGNORE:
				ignore(room, command.getText(), status);
				break;
			case UNIGNORE:
				unignore(room, command.getText());
				break;
			case HELP:
				for(String key : HELP)
					log.addInfo(room, Text.get(key));
				break;
			case ERROR:
				log.addError(room, error(command));
				break;
		}
		return Reply.seeOther(roomLocation(room, auto));
	}

	/**
	 * The service refuses the CTCP delimiter, which the web page never means: it is removed,
	 * like the other control characters which the service removes itself.
	 */
	static String withoutCtcp(String text) {
		return text.replace("\u0001", "");
	}

	private void send(RoomName room, CommandLine command) {
		String text = withoutCtcp(command.getText());
		boolean action = command.getKind() == CommandLine.Kind.ACTION;
		if(text.isEmpty() && !action)
			return;
		try {
			Calls.await(service.sendMessage(room, text, action));
		} catch(Calls.Failure e) {
			log.addError(room, e.getMessage());
		}
	}

	/**
	 * Joins a room and shows it.
	 *
	 * @param from The room whose input line asked, null for the room list: where a failure is
	 *     told.
	 */
	private Reply join(RoomName from, RoomName room, boolean auto) {
		try {
			Calls.await(service.join(room));
			return Reply.seeOther(roomLocation(room, auto));
		} catch(Calls.Failure e) {
			log.addError(from, Text.get("Error.Join", "room", Html.channel(room),
				"reason", e.getMessage()));
			return Reply.seeOther(from != null ? roomLocation(from, auto) : WebInterface.PATH);
		}
	}

	/**
	 * Leaves a room, on the explicit request of the user, and says so where the user lands.
	 *
	 * @param from The room whose input line asked, null for the room list.
	 * @param status The status, null if unknown: a room not joined is refused, since leaving it
	 *     does nothing.
	 */
	private Reply part(RoomName from, RoomName room, ChatStatus status, boolean auto) {
		Reply back = Reply.seeOther(from != null ? roomLocation(from, auto) : WebInterface.PATH);
		if(status != null && !status.getJoinedRooms().contains(room)) {
			log.addError(from, Text.get("Room.NotJoined", "room", Html.channel(room)));
			return back;
		}
		try {
			Calls.await(service.part(room));
		} catch(Calls.Failure e) {
			log.addError(from, Text.get("Error.Part", "room", Html.channel(room),
				"reason", e.getMessage()));
			return back;
		}
		String left = Text.get("Info.Left", "room", Html.channel(room));
		if(room.equals(from)) {
			// The room shown is gone: the room list shows what happened.
			log.addInfo(null, left);
			return Reply.seeOther(WebInterface.PATH);
		}
		log.addInfo(from, left);
		return back;
	}

	/** Tells the topic of the room, IRC /topic without text. */
	private void showTopic(RoomName room) {
		try {
			ChatTopic topic = Calls.await(service.getRoomView(room)).getTopic();
			if(topic == null || topic.getText().isEmpty()) {
				log.addInfo(room, Text.get("Info.NoTopic", "room", Html.channel(room)));
			} else {
				log.addInfo(room, Text.get("Info.Topic", "room", Html.channel(room),
					"topic", topic.getText(), "member", Html.name(topic.getSetBy()),
					"time", Html.format("yyyy-MM-dd HH:mm", topic.getTime())));
			}
		} catch(Calls.Failure e) {
			log.addError(room, e.getMessage());
		}
	}

	/** @return Whether the member is one of the user's own identities, not only the one used. */
	private boolean isOwn(ChatMember member, ChatStatus status) {
		if(status != null && member.equals(status.getViewIdentity()))
			return true;
		try {
			for(ChatOwnIdentity own : Calls.await(service.getOwnIdentities())) {
				if(own.getMember().equals(member))
					return true;
			}
			return false;
		} catch(Calls.Failure e) {
			// Without the Web of Trust, only the identity used is known as one's own.
			return false;
		}
	}

	private void ignore(RoomName room, String target, ChatStatus status) {
		try {
			List<ChatMember> candidates = new ArrayList<ChatMember>();
			addCandidates(candidates, Calls.await(service.getRoomView(room)));
			ChatMember member = match(room, target, candidates);
			if(member != null)
				ignore(room, member, status);
		} catch(Calls.Failure e) {
			log.addError(room, e.getMessage());
		}
	}

	/** The members a user may mean in a room: those present, and the authors of messages. */
	private static void addCandidates(List<ChatMember> candidates, RoomView view) {
		candidates.addAll(view.getMembers());
		for(ChatMessage message : view.getMessages()) {
			if(!message.isOwn())
				candidates.add(message.getAuthor());
		}
	}

	/**
	 * Ignores a member, unless it is one of the user's own identities, and tells it in the log
	 * of the room, or the status window for null.
	 *
	 * @param status The status, or null if unknown.
	 */
	private void ignore(RoomName room, ChatMember member, ChatStatus status)
			throws Calls.Failure {
		if(isOwn(member, status)) {
			log.addError(room, Text.get("Error.IgnoreSelf"));
			return;
		}
		Calls.await(service.ignore(member.getID()));
		// The page of the ignored members has no input line for /unignore.
		log.addInfo(room, Text.get(room != null ? "Info.Ignored" : "Info.IgnoredFromList",
			"member", Html.name(member)));
	}

	/**
	 * @return The members whom the user may mean on the page of the ignored members: those
	 *     present in the joined rooms, and the authors of their messages.
	 */
	List<ChatMember> candidates(ChatStatus status) {
		List<ChatMember> candidates = new ArrayList<ChatMember>();
		for(RoomName room : status.getJoinedRooms()) {
			try {
				addCandidates(candidates, Calls.await(service.getRoomView(room)));
			} catch(Calls.Failure e) {
				// Left meanwhile: its members are not candidates.
			}
		}
		return candidates;
	}

	/**
	 * The form of the page of the ignored members: a member of any joined room, or an ID. It
	 * ignores at once only the member named exactly, by its name as shown or its whole ID. A
	 * nickname or the start of an ID may name somebody else than the user thinks: the page then
	 * shows the members which match, each with a button which gives its whole ID.
	 */
	private Reply ignoreFromList(String target) {
		Reply back = Reply.seeOther(WebInterface.IGNORED_PATH);
		target = target.trim();
		if(target.isEmpty())
			return back;
		try {
			ChatStatus status = Calls.await(service.getStatus());
			List<ChatMember> found = MemberMatcher.find(target, candidates(status));
			if(found.isEmpty()) {
				log.addError(null, Text.get("Error.NoMember", "target", target));
			} else if(found.size() == 1 && MemberMatcher.isExact(target, found.get(0))) {
				ignore(null, found.get(0), status);
			} else {
				return Reply.seeOther(IgnoredPage.matchesLocation(target));
			}
		} catch(Calls.Failure e) {
			log.addError(null, e.getMessage());
		}
		return back;
	}

	private void unignoreFromList(String id) {
		try {
			ChatMember member = Calls.await(service.getMember(id));
			Calls.await(service.unignore(id));
			log.addInfo(null, Text.get("Info.Unignored", "member", Html.name(member)));
		} catch(Calls.Failure e) {
			log.addError(null, e.getMessage());
		}
	}

	/**
	 * Chooses the identity with which the user chats. A switch from another identity needs the
	 * confirmation of the user, who was told what it implies: going back to the previous
	 * identity during a switch cancels it, and needs none.
	 */
	private void use(String id, boolean confirmed, boolean back) {
		try {
			ChatStatus status = Calls.await(service.getStatus());
			ChatMember member = Calls.await(service.getMember(id));
			if(member.equals(status.getViewIdentity())) {
				log.addInfo(null, Text.get("Info.AlreadyInUse", "member", Html.name(member)));
				return;
			}
			if(back && isSwitch(status, id)) {
				// A page shown during a switch which ended since: going back would be a new
				// switch, which needs its own confirmation.
				log.addError(null, Text.get("Error.SwitchOver", "member", Html.name(member)));
				return;
			}
			if(isSwitch(status, id) && !confirmed) {
				log.addError(null, Text.get("Error.ConfirmSwitch"));
				return;
			}
			ChatStatus after = Calls.await(service.setActiveIdentity(id));
			if(after.isSwitching()) {
				log.addInfo(null, Text.get("Info.Switching", "member", Html.name(member),
					"time", Html.format("HH:mm", after.getSwitchTime())));
			} else {
				log.addInfo(null, Text.get("Info.InUse", "member", Html.name(member)));
			}
		} catch(Calls.Failure e) {
			log.addError(null, e.getMessage());
		}
	}

	/**
	 * @return Whether choosing the identity starts a switch, as far as the status tells: if
	 *     an identity is in use, unless the choice goes back to the previous one.
	 */
	static boolean isSwitch(ChatStatus status, String id) {
		if(status.getViewIdentity() == null)
			return false;
		return !(status.isSwitching() && status.getPreviousIdentity().getID().equals(id));
	}

	private void enable(String id) {
		try {
			Calls.await(service.addFreechatContext(id));
			ChatMember member = Calls.await(service.getMember(id));
			log.addInfo(null, Text.get("Info.Enabled", "member", Html.name(member)));
		} catch(Calls.Failure e) {
			log.addError(null, e.getMessage());
		}
	}

	private void unignore(RoomName room, String target) {
		try {
			ChatMember member = match(room, target,
				Calls.await(service.getStatus()).getIgnored());
			if(member == null)
				return;
			Calls.await(service.unignore(member.getID()));
			log.addInfo(room, Text.get("Info.Unignored", "member", Html.name(member)));
		} catch(Calls.Failure e) {
			log.addError(room, e.getMessage());
		}
	}

	/** @return The only member which the target names, or null after telling the user why. */
	private ChatMember match(RoomName room, String target, Collection<ChatMember> candidates) {
		List<ChatMember> found = MemberMatcher.find(target, candidates);
		if(found.size() == 1)
			return found.get(0);
		if(found.isEmpty()) {
			log.addError(room, Text.get("Error.NoMember", "target", target));
		} else {
			StringBuilder names = new StringBuilder();
			for(ChatMember member : found)
				names.append(names.length() > 0 ? ", " : "").append(Html.name(member));
			log.addError(room, Text.get("Error.SeveralMembers", "target", target,
				"members", names.toString()));
		}
		return null;
	}

	/** @return What to tell the user of a line which is not valid. */
	static String error(CommandLine command) {
		String name = "/" + command.getCommand();
		switch(command.getError()) {
			case UNKNOWN_COMMAND:
				return Text.get("Error.UnknownCommand", "command", command.getText());
			case NOT_SUPPORTED:
				return Text.get("Error.NotSupported", "command", command.getText());
			case MISSING_ARGUMENT:
				return Text.get("Error.MissingArgument", "command", name);
			case TOO_MANY_ARGUMENTS:
				return Text.get("Error.TooManyArguments", "command", name);
			case NO_LEAVING_MESSAGE:
				return Text.get("Error.NoLeavingMessage");
			default:
				return Text.get("Error.RoomName", "reason", command.getText());
		}
	}
}
