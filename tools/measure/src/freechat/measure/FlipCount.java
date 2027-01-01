/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.PrintWriter;
import java.net.MalformedURLException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import freenet.keys.FreenetURI;
import plugins.Freechat.engine.EngineExecutor;

/**
 * Counts the announcements of the users of FLIP, by fetching only: doc/flip-study.md. The key
 * {@code KSK@flip|<day>|Announce|<n>} holds the public key of a user, at the next free n of the
 * UTC day. No key is written: the users are numbered in the order they are seen.
 */
final class FlipCount {

	static final long DAY = TimeUnit.DAYS.toMillis(1);

	/** How many indices are requested after the last one found: one may be lost. */
	static final int WINDOW = 3;

	/** Anybody can insert announcements: a flood must not make this request forever. */
	static final int MAX_INDEX = 500;

	/** The announcements of one day. */
	private final class Day {
		final long start;
		final String date;
		int next = 0;
		int valid = 0;
		int invalid = 0;
		int requests = 0;
		int errors = 0;
		final TreeSet<Integer> users = new TreeSet<Integer>();

		Day(long start) {
			this.start = start;
			SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
			format.setTimeZone(TimeZone.getTimeZone("UTC"));
			date = format.format(new Date(start));
		}

		/** Requests the indices after the last one found, one after the other. */
		void round(final int offset) {
			if(stopped)
				return;
			if(offset == WINDOW || next + offset >= MAX_INDEX) {
				roundOver();
				return;
			}
			final int index = next + offset;
			requests++;
			transport.fetch("KSK@flip|" + date + "|Announce|" + index,
				Transport.FetchKind.ANNOUNCEMENT, new Transport.Callback() {
					@Override public void onDone(Transport.Outcome outcome) {
						if(stopped)
							return;
						if(outcome.isSuccess() || isJunk(outcome)) {
							found(index, outcome.data);
							next = index + 1;
							round(0);
							return;
						}
						if(outcome.code != Transport.Outcome.GET_DATA_NOT_FOUND
								&& outcome.code != Transport.Outcome.GET_RECENTLY_FAILED)
							errors++;
						round(offset + 1);
					}
				});
		}

		private void found(int index, byte[] data) {
			String key = data == null ? null
				: new String(data, StandardCharsets.UTF_8).trim();
			String user = "";
			if(key != null && isPublicKey(key)) {
				valid++;
				Integer number = userNumbers.get(key);
				if(number == null) {
					number = userNumbers.size() + 1;
					userNumbers.put(key, number);
				}
				users.add(number);
				user = "user-" + number;
			} else
				invalid++;
			csv.println(date + "," + index + "," + (user.isEmpty() ? "invalid" : "valid") + ","
				+ user);
			csv.flush();
		}

		private void roundOver() {
			long now = executor.currentTimeMillis();
			// One more round after the end of the day, for the last announcements.
			if(now >= start + DAY) {
				if(--daysLeft == 0)
					stop();
				return;
			}
			schedule(this, Math.min(interval, start + DAY + interval / 2 - now));
		}
	}

	private final EngineExecutor executor;
	private final Transport transport;
	private final long interval;
	private final PrintWriter csv;
	private final Runnable onEnd;
	private final List<Day> days = new ArrayList<Day>();
	private final Map<String, Integer> userNumbers = new HashMap<String, Integer>();
	private int daysLeft;
	private boolean stopped = false;

	/**
	 * @param pastDays How many days before today are requested, once each: what the network still
	 *     has of them. Finding nothing there does not prove that nothing was inserted.
	 * @param nextDays How many days are followed, today included.
	 */
	FlipCount(EngineExecutor executor, Transport transport, int pastDays, int nextDays,
			long interval, PrintWriter csv, Runnable onEnd) {
		this.executor = executor;
		this.transport = transport;
		this.interval = interval;
		this.csv = csv;
		this.onEnd = onEnd;
		long today = executor.currentTimeMillis() / DAY * DAY;
		for(int i = -pastDays; i < nextDays; i++)
			days.add(new Day(today + i * DAY));
		daysLeft = days.size();
	}

	/** The number of requests if nothing is found: each announcement adds up to 3. */
	static long plannedRequests(int pastDays, int nextDays, long interval) {
		return WINDOW * (pastDays + nextDays * (DAY / interval + 2));
	}

	/** Must run on the thread of the executor, as every other method. */
	void start() {
		csv.println("date,index,state,user");
		long now = executor.currentTimeMillis();
		for(int i = 0; i < days.size(); i++) {
			// The past days one after the other rather than all at once.
			Day day = days.get(i);
			schedule(day, day.start + DAY <= now ? i * TimeUnit.SECONDS.toMillis(20)
				: Math.max(0, day.start - now));
		}
	}

	private void schedule(final Day day, long delay) {
		executor.schedule(new Runnable() {
			@Override public void run() {
				day.round(0);
			}
		}, delay);
	}

	void stop() {
		if(stopped)
			return;
		stopped = true;
		onEnd.run();
	}

	/** Whether the key exists, but holds something else than a small block: a redirect or data
	 *  which is too big, which FLIP skips too. */
	private static boolean isJunk(Transport.Outcome outcome) {
		// 12, 17 and 37 are errors of the node: FetchExceptionMode BUCKET_ERROR, INTERNAL_ERROR
		// and NOT_ENOUGH_DISK_SPACE.
		return outcome.fatal && outcome.code > 0 && outcome.code != 12 && outcome.code != 17
			&& outcome.code != 37 && outcome.code != Transport.Outcome.GET_CANCELLED;
	}

	private static boolean isPublicKey(String text) {
		if(!text.startsWith("SSK@") || text.indexOf('/') != text.length() - 1)
			return false;
		try {
			return new FreenetURI(text + "x").getRoutingKey() != null;
		} catch(MalformedURLException e) {
			return false;
		}
	}

	String summary() {
		StringBuilder text = new StringBuilder(String.format(Locale.ROOT,
			"%-10s %8s %8s %8s %8s %8s%n", "day (UTC)", "valid", "users", "invalid", "requests",
			"errors"));
		int found = 0;
		for(Day day : days) {
			found += day.valid;
			text.append(String.format(Locale.ROOT, "%-10s %8d %8d %8d %8d %8d%n", day.date,
				day.valid, day.users.size(), day.invalid, day.requests, day.errors));
		}
		text.append(String.format(Locale.ROOT, "Announcements: %d, of %d different users%n",
			found, userNumbers.size()));
		return text.toString();
	}
}
