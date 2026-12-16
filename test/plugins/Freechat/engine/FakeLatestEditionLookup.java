/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.List;

import freenet.keys.FreenetURI;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.LatestEditionLookup;

/** A {@link LatestEditionLookup} which records the lookups; the test answers them. */
final class FakeLatestEditionLookup implements LatestEditionLookup {

	static final class Lookup {
		final FreenetURI requestURI;
		final String room;
		final long fromEdition;
		final long timeoutMillis;
		final Callback callback;
		boolean cancelled = false;

		Lookup(FreenetURI requestURI, String room, long fromEdition, long timeoutMillis,
				Callback callback) {
			this.requestURI = requestURI;
			this.room = room;
			this.fromEdition = fromEdition;
			this.timeoutMillis = timeoutMillis;
			this.callback = callback;
		}
	}

	final List<Lookup> lookups = new ArrayList<Lookup>();

	@Override public Cancellable lookUp(FreenetURI identityRequestURI, String room,
			long fromEdition, long timeoutMillis, Callback callback) {
		final Lookup lookup = new Lookup(identityRequestURI, room, fromEdition, timeoutMillis,
			callback);
		lookups.add(lookup);
		return new Cancellable() {
			@Override public void cancel() {
				lookup.cancelled = true;
			}
		};
	}

	Lookup last() {
		if(lookups.isEmpty())
			throw new AssertionError("No lookup");
		return lookups.get(lookups.size() - 1);
	}
}
