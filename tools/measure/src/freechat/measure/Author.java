/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import freenet.keys.FreenetURI;
import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.protocol.EditionCandidate;
import plugins.Freechat.protocol.EditionEncoder;
import plugins.Freechat.protocol.EncodedEdition;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.Presence;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.RoomKeys;

/**
 * A simulated member which publishes, as {@code Publisher} does: editions of the real format, 2 to
 * 8 s after a message, a follow-up, and presence editions. It keeps nothing on the disk, and has
 * neither a topic nor {@code Seen} entries: the block inserted has the same size without them.
 */
final class Author {

	/** Like the store of the plugin: section 4.3 of doc/protocol.md. */
	private static final int REPEATED_MESSAGES = 2;

	private static final long NEVER = Long.MAX_VALUE;

	private final String name;
	private final FreenetURI insertURI;
	private final RoomName room;
	private final Settings settings;
	private final EngineExecutor executor;
	private final Transport transport;
	private final Recorder recorder;
	private final Random random;

	private final List<Message> queue = new ArrayList<Message>();
	private final List<Message> published = new ArrayList<Message>();
	private long nextNumber = 0;
	private long nextEdition = 0;

	/** The inserts which did not succeed yet, including those which wait for a retry. */
	private int unfinished = 0;

	// As the plugin, when its inserts overlap with the fixes: see isLimited().

	/** An edition whose insert failed. */
	private static final class Attempt {
		final byte[] bytes;
		final String kind;
		final List<Message> newMessages;

		Attempt(byte[] bytes, String kind, List<Message> newMessages) {
			this.bytes = bytes;
			this.kind = kind;
			this.newMessages = newMessages;
		}
	}

	/** The editions to insert again, one at a time, the earliest one first. */
	private final TreeMap<Long, Attempt> failed = new TreeMap<Long, Attempt>();
	/** The failures in a row. The inserts which were in flight together fail for the same reason:
	 *  they count once, and only the first one delays the next insert. */
	private int failures = 0;
	private long insertsStarted = 0;
	/** {@link #insertsStarted} at the last failure which counted. */
	private long startedAtFailure = 0;
	/** No insert before this time, after a failure. */
	private long notBefore = 0;
	/** Whether an edition was inserted: until then, the next one waits. */
	private boolean present = false;

	private long messagesDue = NEVER;
	private long followUpDue = NEVER;
	private long presenceDue = NEVER;
	private Cancellable timer;
	private boolean stopped = false;

	Author(String name, FreenetURI insertURI, RoomName room, Settings settings,
			EngineExecutor executor, Transport transport, Recorder recorder, Random random) {
		this.name = name;
		this.insertURI = insertURI;
		this.room = room;
		this.settings = settings;
		this.executor = executor;
		this.transport = transport;
		this.recorder = recorder;
		this.random = random;
	}

	/** Publishes the first edition, at once as for a member who joins. */
	void join() {
		if(stopped)
			return;
		presenceDue = now();
		reschedule();
	}

	/** Sends a message of the size of the settings. It says nothing but its number. */
	void send() {
		if(stopped)
			return;
		long number = nextNumber++;
		StringBuilder text = new StringBuilder("Measurement message " + number + " ");
		while(text.length() < settings.textBytes)
			text.append((char)('a' + text.length() % 26));
		text.setLength(settings.textBytes);
		queue.add(new Message(number, now() / 1000, text.toString(), false));
		recorder.sent(name, number, now());
		if(messagesDue == NEVER)
			messagesDue = now() + Settings.between(random, settings.minInsertDelay,
				settings.maxInsertDelay);
		reschedule();
	}

	void stop() {
		stopped = true;
		if(timer != null)
			timer.cancel();
	}

	/** Whether every message was inserted, with success. */
	boolean isIdle() {
		return queue.isEmpty() && unfinished == 0 && followUpDue == NEVER;
	}

	/** Whether the overlap follows the rules of {@code Publisher}, rather than none. */
	private boolean isLimited() {
		return settings.overlap && settings.fixes;
	}

	/** When the next edition is due, or NEVER. */
	private long dueTime() {
		if(!isLimited())
			return unfinished > 0 && !settings.overlap ? NEVER
				: Math.min(messagesDue, Math.min(followUpDue, presenceDue));
		int inFlight = unfinished - failed.size();
		boolean mayOverlap = present && failures == 0 && inFlight < settings.maxInsertsInFlight;
		if(inFlight > 0 && !mayOverlap)
			return NEVER;
		long due = !failed.isEmpty() ? now() : messagesDue != NEVER ? messagesDue
			: Math.min(followUpDue, inFlight == 0 ? presenceDue : NEVER);
		return Math.max(due, notBefore);
	}

