/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.net.MalformedURLException;
import java.nio.charset.StandardCharsets;

import freenet.client.InsertBlock;
import freenet.client.InsertContext;
import freenet.client.InsertException;
import freenet.client.async.BaseClientPutter;
import freenet.client.async.ClientContext;
import freenet.client.async.ClientPutCallback;
import freenet.client.async.USKDateHint;
import freenet.keys.FreenetURI;
import freenet.keys.InsertableUSK;
import freenet.node.RequestClient;
import freenet.node.RequestStarter;
import freenet.support.Logger;
import freenet.support.api.Bucket;
import freenet.support.io.ArrayBucket;
import freenet.support.io.ResumeFailedException;

/**
 * {@link EditionInserter} with fred: one real time insert of a single SSK block, at the SSK of
 * the edition, see {@link RoomKeys}.
 *
 * <h3>Date hints</h3>
 * Inserting the SSK directly skips fred's USKInserter, and with it the date hints which it inserts
 * after every edition. {@link LatestEditionLookup} needs them: without them, fred's USK lookup
 * of a member which the node never read searches from edition 0, a few editions at a time, while
 * a member present for a month has thousands. So after an edition is inserted, this inserter
 * inserts the date hints of fred's format, {@code freechat-<room>-DATEHINT-<period>}, but only for
 * the periods which have no hint yet ({@link DateHintSchedule}): at most four small SSK inserts on
 * the first edition of a day, none on the others. They are bulk inserts of low priority, which
 * nobody waits for, and their failures are only logged.
 */
final class FredEditionInserter implements EditionInserter {

	/** The priority of the inserts of date hints. */
	static final short DATE_HINT_PRIORITY = RequestStarter.UPDATE_PRIORITY_CLASS;

	private final FredNode node;

	private final DateHintSchedule dateHints = new DateHintSchedule();

	FredEditionInserter(FredNode node) {
		this.node = node;
	}

	@Override
	public Cancellable insert(FreenetURI identityInsertURI, String room, long edition,
			byte[] data, Callback callback) {
		if(callback == null)
			throw new NullPointerException("callback");
		if(data.length > MAX_EDITION_SIZE) {
			throw new IllegalArgumentException("An edition must fit in one SSK block: "
				+ data.length + " bytes > " + MAX_EDITION_SIZE);
		}
		FreenetURI insertURI = RoomKeys.editionInsertURI(identityInsertURI, room, edition);
		Request request = new Request(identityInsertURI, room, edition, callback);
		try {
			request.started(node.insert(newInsertBlock(insertURI, data), newInsertContext(),
				FredRequest.PRIORITY, request));
		} catch(InsertException e) {
			request.onFailure(e, null);
		}
		return request;
	}

	/**
	 * @return A block of raw data without metadata: fred inserts it as is in one SSK block, since
	 *     it fits. A MIME type would add a metadata block, and with it a CHK.
	 */
	private static InsertBlock newInsertBlock(FreenetURI insertURI, byte[] data) {
		ArrayBucket bucket = new ArrayBucket(data);
		bucket.setReadOnly();
		return new InsertBlock(bucket, null, insertURI);
	}

	/** @return The context of the insert of an edition or of a date hint. */
	InsertContext newInsertContext() {
		InsertContext context = node.newInsertContext();
		// Fred would not compress a block of at most 1024 bytes anyway (SingleFileInserter
		// compresses only data larger than one block): this only makes it explicit.
		context.dontCompress = true;
		context.getCHKOnly = false;
		context.localRequestOnly = false;
		// Only for USK inserts: the date hints are inserted here, see the class documentation.
		context.ignoreUSKDatehints = true;
		// The other settings are fred's defaults, those of the measurement of epic #1: 10 retries,
		// and 2 extra inserts of the block for reliability.
		return context;
	}

