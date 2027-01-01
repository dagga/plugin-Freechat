/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** The figures of a series of latencies, in ms, as doc/measurements.md defines them. */
final class Statistics {

	/** The share of the messages received within this delay is the criterion of #5. */
	static final long TARGET = 60 * 1000;

	static final String HEADER = String.format(Locale.ROOT,
		"%-14s %5s %5s %5s | %7s %7s %7s %7s %7s %7s | %s", "", "recv", "lost", "open", "min",
		"median", "mean", "p90", "p99", "max", "within 1 min");

	private final long[] sorted;

	/** The messages which were never received. */
	private final int lost;

	/** The messages neither received nor lost yet when the run ended. */
	private final int open;

	Statistics(List<Long> latencies, int lost, int open) {
		sorted = new long[latencies.size()];
		for(int i = 0; i < sorted.length; i++)
			sorted[i] = latencies.get(i);
		Arrays.sort(sorted);
		this.lost = lost;
		this.open = open;
	}

	/** The smallest latency which at least this share of the received messages did not exceed:
	 *  the nearest rank, never a value between two measured ones. */
	long percentile(double share) {
		int rank = (int)Math.ceil(share * sorted.length);
		return sorted[Math.max(1, rank) - 1];
	}

	double mean() {
		double sum = 0;
		for(long latency : sorted)
			sum += latency;
		return sum / sorted.length;
	}

	/** The share of the messages, lost ones included, received within {@link #TARGET}. */
	double shareWithinTarget() {
		int within = 0;
		for(long latency : sorted)
			if(latency <= TARGET)
				within++;
		return (double)within / (sorted.length + lost);
	}

	String format(String label) {
		StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%-14s %5d %5d %5d |",
			label, sorted.length, lost, open));
		if(sorted.length == 0)
			line.append(" nothing received");
		else {
			double[] values = { sorted[0], percentile(0.5), mean(), percentile(0.9),
				percentile(0.99), sorted[sorted.length - 1] };
			for(double value : values)
				line.append(String.format(Locale.ROOT, " %6.1fs", value / 1000));
			line.append(String.format(Locale.ROOT, " | %5.1f %%", 100 * shareWithinTarget()));
		}
		return line.toString();
	}
}
