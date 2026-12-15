/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.util.ArrayList;
import java.util.List;

import freenet.client.FetchContext;
import freenet.client.FetchException;
import freenet.client.HighLevelSimpleClientImpl;
import freenet.client.InsertBlock;
import freenet.client.InsertContext;
import freenet.client.InsertException;
import freenet.client.async.ClientGetCallback;
import freenet.client.async.ClientPutCallback;
import freenet.client.async.USKFetcherCallback;
import freenet.client.events.SimpleEventProducer;
import freenet.keys.FreenetURI;
import freenet.keys.USK;
import freenet.support.io.ArrayBucketFactory;

/**
 * A {@link FredNode} without a node: it records what the transport starts, and lets the tests
 * call fred's callbacks themselves.
 */
final class FakeFredNode implements FredNode {

	/** Something started in the fake node, which records whether it was cancelled. */
	static class Started implements Cancellable {
		final short priority;
		int cancelCount = 0;

		Started(short priority) {
			this.priority = priority;
		}

		@Override public void cancel() {
			cancelCount++;
		}
	}

	static final class Fetch extends Started {
		final FreenetURI uri;
		final FetchContext context;
		final ClientGetCallback callback;

		Fetch(FreenetURI uri, FetchContext context, short priority, ClientGetCallback callback) {
			super(priority);
			this.uri = uri;
			this.context = context;
			this.callback = callback;
		}
	}

	static final class Insert extends Started {
		final InsertBlock block;
		final InsertContext context;
		final ClientPutCallback callback;

		Insert(InsertBlock block, InsertContext context, short priority,
				ClientPutCallback callback) {
			super(priority);
			this.block = block;
			this.context = context;
			this.callback = callback;
		}
	}

	static final class Lookup extends Started {
		final USK usk;
		final FetchContext context;
		final boolean realTime;
		final USKFetcherCallback callback;

		Lookup(USK usk, FetchContext context, boolean realTime, USKFetcherCallback callback) {
			super(callback.getPollingPriorityNormal());
			this.usk = usk;
			this.context = context;
			this.realTime = realTime;
			this.callback = callback;
		}
	}

	static final class Job extends Started {
		final Runnable job;
		final long delayMillis;

		Job(Runnable job, long delayMillis) {
			super((short) 0);
			this.job = job;
			this.delayMillis = delayMillis;
		}
	}

	final List<Fetch> fetches = new ArrayList<Fetch>();
	final List<Insert> inserts = new ArrayList<Insert>();
	final List<Lookup> lookups = new ArrayList<Lookup>();
	final List<Job> jobs = new ArrayList<Job>();

	long now = 1797199200000L;
	long latestKnownEdition = -1;

	/** If set, {@link #fetch} throws it instead of starting the fetch. */
	FetchException fetchRefusal = null;

	/** If set, {@link #insert} throws it instead of starting the insert. */
	InsertException insertRefusal = null;

	@Override
	public FetchContext newFetchContext() {
		return HighLevelSimpleClientImpl.makeDefaultFetchContext(Long.MAX_VALUE, Long.MAX_VALUE,
			new ArrayBucketFactory(), new SimpleEventProducer());
	}

	@Override
	public InsertContext newInsertContext() {
		return HighLevelSimpleClientImpl.makeDefaultInsertContext(new ArrayBucketFactory(),
			new SimpleEventProducer());
	}

	@Override
	public Cancellable fetch(FreenetURI uri, FetchContext context, short priority,
			ClientGetCallback callback) throws FetchException {
		if(fetchRefusal != null)
			throw fetchRefusal;
		Fetch fetch = new Fetch(uri, context, priority, callback);
		fetches.add(fetch);
		return fetch;
	}

	@Override
	public Cancellable insert(InsertBlock block, InsertContext context, short priority,
			ClientPutCallback callback) throws InsertException {
		if(insertRefusal != null)
			throw insertRefusal;
		Insert insert = new Insert(block, context, priority, callback);
		inserts.add(insert);
		return insert;
	}

	@Override
	public Cancellable lookUp(USK usk, FetchContext context, boolean realTime,
			USKFetcherCallback callback) {
		Lookup lookup = new Lookup(usk, context, realTime, callback);
		lookups.add(lookup);
		return lookup;
	}

	@Override
	public long latestKnownEdition(USK usk) {
		return latestKnownEdition;
	}

	@Override
	public Cancellable schedule(Runnable job, long delayMillis) {
		Job j = new Job(job, delayMillis);
		jobs.add(j);
		return j;
	}

	@Override
	public long currentTimeMillis() {
		return now;
	}
}
