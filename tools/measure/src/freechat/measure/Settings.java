/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import static java.util.concurrent.TimeUnit.MINUTES;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import plugins.Freechat.engine.Publisher;
import plugins.Freechat.engine.RoomReader;

/**
 * What a run does. The delays are those of the plugin, taken from its code, so that the
 * measurement follows it; the tests shorten them. All times are in ms.
 */
final class Settings {

	/** A member of a run: an author of its own, with its own key, and its messages. */
	static final class Stream {
		/** For the results, for example "15m-2". */
		final String name;
		/** The members of a group share a row of the summary, for example "15m". */
		final String group;
		/** The room: the members of the same room make each other's rate active. */
		final int room;
		/** When the member joins, after the start of the run. */
		final long joinTime;
		/** When it sends its messages, after the start of the run. */
		final long[] sendTimes;

		Stream(String name, String group, int room, long joinTime, long[] sendTimes) {
			this.name = name;
			this.group = group;
			this.room = room;
			this.joinTime = joinTime;
			this.sendTimes = sendTimes;
		}
	}

	/** Of the schedule and of every random delay, but never of the keys. */
	long seed = 1;

	final List<Stream> streams = new ArrayList<Stream>();

	// The author, doc/protocol.md section 5.

	long minInsertDelay = Publisher.MIN_INSERT_DELAY;
	long maxInsertDelay = Publisher.MAX_INSERT_DELAY;
	long minFollowUpDelay = Publisher.MIN_FOLLOW_UP_DELAY;
	long maxFollowUpDelay = Publisher.MAX_FOLLOW_UP_DELAY;
	long minPresenceInterval = Publisher.MIN_PRESENCE_INTERVAL;
	long maxPresenceInterval = Publisher.MAX_PRESENCE_INTERVAL;
	long firstRetryDelay = Publisher.FIRST_RETRY_DELAY;
	long maxRetryDelay = Publisher.MAX_RETRY_DELAY;

	/**
	 * False: as the plugin does, an edition waits for the end of the insert before it, and the
	 * follow-up is counted from that end. True: as in the measurement of epic #1, an edition does
	 * not wait, and the follow-up is counted from the start of the insert.
	 */
	boolean overlap = false;

	/** The size of the text of a message, in bytes. */
	int textBytes = 100;

	// The reader, doc/protocol.md section 6.

	long minActivePoll = RoomReader.PRESENT_ACTIVE_MIN;
	long maxActivePoll = RoomReader.PRESENT_ACTIVE_MAX;
	long minIdlePoll = RoomReader.PRESENT_IDLE_MIN;
	long maxIdlePoll = RoomReader.PRESENT_IDLE_MAX;
	long activeWindow = RoomReader.ACTIVE_ROOM_WINDOW;
	long silenceProbe = RoomReader.SILENCE_PROBE;

	/**
	 * False: as the plugin does, the edition after the awaited one is only requested after
	 * {@link #silenceProbe} without any edition. True: it is requested in every round which did
	 * not find the awaited one, so that a follow-up edition can replace a lost one at once.
	 */
	boolean lookAhead = false;

	/**
	 * True: as the plugin does, the awaited edition is looked for in the datastore of the node
	 * between two rounds, which sends nothing to the network. False: only in the rounds, as the
	 * plugin did before. With {@link #lookAhead}, the edition after the awaited one is looked for
	 * as well: the rounds request it, so ULPR can bring it.
	 */
	boolean localChecks = true;
	long minLocalCheck = RoomReader.LOCAL_CHECK_MIN;
	long maxLocalCheck = RoomReader.LOCAL_CHECK_MAX;

	// The end of the run.

	/** A message not received this long after its insert started is lost. */
	long grace = MINUTES.toMillis(20);

	/** How often the end of the run is checked. */
	long checkInterval = SECONDS.toMillis(5);

	/** Never exceeded: the run stops instead of starting one more. Set from the plan, or lower by
	 *  the user. The retries of a failed insert count as well. */
	long maxInserts = Long.MAX_VALUE;
	long maxRequests = Long.MAX_VALUE;

	/** The run stops by itself after this long. */
	long maxDuration = Long.MAX_VALUE;

	/**
	 * Adds one author alone in its room, whose messages are separated by gap &plusmn; 50 %, drawn
	 * at random: with the reader's own random rounds, an insert falls anywhere in a round.
	 */
	void addIsolatedStream(String group, int index, long gap, int messages) {
		Random random = random("schedule " + group, index);
		long join = between(random, 0, Math.min(gap, MINUTES.toMillis(5)));
		long[] times = new long[messages];
		long time = join;
		for(int i = 0; i < messages; i++) {
			time += between(random, gap / 2, gap + gap / 2);
			times[i] = time;
		}
		streams.add(new Stream(group + "-" + (index + 1), group, streams.size(), join, times));
	}

	/**
	 * Adds the members of one room. Each sends messages at random moments, on average one per
	 * messageInterval (a Poisson process), from its arrival to the end of the duration.
	 */
	void addRoom(int members, long messageInterval, long duration) {
		int room = streams.size();
		for(int i = 0; i < members; i++) {
			Random random = random("schedule load", i);
			long join = between(random, 0, Math.min(duration / 10, MINUTES.toMillis(1)));
			List<Long> times = new ArrayList<Long>();
			double time = join;
			while(true) {
				time += -Math.log(1 - random.nextDouble()) * messageInterval;
				if(time >= duration)
					break;
				times.add((long)time);
			}
			long[] sendTimes = new long[times.size()];
			for(int j = 0; j < sendTimes.length; j++)
				sendTimes[j] = times.get(j);
			streams.add(new Stream("member-" + (i + 1), members + " members", room, join,
				sendTimes));
		}
	}

	/** An independent source of random delays for each use, so that the schedule of the author
	 *  does not depend on what the reader does. */
	Random random(String use, int index) {
		return new Random((seed * 1000003 + use.hashCode()) * 1000003 + index);
	}

	int messageCount() {
		int count = 0;
		for(Stream stream : streams)
			count += stream.sendTimes.length;
		return count;
	}

	/** When the last message is sent, after the start of the run. */
	long lastSendTime() {
		long last = 0;
		for(Stream stream : streams) {
			last = Math.max(last, stream.joinTime);
			for(long time : stream.sendTimes)
				last = Math.max(last, time);
		}
		return last;
	}

	static long between(Random random, long min, long max) {
		return min + (long)(random.nextDouble() * (max - min));
	}
}
