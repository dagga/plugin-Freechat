/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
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
 * The reader's view of one member, as {@code RoomReader} follows a present member, one request at a
 * time. A round requests the awaited edition, and the one after it at once if it was found. If it
 * was not, the round requests the edition after it, which may have overtaken it, then the editions
 * skipped so which may hold a missing message. The next round comes after the delay of the room.
 * Without what does not matter here: arrivals, expiry, lookups, topics.
 */
final class Follower {

	/** What the members of a room share. */
	static final class Room {
		private long lastMessage = Long.MIN_VALUE;
		/** Whether the room became active without making the rounds faster yet. */
		private boolean speedUpDue = false;
		private final List<Follower> followers;

		Room(List<Follower> followers) {
			this.followers = followers;
		}
	}

	/** An edition skipped since a later one was found first, as in {@code ReaderMember}. */
	private static final class Skipped {
		final long giveUpTime;
		/** Its new messages have numbers between these two, exclusive: the highest one read before
		 *  it was skipped, and the lowest one of an edition after it. */
		final long above;
		long below = Long.MAX_VALUE;

		Skipped(long giveUpTime, long above) {
			this.giveUpTime = giveUpTime;
			this.above = above;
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

	/** The editions which were skipped. They are read back newest first: at the end of every round
	 *  if they may hold a missing message or, without {@link Settings#fixes}, at the start of a
	 *  round if any message is missing, and once only. */
	private final TreeMap<Long, Skipped> skipped = new TreeMap<Long, Skipped>();
	/** The skipped editions from this one on were requested in this round. */
	private long skippedDone = Long.MAX_VALUE;

	/** The edition which a request is fetching, or -1. */
	private long requested = -1;
	/** The rounds in a row which ended with a failure, rather than with nothing new. */
	private int failedRounds = 0;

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
		skippedDone = Long.MAX_VALUE;
		timerDue = now() + delay;
		timer = executor.schedule(new Runnable() {
			@Override public void run() {
				timer = null;
				if(settings.fixes)
					fetch(nextEdition, "next");
				else
					continueReading();
			}
		}, delay);
		scheduleLocalCheck();
	}

	/**
	 * Plans the next look in the datastore. With {@link Settings#fixes}, the looks go on for as long
	 * as the run, else until the next round.
	 */
	private void scheduleLocalCheck() {
		if(settings.fixes) {
			if(localTimer != null)
				return;
		} else if(localTimer != null) {
			localTimer.cancel();
			localTimer = null;
		}
		if(stopped || !settings.localChecks || localRunning || !mayLookLocally())
			return;
		long delay =
			Settings.between(localRandom, settings.minLocalCheck, settings.maxLocalCheck);
		if(!settings.fixes && now() + delay >= timerDue)
			return;
		localTimer = executor.schedule(new Runnable() {
			@Override public void run() {
				localTimer = null;
				checkLocally();
			}
		}, delay);
	}

	private boolean mayLookLocally() {
		return settings.fixes || timer != null;
	}

	/**
	 * Looks for the awaited edition, then for the one after it if the rounds request it too:
	 * without these requests it would be useless, since ULPR only brings what was requested. Then
	 * for the skipped ones which may hold a missing message. A request which runs finds its own
	 * edition as soon as it arrives.
	 */
	private void checkLocally() {
		if(stopped || localRunning || !mayLookLocally())
			return;
		if(localTimer != null) {
			localTimer.cancel();
			localTimer = null;
		}
		List<Long> editions = new ArrayList<Long>();
		editions.add(nextEdition);
		if(settings.lookAhead)
			editions.add(nextEdition + 1);
		if(settings.fixes)
			editions.addAll(wantedSkipped());
		lookLocally(editions);
	}

	private void lookLocally(final List<Long> editions) {
		while(!editions.isEmpty() && editions.get(0) == requested)
			editions.remove(0);
		if(editions.isEmpty()) {
			scheduleLocalCheck();
			return;
		}
		localRunning = true;
		final long edition = editions.remove(0);
		String uri = RoomKeys.editionRequestURI(requestURI, roomName.toString(), edition)
			.toString();
		final long start = now();
		transport.fetch(uri, Transport.FetchKind.LOCAL_EDITION, new Transport.Callback() {
			@Override public void onDone(Transport.Outcome outcome) {
				localRunning = false;
				if(stopped)
					return;
				recorder.localCheckEnded(name, edition, start, now(), outcome.code);
				if(!mayLookLocally())
					return; // A round runs: it requests this edition.
				if(!outcome.isSuccess() || !isWanted(edition)) {
					lookLocally(editions);
					return;
				}
				// The rounds do not move, but for the awaited edition found between two of them.
				accept(edition, outcome.data,
					!settings.fixes || (edition == nextEdition && requested < 0));
				checkLocally();
			}
		});
	}

	/** Whether an edition was not read yet, nor given up. */
	private boolean isWanted(long edition) {
		return edition >= nextEdition || skipped.containsKey(edition);
	}

	/**
	 * Reads an edition which was not read yet, in order or not.
	 *
	 * @param mayMoveRounds Whether its messages may make the rounds faster at once.
	 */
	private void accept(long edition, byte[] data, boolean mayMoveRounds) {
		if(edition < nextEdition)
			skipped.remove(edition);
		else
			advanceTo(edition);
		read(edition, data, mayMoveRounds);
	}

