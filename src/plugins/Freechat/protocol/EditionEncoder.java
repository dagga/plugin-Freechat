/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

import static plugins.Freechat.protocol.EditionFields.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes an edition, section 4.1 of doc/protocol.md: lines {@code key=value} in UTF-8, ended by
 * {@code End}, the format of fred's {@link freenet.support.SimpleFieldSet} without Base64 and
 * without multiple values, at most {@link Edition#MAX_BYTES}.
 *
 * The lines are written here rather than by SimpleFieldSet, whose order depends on a HashMap:
 * this keeps the order of the table of section 4.2, as in its example, and the same content
 * always gives the same bytes.
 */
public final class EditionEncoder {

	private EditionEncoder() {}

	/**
	 * Encodes as much of the candidate as fits in {@link Edition#MAX_BYTES}, in the filling
	 * order of section 4.1: the fields which are always there, the topic, the new messages,
	 * the repeated messages, then at most {@link Edition#MAX_SEEN} {@code Seen} entries.
	 *
	 * - The new messages kept are the oldest ones, up to the first which does not fit: a gap
	 *   would make the readers look for an edition which does not exist.
	 * - The repeated messages kept are the most recent ones, down to the first which does not
	 *   fit.
	 * - The {@code Seen} entries kept are the first ones, up to the first which does not fit.
	 *
	 * Each step measures the whole text again, so the size is exact even when an index
	 * {@code <i>} gets one more digit.
	 *
	 * The oldest new message is always kept: section 4.4 guarantees the room for it, so the
	 * new messages never wait forever.
	 *
	 * @throws IllegalArgumentException If a repeated message does not have a lower number than
	 *     every new message.
	 */
	public static EncodedEdition encode(EditionCandidate candidate) {
		List<Message> newMessages = candidate.getNewMessages();
		List<Message> repeatedMessages = candidate.getRepeatedMessages();
		if(!newMessages.isEmpty() && !repeatedMessages.isEmpty()) {
			long lastRepeated = repeatedMessages.get(repeatedMessages.size() - 1).getNumber();
			if(lastRepeated >= newMessages.get(0).getNumber()) {
				throw new IllegalArgumentException("Repeated message " + lastRepeated
					+ " is not older than new message " + newMessages.get(0).getNumber());
			}
		}

		Content content = new Content(candidate);
		byte[] bytes = content.write();
		// The fixed fields and a topic take at most about 330 bytes.
		if(bytes.length > Edition.MAX_BYTES)
			throw new IllegalStateException("Fixed fields and topic too long: " + bytes.length);

		for(Message message : newMessages) {
			content.newMessages.add(message);
			byte[] attempt = content.write();
			if(attempt.length > Edition.MAX_BYTES) {
				content.newMessages.remove(content.newMessages.size() - 1);
				break;
			}
			bytes = attempt;
		}
		// The first new message always fits: even with numbers and times of 19 digits, the
		// fixed fields take at most 94 bytes, the topic 237 and a message 510, since Message
		// refuses a text of more than 400 bytes: 841 in all. A message which did not fit here
		// would never fit and block every later one: fail loudly instead.
		if(content.newMessages.isEmpty() && !newMessages.isEmpty()) {
			throw new IllegalStateException("A new message never fits in an edition: "
				+ newMessages.get(0));
		}

		for(int i = repeatedMessages.size() - 1; i >= 0; i--) {
			content.repeatedMessages.add(0, repeatedMessages.get(i));
			byte[] attempt = content.write();
			if(attempt.length > Edition.MAX_BYTES) {
				content.repeatedMessages.remove(0);
				break;
			}
			bytes = attempt;
		}

		for(String id : candidate.getSeen()) {
			if(content.seen.size() == Edition.MAX_SEEN)
				break;
			content.seen.add(id);
			byte[] attempt = content.write();
			if(attempt.length > Edition.MAX_BYTES) {
				content.seen.remove(content.seen.size() - 1);
				break;
			}
			bytes = attempt;
		}

		Edition edition = new Edition(candidate.getRoom(), candidate.getTime(),
			candidate.getPresence(), candidate.getTopic(), content.messages(), content.seen);
		return new EncodedEdition(bytes, edition, content.newMessages, content.repeatedMessages);
	}

	/**
	 * Encodes the whole edition, which the caller knows to fit, for example to publish again
	 * an edition which was decoded.
	 *
	 * @throws IllegalArgumentException If it is larger than {@link Edition#MAX_BYTES}.
	 */
	public static byte[] encode(Edition edition) {
		Content content = new Content(edition.getRoom(), edition.getTime(),
			edition.getPresence(), edition.getTopic());
		content.newMessages.addAll(edition.getMessages());
		content.seen.addAll(edition.getSeen());
		byte[] bytes = content.write();
		if(bytes.length > Edition.MAX_BYTES)
			throw new IllegalArgumentException("Edition too large: " + bytes.length + " bytes");
		return bytes;
	}

	/** The content being filled, and its text. */
	private static final class Content {

		final RoomName room;
		final long time;
		final Presence presence;
		final Topic topic;
		final List<Message> repeatedMessages = new ArrayList<Message>();
		final List<Message> newMessages = new ArrayList<Message>();
		final List<String> seen = new ArrayList<String>();

		Content(EditionCandidate candidate) {
			this(candidate.getRoom(), candidate.getTime(), candidate.getPresence(),
				candidate.getTopic());
		}

		Content(RoomName room, long time, Presence presence, Topic topic) {
			this.room = room;
			this.time = Edition.roundDownToMinute(time);
			this.presence = presence;
			this.topic = topic;
		}

		/** The messages in increasing numbers: the repeated ones are older than the new ones. */
		List<Message> messages() {
			List<Message> messages = new ArrayList<Message>(repeatedMessages);
			messages.addAll(newMessages);
			return messages;
		}

		/**
		 * The text in the order of the table of section 4.2. No value can contain a line feed
		 * or a carriage return: the room name, the texts and the IDs have been validated.
		 */
		byte[] write() {
			StringBuilder text = new StringBuilder(Edition.MAX_BYTES);
			line(text, VERSION, Integer.toString(Edition.VERSION));
			line(text, ROOM, room.toString());
			line(text, TIME, Long.toString(time));
			line(text, PRESENCE, presence.getValue());
			if(topic != null) {
				line(text, TOPIC, topic.getText());
				line(text, TOPIC_TIME, Long.toString(topic.getTime()));
			}
			for(int j = 0; j < seen.size(); j++)
				line(text, SEEN + '.' + j, seen.get(j));
			List<Message> messages = messages();
			for(int i = 0; i < messages.size(); i++) {
				Message message = messages.get(i);
				String prefix = MESSAGE + '.' + i + '.';
				line(text, prefix + MESSAGE_NUMBER, Long.toString(message.getNumber()));
				line(text, prefix + MESSAGE_TIME, Long.toString(message.getTime()));
				line(text, prefix + MESSAGE_TEXT, message.getText());
				if(message.isAction())
					line(text, prefix + MESSAGE_ACTION, "true");
			}
			text.append(END).append('\n');
			return text.toString().getBytes(StandardCharsets.UTF_8);
		}

		private static void line(StringBuilder text, String key, String value) {
			text.append(key).append('=').append(value).append('\n');
		}
	}
}
