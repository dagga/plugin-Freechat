/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import plugins.Freechat.protocol.Message;

/**
 * Records a run: {@code events.csv}, written line by line so that a crash loses nothing, then
 * {@code messages.csv} and {@code summary.txt} at the end. No file holds a key, a host name or
 * the time of day: the times are in ms after the start of the run.
 */
final class Recorder implements Closeable {

	/** What happened to one message. -1: not yet. */
	private static final class Record {
		final String member;
		final long number;
		final long sent;
		long edition = -1;
		long insertStart = -1;
		long insertEnd = -1;
		/** How long before the start of the insert the last request of the member started. */
		long sinceRequest = -1;
		long received = -1;
		long receivedEdition = -1;

		Record(String member, long number, long sent) {
			this.member = member;
			this.number = number;
			this.sent = sent;
		}
	}

	private final Settings settings;
	private final long start;
	private final Path directory;
	private final PrintWriter events;

	private final Map<String, Record> records = new LinkedHashMap<String, Record>();
	private final Map<String, Long> lastRequest = new LinkedHashMap<String, Long>();
	private final Map<String, Integer> insertKinds = new TreeMap<String, Integer>();
	private final Map<String, Integer> requestKinds = new TreeMap<String, Integer>();
	private final Map<Integer, Integer> insertCodes = new TreeMap<Integer, Integer>();
	private final Map<Integer, Integer> requestCodes = new TreeMap<Integer, Integer>();
	private final Map<Long, Integer> requestsPerMinute = new TreeMap<Long, Integer>();
	private final Map<Long, Integer> insertsPerMinute = new TreeMap<Long, Integer>();
	private final List<Long> insertTimes = new ArrayList<Long>();
	private long inserts = 0;
	private String limitReached;
	private long localChecks;
	private long localFinds;
	private long requests = 0;
	private long editionBytes = 0;
	private int runningInserts = 0;
	private int maxRunningInserts = 0;
	private int receivedCount = 0;

	/** @param directory Where to write, or null to only count. */
	Recorder(Settings settings, long start, Path directory) throws IOException {
		this.settings = settings;
		this.start = start;
		this.directory = directory;
		if(directory == null)
			events = null;
		else {
			Files.createDirectories(directory);
			events = new PrintWriter(Files.newBufferedWriter(directory.resolve("events.csv"),
				StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW), false);
			events.println("time_ms,event,member,edition,kind,message,duration_ms,code");
		}
	}

	private void event(long time, String event, String member, long edition, String kind,
			long message, long duration, String code) {
		if(events == null)
			return;
		events.println((time - start) + "," + event + "," + member + "," + orEmpty(edition) + ","
			+ kind + "," + orEmpty(message) + "," + orEmpty(duration) + "," + code);
		events.flush();
	}

	private static String orEmpty(long value) {
		return value < 0 ? "" : Long.toString(value);
	}

	private Record record(String member, long number) {
		return records.get(member + " " + number);
	}

	private static <K> void count(Map<K, Integer> counts, K key) {
		Integer old = counts.get(key);
		counts.put(key, old == null ? 1 : old + 1);
	}

	// Events ---------------------------------------------------------------------------------

	void sent(String member, long number, long time) {
		records.put(member + " " + number, new Record(member, number, time));
		event(time, "sent", member, -1, "", number, -1, "");
	}

	/** @return Whether one more insert is allowed. If not, {@link #getLimitReached()} says why. */
	boolean mayInsert() {
		if(inserts < settings.maxInserts)
			return true;
		limitReached = "limit of " + settings.maxInserts + " inserts reached";
		return false;
	}

	/** The same as {@link #mayInsert()} for a request. */
	boolean mayRequest() {
		if(requests < settings.maxRequests)
			return true;
		limitReached = "limit of " + settings.maxRequests + " requests reached";
		return false;
	}

	/** @return Which limit refused an insert or a request, or null. */
	String getLimitReached() {
		return limitReached;
	}