	private void scheduleNextRound() {
		schedule(isRoomActive()
			? Settings.between(random, settings.minActivePoll, settings.maxActivePoll)
			: Settings.between(random, settings.minIdlePoll, settings.maxIdlePoll));
	}

	/** A message made the room active: the rounds of all its members become faster at once. */
	private void onRoomActive() {
		if(timer == null || (settings.fixes && timerDue <= now() + settings.maxActivePoll))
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
		requested = edition;
		recorder.requestStarted(name, start);
		if(settings.fixes)
			scheduleLocalCheck();
		transport.fetch(uri, Transport.FetchKind.EDITION, new Transport.Callback() {
			@Override public void onDone(Transport.Outcome outcome) {
				if(stopped)
					return;
				requested = -1;
				recorder.requestEnded(name, edition, kind, start, now(), outcome.code);
				onRequestEnded(kind, edition, outcome);
			}
		});
	}

	/** Goes on with the round. Meanwhile, a look in the datastore may have found any edition: only
	 *  the number of the one requested counts, not why it was requested. */
	private void onRequestEnded(String kind, long edition, Transport.Outcome outcome) {
		if(outcome.isSuccess()) {
			if(isWanted(edition) || !settings.fixes)
				accept(edition, outcome.data, true);
			if(settings.fixes && kind.equals("gap"))
				endRound();
			else
				continueReading();
			return;
		}
		boolean absent = outcome.code == Transport.Outcome.GET_DATA_NOT_FOUND
			|| outcome.code == Transport.Outcome.GET_RECENTLY_FAILED;
		if(!settings.fixes && kind.equals("gap"))
			continueReading();
		else if(!absent)
			onRoundFailed();
		else if(kind.equals("gap") || edition > nextEdition)
			endRound();
		else if(edition < nextEdition)
			fetch(nextEdition, "next");
		else if(settings.lookAhead
				|| (!probed && now() - lastEditionTime >= settings.silenceProbe)) {
			probed = true;
			fetch(nextEdition + 1, "probe");
		} else
			endRound();
	}

	/** The node was overloaded, for example: that says nothing about the edition. */
	private void onRoundFailed() {
		failedRounds++;
		if(settings.fixes && failedRounds <= settings.maxQuickRetries)
			schedule(Settings.between(random, settings.minActivePoll, settings.maxActivePoll));
		else
			scheduleNextRound();
	}

	/** Nothing new is left to find: requests each skipped edition which may hold a missing message
	 *  once, then waits. Only a round which comes to its end forgets the failures before it. */
	private void endRound() {
		if(settings.fixes) {
			for(long edition : wantedSkipped()) {
				if(edition < skippedDone) {
					skippedDone = edition;
					fetch(edition, "gap");
					return;
				}
			}
		}
		failedRounds = 0;
		scheduleNextRound();
	}

	/** The skipped editions which may hold a missing message, newest first. Forgets those given up
	 *  and those which cannot hold one any more, but the one being requested stays until its
	 *  answer. */
	private List<Long> wantedSkipped() {
		List<Long> wanted = new ArrayList<Long>();
		for(long number : new ArrayList<Long>(skipped.descendingKeySet())) {
			Skipped edition = skipped.get(number);
			Long message = missing.higher(edition.above);
			boolean mayHold = message != null && message < edition.below;
			boolean givenUp = edition.giveUpTime <= now();
			if(mayHold && !givenUp)
				wanted.add(number);
			// Without a later edition with messages, one may turn out to be missing.
			else if((givenUp || edition.below != Long.MAX_VALUE) && number != requested)
				skipped.remove(number);
		}
		return wanted;
	}

	/** This edition was found: the one after it is awaited now. */
	private void advanceTo(long edition) {
		lastEditionTime = now();
		probed = false;
		for(long n = nextEdition; n < edition; n++)
			skipped.put(n, new Skipped(now() + settings.skippedRetry, highestMessage));
		while(settings.fixes && skipped.size() > settings.maxSkipped) {
			long first = skipped.firstKey();
			skipped.remove(first == requested ? skipped.higherKey(first) : first);
		}
		nextEdition = edition + 1;
	}

	/** Goes forward. Without the fixes, first reads back the skipped editions, each one once. */
	private void continueReading() {
		if(!settings.fixes && !missing.isEmpty() && !skipped.isEmpty())
			fetch(skipped.pollLastEntry().getKey(), "gap");
		else {
			if(!settings.fixes)
				skipped.clear();
			fetch(nextEdition, "next");
		}
	}

	private void read(long number, byte[] data, boolean mayMoveRounds) {
		Edition edition;
		try {
			edition = EditionDecoder.decode(data, roomName, now() / 1000);
		} catch(InvalidEditionException e) {
			// Impossible with keys which only this program knows.
			throw new IllegalStateException("Edition " + number + " of " + name, e);
		}
		if(!edition.getMessages().isEmpty()) {
			// What the skipped editions before it held first has lower numbers.
			long lowest = edition.getMessages().get(0).getNumber();
			for(Skipped before : skipped.headMap(number).values())
				before.below = Math.min(before.below, lowest);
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
			if(!isRoomActive())
				room.speedUpDue = true;
			room.lastMessage = now();
			if(!room.speedUpDue || !mayMoveRounds)
				return;
			room.speedUpDue = false;
			for(Follower follower : room.followers)
				follower.onRoomActive();
		}
	}

	private long now() {
		return executor.currentTimeMillis();
	}
}
