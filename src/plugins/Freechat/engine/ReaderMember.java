/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import plugins.Freechat.transport.Cancellable;

/**
 * What {@link RoomReader} knows of one member in one room. Touched only on the executor's
 * thread. All the times are in ms since 1970, by the clock of the node.
 */
final class ReaderMember {

	static final long NONE = Long.MIN_VALUE;

	final String id;

	/** The edition to request next, or -1 if unknown: the next request is a lookup. */
	long nextEdition = -1;

	/** If 0 or more, the next request is a lookup from this edition rather than a fetch. */
	long lookupFrom = -1;

	/** When the last lookup ended with a result, or when {@link #nextEdition} was loaded. */
	long lastLookupTime = NONE;

	/** Whether the next edition requested is the one which a lookup found. */
	boolean fromLookup;

	/** The editions skipped by a jump to a later edition, which may be read newest first while
	 *  they are current and messages are missing (doc/protocol.md section 6, "Lost
	 *  editions"). Empty if gapLow is -1. */
	long gapLow = -1;
	long gapHigh = -1;
	int gapFills;

	/** An edition skipped by a round which found a later one first. */
	static final class Skipped {
		/** When it is given up. */
		final long giveUpTime;

		/** Its new messages have numbers between these two, exclusive: the highest one read before
		 *  it was skipped, and the lowest one of an edition after it. An edition repeats the last
		 *  messages before its new ones, so a number above its lowest one which it does not hold
		 *  was never used (section 4.3). */
		final long above;
		long below = Long.MAX_VALUE;

		Skipped(long giveUpTime, long above) {
			this.giveUpTime = giveUpTime;
			this.above = above;
		}
	}

	/** The editions skipped, at most {@link RoomReader#MAX_SKIPPED}. */
	final TreeMap<Long, Skipped> skipped = new TreeMap<Long, Skipped>();

	/** In this round, the skipped editions from this one on were requested already. */
	long skippedCursor = Long.MAX_VALUE;

	/** The editions from {@link #nextEdition} on which cannot be read: not looked for in the
	 *  datastore again. */
	final TreeSet<Long> unreadable = new TreeSet<Long>();

	/** The rounds in a row which ended with a transient failure. */
	int failures;

	/** The highest message number read, or -1: a message with a lower number is a repeat
	 *  (section 4.3), unless it is in {@link #missing}. */
	long highestNumber = -1;

	/** Message numbers below {@link #highestNumber} which were not read yet, at most
	 *  {@link RoomReader#MAX_MISSING}: the highest ones. */
	final TreeSet<Long> missing = new TreeSet<Long>();

	/** The highest message number which the store holds for the member, or -1: see
	 *  {@link plugins.Freechat.store.StateStore#recordHighestMessageRead}. */
	long recordedNumber = -1;

	/** The last topic received from the member, or null. Kept while the member is not read in the
	 *  room, so that a repeated topic is not taken for a new one when it comes back. */
	IncomingTopic topic;

	/** The latest edition read with a topic, or -1: the topics of the earlier ones are older. */
	long topicEdition = -1;

	/** The earliest edition read in the session. */
	long lowestEdition = Long.MAX_VALUE;

	/** The Seen entries of the latest current edition, acted on once the node has caught up
	 *  with the member, or null. */
	List<String> pendingSeen;

	/** When the edition after {@link #nextEdition} was last requested because of a Seen entry. */
	long probedAt = NONE;

	/** The fetch or lookup running, or null. */
	Cancellable request;

	/** Identifies {@link #request}: a callback of an older request is ignored. */
	Object requestToken;

	/** The edition which {@link #request} fetches, or -1 if it is a lookup or null. */
	long requestedEdition = -1;

	long lastRequestStart = NONE;

	/** Whether {@link #request} was started by a Seen entry. */
	boolean accelerated;

	/** The next poll, or null. */
	Cancellable pollTimer;

	long pollDue = NONE;

	/** The next look in the datastore, or the one running, or null. */
	Cancellable localCheck;

	/** Identifies {@link #localCheck} while it runs: a callback of an older one is ignored. */
	Object localCheckToken;

	boolean present;

	/** Present until then, by {@link EngineExecutor#elapsedMillis()} as every time below and above
	 *  but {@link #lastLookupTime} and {@link #lastActive}, unless a newer edition arrives. */
	long presentUntil = NONE;

	Cancellable expiryTimer;

	/** The order of the last arrival among all the others. */
	long arrivalSequence;

	/** The latest time which makes the member "known in the room" (section 6.1), or NONE. */
	long lastActive = NONE;