	void insertStarted(String member, long edition, String kind, List<Message> newMessages,
			long time, int bytes) {
		inserts++;
		editionBytes += bytes;
		count(insertKinds, kind);
		count(insertsPerMinute, (time - start) / 60000);
		maxRunningInserts = Math.max(maxRunningInserts, ++runningInserts);
		event(time, "insert-start", member, edition, kind, -1, -1, "");
		for(Message message : newMessages) {
			Record record = record(member, message.getNumber());
			if(record.insertStart != -1)
				continue; // A retry: the latency counts from the first try.
			record.edition = edition;
			record.insertStart = time;
			Long last = lastRequest.get(member);
			record.sinceRequest = last == null ? -1 : time - last;
		}
	}

	void insertEnded(String member, long edition, String kind, long started, long time,
			int code) {
		runningInserts--;
		count(insertCodes, code);
		if(code == Transport.Outcome.SUCCESS)
			insertTimes.add(time - started);
		event(time, "insert-end", member, edition, kind, -1, time - started,
			Integer.toString(code));
		if(code == Transport.Outcome.SUCCESS || code == Transport.Outcome.PUT_COLLISION) {
			for(Record record : records.values())
				if(record.edition == edition && record.member.equals(member))
					record.insertEnd = time;
		}
	}

	void requestStarted(String member, long time) {
		requests++;
		count(requestsPerMinute, (time - start) / 60000);
		lastRequest.put(member, time);
	}

	/** A look in the datastore ended. It is no request: the limits do not count it. */
	void localCheckEnded(String member, long edition, long started, long time, int code) {
		localChecks++;
		if(code == Transport.Outcome.SUCCESS) {
			localFinds++;
			event(time, "local-find", member, edition, "", -1, time - started, "0");
		}
	}

	void requestEnded(String member, long edition, String kind, long started, long time,
			int code) {
		count(requestKinds, kind);
		count(requestCodes, code);
		event(time, "request-end", member, edition, kind, -1, time - started,
			Integer.toString(code));
	}

	void received(String member, long number, long edition, long time) {
		Record record = record(member, number);
		record.received = time;
		record.receivedEdition = edition;
		receivedCount++;
		event(time, "received", member, edition, "", number, time - record.insertStart, "");
	}

	// Results --------------------------------------------------------------------------------

	long getInserts() {
		return inserts;
	}

	long getRequests() {
		return requests;
	}

	/** The bytes of the texts of the editions, before they are padded to a block. */
	long getEditionBytes() {
		return editionBytes;
	}

	int getReceivedCount() {
		return receivedCount;
	}

	int getMaxRequestsPerMinute() {
		return max(requestsPerMinute);
	}

	int getMaxInsertsPerMinute() {
		return max(insertsPerMinute);
	}

	int getMaxRunningInserts() {
		return maxRunningInserts;
	}

	private static int max(Map<Long, Integer> counts) {
		int max = 0;
		for(int count : counts.values())
			max = Math.max(max, count);
		return max;
	}

	/** Whether nothing more can be learnt about the messages sent until now. */
	boolean isSettled(long now) {
		if(receivedCount == records.size())
			return true;
		for(Record record : records.values())
			if(record.received == -1 && !isLost(record, now))
				return false;
		return true;
	}

	private boolean isLost(Record record, long now) {
		return record.received == -1 && record.insertStart != -1
			&& now - record.insertStart >= settings.grace;
	}

	/** The statistics of the messages of a member, of a group, or of all if both are null. */
	Statistics statistics(String member, String group, boolean fromSending, long now) {
		Map<String, String> groups = new LinkedHashMap<String, String>();
		for(Settings.Stream stream : settings.streams)
			groups.put(stream.name, stream.group);
		List<Long> latencies = new ArrayList<Long>();
		int lost = 0;
		int open = 0;
		for(Record record : records.values()) {
			if((member != null && !record.member.equals(member))
					|| (group != null && !groups.get(record.member).equals(group)))
				continue;
			if(record.received != -1)
				latencies.add(record.received
					- (fromSending ? record.sent : record.insertStart));
			else if(isLost(record, now))
				lost++;
			else
				open++;
		}
		return new Statistics(latencies, lost, open);
	}