	private void reschedule() {
		if(timer != null)
			timer.cancel();
		timer = null;
		if(stopped)
			return;
		long due = dueTime();
		if(due == NEVER)
			return;
		timer = executor.schedule(new Runnable() {
			@Override public void run() {
				timer = null;
				if(failed.isEmpty()) {
					publish();
					return;
				}
				long edition = failed.firstKey();
				Attempt attempt = failed.remove(edition);
				insertLimited(edition, attempt);
			}
		}, Math.max(0, due - now()));
	}

	private void publish() {
		String kind = !queue.isEmpty() ? "message" : followUpDue <= now() ? "follow-up"
			: "presence";
		EncodedEdition encoded = EditionEncoder.encode(
			new EditionCandidate(room, now() / 1000, Presence.HERE)
				.setNewMessages(queue)
				.setRepeatedMessages(published));
		List<Message> included = encoded.getNewMessages();
		queue.subList(0, included.size()).clear();
		published.addAll(included);
		while(published.size() > REPEATED_MESSAGES)
			published.remove(0);
		messagesDue = queue.isEmpty() ? NEVER : now();
		followUpDue = NEVER;
		presenceDue = NEVER;
		unfinished++;
		if(isLimited()) {
			insertLimited(nextEdition++, new Attempt(encoded.getBytes(), kind, included));
			return;
		}
		boolean hasMessages = !included.isEmpty();
		if(settings.overlap)
			planNext(hasMessages);
		insert(nextEdition++, encoded.getBytes(), kind, included, hasMessages, 0);
		reschedule();
	}

	/** Inserts an edition as {@code Publisher} does, see {@link Settings#fixes}. */
	private void insertLimited(final long edition, final Attempt attempt) {
		if(stopped || !recorder.mayInsert())
			return;
		final long start = now();
		final long order = ++insertsStarted;
		if(edition == nextEdition - 1)
			followUpDue = attempt.newMessages.isEmpty() ? NEVER : start + Settings.between(random,
				settings.minFollowUpDelay, settings.maxFollowUpDelay);
		recorder.insertStarted(name, edition, attempt.kind, attempt.newMessages, start,
			attempt.bytes.length);
		String uri = RoomKeys.editionInsertURI(insertURI, room.toString(), edition).toString();
		transport.insert(uri, attempt.bytes, new Transport.Callback() {
			@Override public void onDone(Transport.Outcome outcome) {
				if(stopped)
					return;
				recorder.insertEnded(name, edition, attempt.kind, start, now(), outcome.code);
				if(outcome.isSuccess() || outcome.code == Transport.Outcome.PUT_COLLISION) {
					unfinished--;
					present = true;
					if(failed.isEmpty()) {
						failures = 0;
						notBefore = 0;
					}
					presenceDue = now() + Settings.between(random, settings.minPresenceInterval,
						settings.maxPresenceInterval);
				} else {
					failed.put(edition, attempt);
					if(failures == 0 || order > startedAtFailure) {
						notBefore = now() + retryDelay(failures++);
						startedAtFailure = insertsStarted;
					}
				}
				reschedule();
			}
		});
		reschedule();
	}

	private long retryDelay(int failures) {
		long delay = Math.min(settings.maxRetryDelay,
			settings.firstRetryDelay << Math.min(failures, 20));
		return Settings.between(random, delay * 4 / 5, delay * 6 / 5);
	}

	/** Plans the follow-up and the presence edition after an edition. */
	private void planNext(boolean hasMessages) {
		followUpDue = !hasMessages ? NEVER : now() + Settings.between(random,
			settings.minFollowUpDelay, settings.maxFollowUpDelay);
		presenceDue = now() + Settings.between(random, settings.minPresenceInterval,
			settings.maxPresenceInterval);
	}

	/** Inserts an edition, and tries again the same bytes at the same number if it fails. */
	private void insert(final long edition, final byte[] bytes, final String kind,
			final List<Message> newMessages, final boolean hasMessages, final int failures) {
		if(stopped || !recorder.mayInsert())
			return;
		String uri = RoomKeys.editionInsertURI(insertURI, room.toString(), edition).toString();
		final long start = now();
		recorder.insertStarted(name, edition, kind, newMessages, start, bytes.length);
		transport.insert(uri, bytes, new Transport.Callback() {
			@Override public void onDone(Transport.Outcome outcome) {
				if(stopped)
					return;
				recorder.insertEnded(name, edition, kind, start, now(), outcome.code);
				// A collision with a random key: an attempt before this one reached the network.
				if(outcome.isSuccess() || outcome.code == Transport.Outcome.PUT_COLLISION) {
					unfinished--;
					if(!settings.overlap)
						planNext(hasMessages);
					reschedule();
					return;
				}
				executor.schedule(new Runnable() {
					@Override public void run() {
						insert(edition, bytes, kind, newMessages, hasMessages, failures + 1);
					}
				}, retryDelay(failures));
			}
		});
	}

	private long now() {
		return executor.currentTimeMillis();
	}
}
