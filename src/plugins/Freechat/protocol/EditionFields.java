/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.protocol;

/** The keys of an edition, section 4.2 of doc/protocol.md, shared by the encoder and the
 *  decoder. */
final class EditionFields {

	static final String VERSION = "Version";
	static final String ROOM = "Room";
	static final String TIME = "Time";
	static final String PRESENCE = "Presence";
	static final String TOPIC = "Topic";
	static final String TOPIC_TIME = "TopicTime";
	/** Prefix of {@code Seen.<j>}. */
	static final String SEEN = "Seen";
	/** Prefix of {@code Message.<i>.*}. */
	static final String MESSAGE = "Message";
	static final String MESSAGE_NUMBER = "Number";
	static final String MESSAGE_TIME = "Time";
	static final String MESSAGE_TEXT = "Text";
	static final String MESSAGE_ACTION = "Action";

	/** The last line of an edition, the end marker of fred's SimpleFieldSet. */
	static final String END = "End";

	private EditionFields() {}
}