	String summary(long now, List<String> notes) {
		StringWriter text = new StringWriter();
		PrintWriter out = new PrintWriter(text);
		double minutes = Math.max(1, now - start) / 60000.0;
		for(String note : notes)
			out.println(note);
		out.printf(Locale.ROOT, "Duration: %.1f min%n", minutes);
		List<String> groups = new ArrayList<String>();
		for(Settings.Stream stream : settings.streams)
			if(!groups.contains(stream.group))
				groups.add(stream.group);
		for(boolean fromSending : new boolean[] { false, true }) {
			out.println();
			out.println(fromSending ? "Latency from the sending of the message, delay included:"
				: "Latency from the start of the first insert, as in epic #1:");
			out.println(Statistics.HEADER);
			for(String group : groups)
				out.println(statistics(null, group, fromSending, now).format(group));
			if(groups.size() > 1)
				out.println(statistics(null, null, fromSending, now).format("all"));
		}
		out.println();
		out.println("Latency of each member, from the start of the first insert:");
		out.println(Statistics.HEADER);
		for(Settings.Stream stream : settings.streams)
			out.println(statistics(stream.name, null, false, now).format(stream.name));
		out.println();
		out.println("Duration of the inserts which succeeded:");
		out.println(Statistics.HEADER);
		out.println(new Statistics(insertTimes, 0, runningInserts).format("inserts"));
		out.println();
		out.printf(Locale.ROOT, "Inserts of editions: %d, %.1f per minute, at most %d in a minute,"
			+ " at most %d at the same time%n", inserts, inserts / minutes,
			getMaxInsertsPerMinute(), maxRunningInserts);
		out.println("  by kind: " + insertKinds);
		out.println("  by result (0 success, else fred's InsertExceptionMode): " + insertCodes);
		out.printf(Locale.ROOT, "Requests of the reader: %d, %.1f per minute, at most %d in a"
			+ " minute%n", requests, requests / minutes, getMaxRequestsPerMinute());
		out.println("  by kind: " + requestKinds);
		out.println("  by result (0 found, 13 not found, 30 recently failed, else fred's"
			+ " FetchExceptionMode): " + requestCodes);
		out.println("Looks in the datastore, which send nothing: " + localChecks + ", which found "
			+ localFinds + " editions");
		return text.toString();
	}

	/** Writes messages.csv and summary.txt. */
	void writeResults(long now, List<String> notes) throws IOException {
		if(directory == null)
			return;
		try(PrintWriter out = new PrintWriter(Files.newBufferedWriter(
				directory.resolve("messages.csv"), StandardCharsets.UTF_8))) {
			out.println("member,message,sent_ms,edition,insert_start_ms,insert_end_ms,"
				+ "since_last_request_ms,received_ms,received_edition,latency_ms,state");
			for(Record record : records.values()) {
				out.println(record.member + "," + record.number + "," + (record.sent - start)
					+ "," + orEmpty(record.edition) + "," + relative(record.insertStart) + ","
					+ relative(record.insertEnd) + "," + orEmpty(record.sinceRequest) + ","
					+ relative(record.received) + "," + orEmpty(record.receivedEdition) + ","
					+ (record.received == -1 ? "" : record.received - record.insertStart) + ","
					+ (record.received != -1 ? "received" : isLost(record, now) ? "lost"
						: "open"));
			}
		}
		Files.write(directory.resolve("summary.txt"),
			summary(now, notes).getBytes(StandardCharsets.UTF_8));
	}

	private String relative(long time) {
		return time == -1 ? "" : Long.toString(time - start);
	}

	@Override public void close() {
		if(events != null)
			events.close();
	}
}
