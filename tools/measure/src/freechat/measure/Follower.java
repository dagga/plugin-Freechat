/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import freenet.keys.FreenetURI;
import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.InvalidEditionException;
import plugins.Freechat.protocol.Message;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.RoomKeys;

/**
 * The reader's view of one member, as {@code RoomReader} follows a present member: one request at a
 * time, of the next edition, then at once of the one after it if it was found, else after the
 * delay of the room. Without what does not matter here: arrivals, expiry, lookups, topics.
 */
final class Follower {

	/** What the members of a room share. */
	static final class Room {
		private long lastMessage = Long.MIN_VALUE;
		private final List<Follower> followers;

		Room(List<Follower> followers) {
			this.followers = followers;
		}
	}

	private final String name;
	private final FreenetURI requestURI;
	private final RoomName roomName;
	private final Room room;
	private final Settings settings;
	private final EngineExecutor executor;
	private final Transport transport;
	private final Recorder recorder;
	private final Random random;

	private long nextEdition = 0;
	private long highestMessage = -1;
	private final TreeSet<Long> missing = new TreeSet<Long>();

	/** When the last new edition came, and whether the one after the awaited one was requested
	 *  since. */
	private long lastEditionTime;
	private boolean probed = false;

	/** The editions which were skipped, read back newest first in a round if a message is missing.
	 *  As in the plugin, each one is requested once only. */
	private final TreeSet<Long> skipped = new TreeSet<Long>();

	private Cancellable timer;
	private long timerDue;
	/** The next look in the datastore, or null. */
	private Cancellable localTimer;
	/** Of its own, so that the local checks do not change the other delays of a seed. */
	private final Random localRandom;
	private boolean localRunning = false;
	private boolean stopped = false;

	Follower(String name, FreenetURI requestURI, RoomName roomName, Room room, Settings settings,
			EngineExecutor executor, Transport transport, Recorder recorder, Random random) {
		this.name = name;
		this.requestURI = requestURI;
		this.roomName = roomName;
		this.room = room;
		this.settings = settings;
		this.executor = executor;
		this.transport = transport;
		this.recorder = recorder;
		this.random = random;
		localRandom = settings.random("local " + name, 0);
	}

	void start() {
		lastEditionTime = now();
		schedule(Settings.between(random, 0, settings.maxActivePoll));
	}

	void stop() {
		stopped = true;
		if(timer != null)
			timer.cancel();
		if(localTimer != null)
			localTimer.cancel();
	}

	private boolean isRoomActive() {
		return room.lastMessage != Long.MIN_VALUE
			&& now() - room.lastMessage < settings.activeWindow;
	}

	private void schedule(long delay) {
		if(stopped)
			return;
		if(timer != null)
			timer.cancel();
		timerDue = now() + delay;
		timer = executor.schedule(new Runnable() {
			@Override public void run() {
				timer = null;
				continueReading();
			}
		}, delay);
		scheduleLocalCheck();
	}

	/** As the plugin: looks for the awaited edition in the datastore until the next round. */
	private void scheduleLocalCheck() {
		if(localTimer != null)
			localTimer.cancel();
		localTimer = null;
		if(stopped || !settings.localChecks || localRunning || timer == null)
			return;
		long delay =
			Settings.between(localRandom, settings.minLocalCheck, settings.maxLocalCheck);
		if(now() + delay >= timerDue)
			return;
		localTimer = executor.schedule(new Runnable() {
			@Override public void run() {
				localTimer = null;
				checkLocally();
			}
		}, delay);
	}

	private void checkLocally() {
		if(stopped || localRunning || timer == null)
			return;
		lookLocally(nextEdition, nextEdition);
	}

