/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public final class StatisticsTest {

	private static Statistics of(int lost, long... seconds) {
		List<Long> latencies = new ArrayList<Long>();
		for(long value : seconds)
			latencies.add(value * 1000);
		return new Statistics(latencies, lost, 0);
	}

	@Test public void nearestRank() {
		Statistics statistics = of(0, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1);
		assertEquals(5000, statistics.percentile(0.5));
		assertEquals(9000, statistics.percentile(0.9));
		assertEquals(10000, statistics.percentile(0.99));
		assertEquals(5500, statistics.mean(), 0.001);
		assertEquals(3000, of(0, 3).percentile(0.5));
	}

	@Test public void aLostMessageIsNotWithinAMinute() {
		assertEquals(0.5, of(1, 60, 61, 20).shareWithinTarget(), 0.0001);
		assertTrue(of(1, 60).format("x").contains("50.0 %"));
	}

	@Test public void nothingReceived() {
		assertTrue(of(3).format("x").contains("nothing received"));
	}
}
