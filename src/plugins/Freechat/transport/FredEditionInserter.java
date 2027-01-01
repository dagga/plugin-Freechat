/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import static java.util.concurrent.TimeUnit.MINUTES;

import java.net.MalformedURLException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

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
 * after every edition. {@link FredLatestEditionLookup} needs them: without them, a lookup of a
 * member which the node never read searches from edition 0, while a member present for a month
 * has thousands of editions. So this inserter inserts the date hints of fred's format,
 * {@code freechat-<room>-DATEHINT-<period>}, for the year, month, week and day:
 * <ul>
 * <li>only after a presence edition, never after an edition with messages: the time of a hint
 * must not tell when the member was typing;</li>
 * <li>after a random delay of 0 to {@link #MAX_DATE_HINT_DELAY_MILLIS}: the DAY hint marks the
 * first edition after the node's clock passed 00:00 UTC, and without the delay an observer
 * watching a room around midnight would learn the clock skew of the node, which section 7.1
 * hides by rounding the times to the minute;</li>
 * <li>only for the periods which have no hint yet ({@link DateHintSchedule}): at most four small
 * SSK inserts on the first presence edition of a day, none on the others;</li>
 * <li>as bulk inserts of low priority, since nobody waits for them. Their failures are only
 * logged.</li>
 * </ul>
 * Those of an identity which stops publishing are cancelled, see
 * {@link #cancelDateHints(FreenetURI)}: a bulk insert may last long enough to run beside the
 * editions of the next identity.
 *
 * The hints still tell, per room, on which UTC days a member was present: doc/protocol.md section
 * 7.3.
 */
final class FredEditionInserter implements EditionInserter {

	/** The priority of the inserts of date hints. */
	static final short DATE_HINT_PRIORITY = RequestStarter.UPDATE_PRIORITY_CLASS;

	/** The longest random delay between a presence edition and its date hints. */
	static final long MAX_DATE_HINT_DELAY_MILLIS = MINUTES.toMillis(10);

	private final FredNode node;

	private final RequestSet requests;

	/** For the delays of the date hints, which must not be predictable. */
	private final Random random;

	private final DateHintSchedule dateHints = new DateHintSchedule();

	/** The date hints of an own identity since it started publishing. */
	private static final class Publication {
		/** Whether the identity stopped publishing. Guarded by this. */
		boolean stopped = false;
		/** Its hints which wait or are being inserted. Guarded by this. */
		final Set<FredRequest> hints = new HashSet<FredRequest>();

		synchronized void remove(FredRequest hint) {
			hints.remove(hint);
		}
	}

	/** The identities which publish, by the routing key of their insert URI. Guarded by itself. */
	private final Map<ByteBuffer, Publication> publications =
		new HashMap<ByteBuffer, Publication>();

	FredEditionInserter(FredNode node, RequestSet requests, Random random) {
		this.node = node;
		this.requests = requests;
		this.random = random;
	}

	@Override
	public Cancellable insert(FreenetURI identityInsertURI, String room, long edition,
			byte[] data, boolean isPresenceEdition, Callback callback) {
		if(callback == null)
			throw new NullPointerException("callback");
		if(data.length > MAX_EDITION_SIZE) {
			throw new IllegalArgumentException("An edition must fit in one SSK block: "
				+ data.length + " bytes > " + MAX_EDITION_SIZE);
		}
		FreenetURI insertURI = RoomKeys.editionInsertURI(identityInsertURI, room, edition);
		Request request = new Request(identityInsertURI, room, edition, isPresenceEdition,
			callback);
		try {
			request.started(node.insert(newInsertBlock(insertURI, data), newInsertContext(),
				FredRequest.PRIORITY, request));
		} catch(InsertException e) {
			request.onFailure(e, null);
		}
		return request;
	}

	private Publication publicationOf(FreenetURI identityInsertURI) {
		ByteBuffer key = ByteBuffer.wrap(identityInsertURI.getRoutingKey());
		synchronized(publications) {
			Publication publication = publications.get(key);
			if(publication == null) {
				publication = new Publication();
				publications.put(key, publication);
			}
			return publication;
		}
	}

	@Override
	public void cancelDateHints(FreenetURI identityInsertURI) {
		Publication publication;
		synchronized(publications) {
			publication = publications.remove(ByteBuffer.wrap(identityInsertURI.getRoutingKey()));
		}
		if(publication == null)
			return;
		List<FredRequest> toCancel;
		synchronized(publication) {
			publication.stopped = true;
			toCancel = new ArrayList<FredRequest>(publication.hints);
			publication.hints.clear();
		}
		for(FredRequest hint : toCancel)
			hint.cancel();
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

	/**
	 * Schedules the inserts of the date hints which are due for this room USK, after a random
	 * delay, see the class documentation. The hints and their data are those of the time of the
	 * edition, even if a period ends during the delay.
	 */
	private void scheduleDateHints(FreenetURI identityInsertURI, String room, long edition,
			Publication publication) {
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
		long delay = (long) (random.nextDouble() * MAX_DATE_HINT_DELAY_MILLIS);
		DelayedDateHints hints;
		synchronized(publication) {
			if(publication.stopped)
				return;
			boolean[] due = dateHints.takeDue(uskID, periods);
			boolean anyDue = false;
			for(boolean d : due)
				anyDue |= d;
			if(!anyDue)
				return;
			try {
				// In the order of USKDateHint.Type.values(), as the periods.
				hints = new DelayedDateHints(publication, uskID, periods, due,
					hint.getInsertURIs(usk),
					hint.getData(edition).getBytes(StandardCharsets.UTF_8));
			} catch(IllegalStateException e) {
				return; // Terminated
			}
			publication.hints.add(hints);
		}
		hints.started(node.schedule(hints, delay));
	}

	/** The date hints of a presence edition, waiting for their random delay. */
	private final class DelayedDateHints extends FredRequest implements Runnable {

		private final Publication publication;

		private final String uskID;

		private final String[] periods;

		private final boolean[] due;

		private final FreenetURI[] uris;

		private final byte[] data;

		DelayedDateHints(Publication publication, String uskID, String[] periods, boolean[] due,
				FreenetURI[] uris, byte[] data) {
			super(requests);
			this.publication = publication;
			this.uskID = uskID;
			this.periods = periods;
			this.due = due;
			this.uris = uris;
			this.data = data;
		}

		@Override
		public void run() {
			if(!finish())
				return; // Terminated, or the identity stopped publishing
			publication.remove(this);
			for(int i = 0; i < uris.length; i++) {
				if(!due[i])
					continue;
				DateHintInsert insert;
				synchronized(publication) {
					if(publication.stopped) {
						dateHints.onFailed(uskID, i, periods[i]);
						continue;
					}
					try {
						insert = new DateHintInsert(publication, uskID, i, periods[i]);
					} catch(IllegalStateException e) {
						return; // Terminated
					}
					publication.hints.add(insert);
				}
				try {
					insert.started(node.insert(newInsertBlock(uris[i], data), newInsertContext(),
						DATE_HINT_PRIORITY, insert));
				} catch(InsertException e) {
					insert.onFailure(e, null);
				}
			}
		}

		@Override
		void onCancelledByFreechat() {
			for(int i = 0; i < periods.length; i++) {
				if(due[i])
					dateHints.onFailed(uskID, i, periods[i]);
			}
		}
	}

	/** The insert of an edition. */
	private final class Request extends FredRequest implements ClientPutCallback {

		private final FreenetURI identityInsertURI;

		private final String room;

		private final long edition;

		private final boolean isPresenceEdition;

		private final Publication publication;

		private final Callback callback;

		Request(FreenetURI identityInsertURI, String room, long edition,
				boolean isPresenceEdition, Callback callback) {
			super(requests);
			this.identityInsertURI = identityInsertURI;
			this.room = room;
			this.edition = edition;
			this.isPresenceEdition = isPresenceEdition;
			this.publication = publicationOf(identityInsertURI);
			this.callback = callback;
		}

		@Override
		public void onSuccess(BaseClientPutter state) {
			if(!finish())
				return;
			Logger.normal(this, "Inserted edition " + edition + " in room " + room);
			callback.onInserted(node.currentTimeMillis());
			if(isPresenceEdition)
				scheduleDateHints(identityInsertURI, room, edition, publication);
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

		private final Publication publication;

		private final String uskID;

		private final int type;

		private final String period;

		DateHintInsert(Publication publication, String uskID, int type, String period) {
			super(requests);
			this.publication = publication;
			this.uskID = uskID;
			this.type = type;
			this.period = period;
		}

		@Override
		public void onSuccess(BaseClientPutter state) {
			if(!finish())
				return;
			publication.remove(this);
			if(Logger.shouldLog(Logger.LogLevel.MINOR, this))
				Logger.minor(this, "Inserted the date hint " + period + " of " + uskID);
		}

		@Override
		public void onFailure(InsertException e, BaseClientPutter state) {
			if(!finish())
				return;
			publication.remove(this);
			// A collision means that the hint of this period exists: inserted before a restart.
			if(FredFailures.toFailure(e).getKind() == TransportFailure.Kind.COLLISION)
				return;
			dateHints.onFailed(uskID, type, period);
			Logger.normal(this, "Inserting the date hint " + period + " of " + uskID
				+ " failed: " + e.getMessage());
		}

		@Override
		void onCancelledByFreechat() {
			dateHints.onFailed(uskID, type, period);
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