	/** Starts the inserts of the date hints which are due for this room USK, see the class
	 *  documentation. */
	private void insertDateHints(FreenetURI identityInsertURI, String room, long edition) {
		InsertableUSK usk;
		try {
			usk = InsertableUSK.createInsertable(
				RoomKeys.roomUSK(identityInsertURI, room, edition), false);
		} catch(MalformedURLException e) {
			Logger.error(this, "Not an insert URI, but the insert of the edition succeeded", e);
			return;
		}
		USKDateHint hint = USKDateHint.now();
		USKDateHint.Type[] types = USKDateHint.Type.values();
		String[] periods = new String[types.length];
		for(int i = 0; i < types.length; i++)
			periods[i] = hint.get(types[i]);
		// The request URI rather than the insert URI identifies the USK in memory and in the log.
		String uskID = usk.getUSK().copy(0).getURI().toString();
		boolean[] due = dateHints.takeDue(uskID, periods);
		// In the order of USKDateHint.Type.values(), as the periods.
		FreenetURI[] uris = hint.getInsertURIs(usk);
		byte[] data = hint.getData(edition).getBytes(StandardCharsets.UTF_8);
		for(int i = 0; i < types.length; i++) {
			if(!due[i])
				continue;
			DateHintInsert insert = new DateHintInsert(uskID, i, periods[i]);
			try {
				insert.started(node.insert(newInsertBlock(uris[i], data), newInsertContext(),
					DATE_HINT_PRIORITY, insert));
			} catch(InsertException e) {
				insert.onFailure(e, null);
			}
		}
	}

	/** The insert of an edition. */
	private final class Request extends FredRequest implements ClientPutCallback {

		private final FreenetURI identityInsertURI;

		private final String room;

		private final long edition;

		private final Callback callback;

		Request(FreenetURI identityInsertURI, String room, long edition, Callback callback) {
			this.identityInsertURI = identityInsertURI;
			this.room = room;
			this.edition = edition;
			this.callback = callback;
		}

		@Override
		public void onSuccess(BaseClientPutter state) {
			if(!finish())
				return;
			Logger.normal(this, "Inserted edition " + edition + " in room " + room);
			callback.onInserted(node.currentTimeMillis());
			insertDateHints(identityInsertURI, room, edition);
		}

		@Override
		public void onFailure(InsertException e, BaseClientPutter state) {
			if(!finish())
				return; // Cancelled by Freechat
			TransportFailure failure = FredFailures.toFailure(e);
			if(failure.isTransient()) {
				Logger.normal(this, "Inserting edition " + edition + " in room " + room
					+ " failed, transient: " + e.getMessage());
			} else {
				Logger.warning(this, "Inserting edition " + edition + " in room " + room
					+ " failed: " + e.getMessage());
			}
			callback.onFailed(failure);
		}

		@Override
		public void onGeneratedURI(FreenetURI uri, BaseClientPutter state) {}

		@Override
		public void onGeneratedMetadata(Bucket metadata, BaseClientPutter state) {
			// Only when the caller asks for metadata rather than an insert, which Freechat never
			// does.
			metadata.free();
		}

		@Override
		public void onFetchable(BaseClientPutter state) {}

		@Override
		public RequestClient getRequestClient() {
			return REAL_TIME_CLIENT;
		}

		@Override
		public void onResume(ClientContext context) throws ResumeFailedException {
			throw new ResumeFailedException("The inserts of Freechat are not persistent");
		}
	}

	/** The insert of a date hint. Nobody waits for it, see the class documentation. */
	private final class DateHintInsert extends FredRequest implements ClientPutCallback {

		private final String uskID;

		private final int type;

		private final String period;

		DateHintInsert(String uskID, int type, String period) {
			this.uskID = uskID;
			this.type = type;
			this.period = period;
		}

		@Override
		public void onSuccess(BaseClientPutter state) {
			if(finish() && Logger.shouldLog(Logger.LogLevel.MINOR, this))
				Logger.minor(this, "Inserted the date hint " + period + " of " + uskID);
		}

		@Override
		public void onFailure(InsertException e, BaseClientPutter state) {
			if(!finish())
				return;
			// A collision means that the hint of this period exists: inserted before a restart.
			if(FredFailures.toFailure(e).getKind() == TransportFailure.Kind.COLLISION)
				return;
			dateHints.onFailed(uskID, type, period);
			Logger.normal(this, "Inserting the date hint " + period + " of " + uskID
				+ " failed: " + e.getMessage());
		}

		@Override
		public void onGeneratedURI(FreenetURI uri, BaseClientPutter state) {}

		@Override
		public void onGeneratedMetadata(Bucket metadata, BaseClientPutter state) {
			metadata.free();
		}

		@Override
		public void onFetchable(BaseClientPutter state) {}

		@Override
		public RequestClient getRequestClient() {
			return BULK_CLIENT;
		}

		@Override
		public void onResume(ClientContext context) throws ResumeFailedException {
			throw new ResumeFailedException("The inserts of Freechat are not persistent");
		}
	}
}
