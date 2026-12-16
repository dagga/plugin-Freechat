/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.util.HashMap;
import java.util.Map;

/**
 * Remembers which date hints of each room USK were inserted, so that {@link FredEditionInserter}
 * inserts each hint once per period rather than after every edition as fred's USKInserter does.
 *
 * A date hint is an SSK, named after a period (year, month, week or day), which holds the number
 * of an edition inserted in that period. An SSK cannot be replaced: the first hint of a period
 * stays, and any later insert to it collides. One insert per period is therefore all that is
 * useful. The schedule lives in memory only: after a restart the hints of the current periods
 * are inserted once more, and collide if they existed.
 */
final class DateHintSchedule {

	/** The periods of the hints last inserted, per room USK, by type. */
	private final Map<String, String[]> periodsByUSK = new HashMap<String, String[]>();

	/**
	 * Tells which hints to insert now, and records them as inserted.
	 *
	 * @param usk Identifies the room USK of an own identity.
	 * @param periods The current period of each type of hint, as fred names them.
	 * @return For each type, whether its hint must be inserted: its period changed since the last
	 *     one inserted, or none was inserted yet.
	 */
	synchronized boolean[] takeDue(String usk, String[] periods) {
		String[] inserted = periodsByUSK.get(usk);
		if(inserted == null || inserted.length != periods.length) {
			inserted = new String[periods.length];
			periodsByUSK.put(usk, inserted);
		}
		boolean[] due = new boolean[periods.length];
		for(int i = 0; i < periods.length; i++) {
			if(!periods[i].equals(inserted[i])) {
				due[i] = true;
				inserted[i] = periods[i];
			}
		}
		return due;
	}

	/**
	 * Forgets a hint whose insert failed and may succeed later, so that the next edition inserts it
	 * again. Does nothing if a later period was recorded meanwhile.
	 */
	synchronized void onFailed(String usk, int type, String period) {
		String[] inserted = periodsByUSK.get(usk);
		if(inserted != null && type < inserted.length && period.equals(inserted[type]))
			inserted[type] = null;
	}
}
