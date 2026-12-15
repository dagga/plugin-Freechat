/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

public final class DateHintScheduleTest {

	private final DateHintSchedule schedule = new DateHintSchedule();

	@Test
	public void testEachPeriodIsDueOnce() {
		String[] day1 = { "2026", "2026-11", "2026-11-15", "2026-WEEK-51" };
		String[] day2 = { "2026", "2026-11", "2026-11-16", "2026-WEEK-51" };
		assertArrayEquals(new boolean[] { true, true, true, true }, schedule.takeDue("a", day1));
		assertArrayEquals(new boolean[] { false, false, false, false },
			schedule.takeDue("a", day1));
		assertArrayEquals(new boolean[] { false, false, true, false },
			schedule.takeDue("a", day2));
	}

	@Test
	public void testUSKsAreIndependent() {
		String[] periods = { "2026", "2026-11", "2026-11-15", "2026-WEEK-51" };
		schedule.takeDue("a", periods);
		assertArrayEquals(new boolean[] { true, true, true, true },
			schedule.takeDue("b", periods));
	}

	@Test
	public void testFailedHintIsDueAgain() {
		String[] periods = { "2026", "2026-11", "2026-11-15", "2026-WEEK-51" };
		schedule.takeDue("a", periods);
		schedule.onFailed("a", 2, "2026-11-15");
		assertArrayEquals(new boolean[] { false, false, true, false },
			schedule.takeDue("a", periods));
	}

	@Test
	public void testFailureOfAnOlderPeriodIsIgnored() {
		schedule.takeDue("a", new String[] { "2026", "2026-11", "2026-11-15", "2026-WEEK-51" });
		String[] day2 = { "2026", "2026-11", "2026-11-16", "2026-WEEK-51" };
		schedule.takeDue("a", day2);
		schedule.onFailed("a", 2, "2026-11-15");
		assertArrayEquals(new boolean[] { false, false, false, false },
			schedule.takeDue("a", day2));
	}
}
