/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.List;

import freenet.keys.FreenetURI;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.InvalidEditionException;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionInserter;
import plugins.Freechat.transport.TransportFailure;

/** An {@link EditionInserter} which records the inserts; the test ends them. */
final class FakeEditionInserter implements EditionInserter {

	/** 2100-01-01 UTC, in seconds: no time of an edition is replaced at decoding. */
	private static final long FAR_FUTURE = 4102444800L;

	static final class Insert {
		final FreenetURI insertURI;
		final String room;
		final long edition;
		final byte[] data;
		final boolean presenceEdition;
		final Callback callback;
		boolean cancelled = false;
		boolean ended = false;

		Insert(FreenetURI insertURI, String room, long edition, byte[] data,
				boolean presenceEdition, Callback callback) {
			this.insertURI = insertURI;
			this.room = room;
			this.edition = edition;
			this.data = data;
			this.presenceEdition = presenceEdition;
			this.callback = callback;
		}

		/** What the edition holds, as a reader decodes it. */
		Edition decode() {
			try {
				return EditionDecoder.decode(data, RoomName.parse(room), FAR_FUTURE);
			} catch(InvalidEditionException e) {
				throw new AssertionError(e);
			}
		}

		void succeed(long timeMillis) {
			end();
			callback.onInserted(timeMillis);
		}

		void fail(TransportFailure.Kind kind) {
			end();
			callback.onFailed(new TransportFailure(kind, "test"));
		}

		private void end() {
			if(ended || cancelled)
				throw new AssertionError("Insert already ended or cancelled");
			ended = true;
		}
	}

	final List<Insert> inserts = new ArrayList<Insert>();

	/** The identities given to {@link #cancelDateHints(FreenetURI)}. */
	final List<FreenetURI> dateHintsCancelled = new ArrayList<FreenetURI>();

	/** If set, thrown by the next insert() instead of inserting. */
	RuntimeException refusal;

	@Override public Cancellable insert(FreenetURI identityInsertURI, String room, long edition,
			byte[] data, boolean isPresenceEdition, Callback callback) {
		if(refusal != null) {
			RuntimeException e = refusal;
			refusal = null;
			throw e;
		}
		if(data.length > MAX_EDITION_SIZE)
			throw new IllegalArgumentException("Too large: " + data.length);
		final Insert insert = new Insert(identityInsertURI, room, edition, data,
			isPresenceEdition, callback);
		inserts.add(insert);
		return new Cancellable() {
			@Override public void cancel() {
				insert.cancelled = true;
			}
		};
	}

	@Override public void cancelDateHints(FreenetURI identityInsertURI) {
		dateHintsCancelled.add(identityInsertURI);
	}

	/** The inserts which neither ended nor were cancelled. */
	List<Insert> running() {
		List<Insert> running = new ArrayList<Insert>();
		for(Insert insert : inserts)
			if(!insert.ended && !insert.cancelled)
				running.add(insert);
		return running;
	}

	Insert last() {
		if(inserts.isEmpty())
			throw new AssertionError("No insert");
		return inserts.get(inserts.size() - 1);
	}
}