	/**
	 * Looks for an edition: the awaited one, then the one after it if the rounds request it too.
	 * Without these requests it would be useless: ULPR only brings what was requested.
	 */
	private void lookLocally(final long edition, final long awaited) {
		localRunning = true;
		String uri = RoomKeys.editionRequestURI(requestURI, roomName.toString(), edition)
			.toString();
		final long start = now();
		transport.fetch(uri, Transport.FetchKind.LOCAL_EDITION, new Transport.Callback() {
			@Override public void onDone(Transport.Outcome outcome) {
				localRunning = false;
				if(stopped)
					return;
				recorder.localCheckEnded(name, edition, start, now(), outcome.code);
				if(timer == null)
					return; // A round runs: it requests this edition.
				if(awaited != nextEdition)
					scheduleLocalCheck();
				else if(outcome.isSuccess()) {
					// The next round stays where it was, and requests the edition after this one.
					advanceTo(edition);
					read(edition, outcome.data);
					checkLocally();
				} else if(settings.lookAhead && edition == awaited)
					lookLocally(edition + 1, awaited);
				else
					scheduleLocalCheck();
			}
		});
	}

	private void scheduleNextRound() {
		schedule(isRoomActive()
			? Settings.between(random, settings.minActivePoll, settings.maxActivePoll)
			: Settings.between(random, settings.minIdlePoll, settings.maxIdlePoll));
	}

	/** A message made the room active: the rounds of all its members become faster at once. */
	private void onRoomActive() {
		if(timer == null)
			return;
		long delay = Settings.between(random, settings.minActivePoll, settings.maxActivePoll);
		if(now() + delay < timerDue)
			schedule(delay);
	}

	private void fetch(final long edition, final String kind) {
		if(stopped || !recorder.mayRequest())
			return;
		String uri = RoomKeys.editionRequestURI(requestURI, roomName.toString(), edition)
			.toString();
		final long start = now();
		recorder.requestStarted(name, start);
		transport.fetch(uri, Transport.FetchKind.EDITION, new Transport.Callback() {
			@Override public void onDone(Transport.Outcome outcome) {
				if(stopped)
					return;
				recorder.requestEnded(name, edition, kind, start, now(), outcome.code);
				if(kind.equals("gap"))
					onGapFetched(edition, outcome);
				else if(outcome.isSuccess())
					onFound(edition, outcome.data);
				else
					onNotFound(kind, outcome);
			}
		});
	}

	private void onNotFound(String kind, Transport.Outcome outcome) {
		boolean absent = outcome.code == Transport.Outcome.GET_DATA_NOT_FOUND
			|| outcome.code == Transport.Outcome.GET_RECENTLY_FAILED;
		boolean probe = kind.equals("next") && absent && (settings.lookAhead
			|| (!probed && now() - lastEditionTime >= settings.silenceProbe));
		if(probe) {
			probed = true;
			fetch(nextEdition + 1, "probe");
		} else
			scheduleNextRound();
	}

	private void onFound(long edition, byte[] data) {
		advanceTo(edition);
		read(edition, data);
		continueReading();
	}

	/** This edition was found: the one after it is awaited now. */
	private void advanceTo(long edition) {
		lastEditionTime = now();
		probed = false;
		for(long n = nextEdition; n < edition; n++)
			skipped.add(n);
		nextEdition = edition + 1;
	}

	private void onGapFetched(long edition, Transport.Outcome outcome) {
		if(outcome.isSuccess())
			read(edition, outcome.data);
		continueReading();
	}

	/** Reads back the editions skipped while messages are missing, then goes forward. */
	private void continueReading() {
		if(!missing.isEmpty() && !skipped.isEmpty())
			fetch(skipped.pollLast(), "gap");
		else {
			skipped.clear();
			fetch(nextEdition, "next");
		}
	}

	private void read(long number, byte[] data) {
		Edition edition;
		try {
			edition = EditionDecoder.decode(data, roomName, now() / 1000);
		} catch(InvalidEditionException e) {
			// Impossible with keys which only this program knows.
			throw new IllegalStateException("Edition " + number + " of " + name, e);
		}
		boolean isNew = false;
		for(Message message : edition.getMessages()) {
			long n = message.getNumber();
			if(n > highestMessage) {
				for(long m = highestMessage + 1; m < n; m++)
					missing.add(m);
				highestMessage = n;
			} else if(!missing.remove(n))
				continue;
			isNew = true;
			recorder.received(name, n, number, now());
		}
		if(isNew) {
			boolean wasActive = isRoomActive();
			room.lastMessage = now();
			if(!wasActive)
				for(Follower follower : room.followers)
					follower.onRoomActive();
		}
	}

	private long now() {
		return executor.currentTimeMillis();
	}
}