	/** Set while the member is not read in the room. */
	boolean removed;

	ReaderMember(String id) {
		this.id = id;
	}

	boolean hasGap() {
		return gapLow >= 0 && gapHigh >= gapLow;
	}

	void endGap() {
		gapLow = -1;
		gapHigh = -1;
		gapFills = 0;
	}

	/** Skips the editions from the one awaited to the one before a later one which was found. */
	void skip(long found, long giveUpTime) {
		for(long edition = Math.max(nextEdition, found - RoomReader.MAX_SKIPPED);
				edition < found; edition++) {
			if(!unreadable.contains(edition))
				skipped.put(edition, new Skipped(giveUpTime, highestNumber));
		}
		while(skipped.size() > RoomReader.MAX_SKIPPED) {
			long first = skipped.firstKey();
			skipped.remove(first == requestedEdition ? skipped.higherKey(first) : first);
		}
	}

	/** An edition was read with messages from this lowest number on: the new ones of the skipped
	 *  editions before it are lower. */
	void narrowSkipped(long edition, long lowest) {
		for(Skipped before : skipped.headMap(edition).values())
			before.below = Math.min(before.below, lowest);
	}

	/** Whether a missing message may be in a skipped edition. */
	private boolean mayHoldMissing(Skipped edition) {
		Long number = missing.higher(edition.above);
		return number != null && number < edition.below;
	}

	/** The skipped editions which may hold a missing message, newest first. Forgets those given
	 *  up, and those which cannot hold one any more. The one being requested stays until the
	 *  answer. */
	List<Long> wantedSkipped(long now) {
		List<Long> wanted = new ArrayList<Long>();
		Iterator<Map.Entry<Long, Skipped>> entries =
			skipped.descendingMap().entrySet().iterator();
		while(entries.hasNext()) {
			Map.Entry<Long, Skipped> entry = entries.next();
			Skipped edition = entry.getValue();
			boolean mayHold = mayHoldMissing(edition);
			// Without a later edition with messages, one may turn out to be missing.
			boolean useless = !mayHold && edition.below != Long.MAX_VALUE;
			if(edition.giveUpTime > now && mayHold)
				wanted.add(entry.getKey());
			else if((edition.giveUpTime <= now || useless) && entry.getKey() != requestedEdition)
				entries.remove();
		}
		return wanted;
	}

	/** The edition to request when the awaited one is not found: the one after it, or the first
	 *  one not known as unreadable, at most {@link RoomReader#MAX_AHEAD} further. */
	long editionAhead() {
		long edition = nextEdition + 1;
		while(unreadable.contains(edition) && edition < nextEdition + RoomReader.MAX_AHEAD)
			edition++;
		return edition;
	}

	void forgetSkipped() {
		skipped.clear();
		unreadable.clear();
	}

	void advanceTo(long edition) {
		nextEdition = edition;
		unreadable.headSet(edition).clear();
	}

	/**
	 * Takes the number of a message read: whether it is new, that is neither repeated nor
	 * gone back. A number above the highest one makes the numbers in between missing, or, if
	 * no number was read yet and editions were skipped, the numbers below it.
	 */
	boolean takeNumber(long number) {
		if(number > highestNumber) {
			if(highestNumber >= 0)
				addMissing(highestNumber + 1, number - 1);
			else if(hasGap() || !skipped.isEmpty())
				addMissing(number - RoomReader.MAX_MISSING, number - 1);
			highestNumber = number;
			return true;
		}
		return missing.remove(number);
	}

	private void addMissing(long from, long to) {
		for(long number = Math.max(Math.max(0, from), to - RoomReader.MAX_MISSING + 1);
				number <= to; number++)
			missing.add(number);
		while(missing.size() > RoomReader.MAX_MISSING)
			missing.pollFirst();
	}

	void cancelPoll() {
		if(pollTimer != null) {
			pollTimer.cancel();
			pollTimer = null;
		}
	}

	void cancelLocalCheck() {
		if(localCheck != null) {
			localCheck.cancel();
			localCheck = null;
		}
		localCheckToken = null;
	}

	void cancelRequest() {
		if(request != null) {
			request.cancel();
			request = null;
		}
		requestToken = null;
		requestedEdition = -1;
		accelerated = false;
	}

	void cancelExpiry() {
		if(expiryTimer != null) {
			expiryTimer.cancel();
			expiryTimer = null;
		}
	}

	void cancelAll() {
		cancelPoll();
		cancelLocalCheck();
		cancelRequest();
		cancelExpiry();
	}
}
