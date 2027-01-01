/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.List;

import freenet.keys.FreenetURI;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;

/** An {@link EditionFetcher} which records the fetches; the test answers them. */
final class FakeEditionFetcher implements EditionFetcher {

	static final class Fetch {
		final FreenetURI requestURI;
		final String room;
		final long edition;
		final Callback callback;
		boolean cancelled = false;

		Fetch(FreenetURI requestURI, String room, long edition, Callback callback) {
			this.requestURI = requestURI;
			this.room = room;
			this.edition = edition;
			this.callback = callback;
		}
	}

	final List<Fetch> fetches = new ArrayList<Fetch>();

	@Override public Cancellable fetch(FreenetURI identityRequestURI, String room, long edition,
			Callback callback) {
		final Fetch fetch = new Fetch(identityRequestURI, room, edition, callback);
		fetches.add(fetch);
		return new Cancellable() {
			@Override public void cancel() {
				fetch.cancelled = true;
			}
		};
	}

	@Override public Cancellable fetchLocally(FreenetURI identityRequestURI, String room,
			long edition, Callback callback) {
		throw new AssertionError("The publishing side requests its own editions");
	}

	Fetch last() {
		if(fetches.isEmpty())
			throw new AssertionError("No fetch");
		return fetches.get(fetches.size() - 1);
	}
}
