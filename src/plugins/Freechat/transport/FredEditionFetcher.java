/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.io.IOException;

import freenet.client.FetchContext;
import freenet.client.FetchException;
import freenet.client.FetchResult;
import freenet.client.async.ClientContext;
import freenet.client.async.ClientGetCallback;
import freenet.client.async.ClientGetter;
import freenet.keys.FreenetURI;
import freenet.node.RequestClient;
import freenet.support.Logger;
import freenet.support.io.ResumeFailedException;

/**
 * {@link EditionFetcher} with fred: one real time request of the SSK block of the edition, or a
 * look in the datastore only.
 */
final class FredEditionFetcher implements EditionFetcher {

	/**
	 * Retries of a request after its first try. None: an edition which does not exist yet must
	 * fail at once, and the room engine requests it again on its own schedule (doc/protocol.md
	 * section 6). With more retries fred would also queue the request for its cooldown of 30 min
	 * after the third try (RequestScheduler.COOLDOWN_RETRIES), and a request which is still
	 * waiting would not report anything meanwhile.
	 */
	static final int MAX_RETRIES = 0;

	private final FredNode node;

	private final RequestSet requests;

	FredEditionFetcher(FredNode node, RequestSet requests) {
		this.node = node;
		this.requests = requests;
	}

	@Override
	public Cancellable fetch(FreenetURI identityRequestURI, String room, long edition,
			Callback callback) {
		return fetchKey(RoomKeys.editionRequestURI(identityRequestURI, room, edition), edition,
			callback);
	}

	@Override
	public Cancellable fetchLocally(FreenetURI identityRequestURI, String room, long edition,
			Callback callback) {
		FetchContext context = newFetchContext();
		// Fred then ends the request with DATA_NOT_FOUND once the block is not in the datastore,
		// instead of passing it on to the scheduler of the network requests.
		context.localRequestOnly = true;
		return fetchKey(RoomKeys.editionRequestURI(identityRequestURI, room, edition), edition,
			context, callback);
	}

	/**
	 * Requests any SSK of at most {@link #MAX_EDITION_SIZE} bytes as an edition: an edition, or a
	 * date hint for {@link FredLatestEditionLookup}.
	 *
	 * @param edition Only given back to the callback.
	 * @throws IllegalStateException If the transport was terminated.
	 */
	Cancellable fetchKey(FreenetURI uri, long edition, Callback callback) {
		return fetchKey(uri, edition, newFetchContext(), callback);
	}

	private Cancellable fetchKey(FreenetURI uri, long edition, FetchContext context,
			Callback callback) {
		if(callback == null)
			throw new NullPointerException("callback");
		Request request = new Request(uri, edition, callback);
		try {
			request.started(node.fetch(uri, context, FredRequest.PRIORITY, request));
		} catch(FetchException e) {
			request.onFailure(e, null);
		}
		return request;
	}

	/**
	 * @return The context of a request of one edition: a single SSK block of at most
	 *     {@link #MAX_EDITION_SIZE} bytes once decompressed, tried once.
	 */
	FetchContext newFetchContext() {
		FetchContext context = node.newFetchContext();
		// The output limit also bounds the decompression of the block: fred stops decompressing
		// past it and fails with TOO_BIG.
		context.maxOutputLength = MAX_EDITION_SIZE;
		context.maxTempLength = MAX_EDITION_SIZE;
		context.maxNonSplitfileRetries = MAX_RETRIES;
		// Without redirects nor splitfiles, fred fetches the SSK with a SimpleSingleFileFetcher,
		// which fails with INVALID_METADATA if the block is a redirect: an edition is never one.
		context.followRedirects = false;
		context.allowSplitfiles = false;
		context.maxArchiveLevels = 0;
		context.filterData = false;
		// The datastore must be read: it holds the editions which ULPR offered since the last
		// request.
		context.ignoreStore = false;
		context.localRequestOnly = false;
		return context;
	}

	private final class Request extends FredRequest implements ClientGetCallback {

		private final FreenetURI uri;

		private final long edition;

		private final Callback callback;

		Request(FreenetURI uri, long edition, Callback callback) {
			super(requests);
			this.uri = uri;
			this.edition = edition;
			this.callback = callback;
		}

		@Override
		public void onSuccess(FetchResult result, ClientGetter state) {
			byte[] data = null;
			TransportFailure failure = null;
			try {
				data = result.asByteArray();
				// Fred enforces the limit already, see newFetchContext().
				if(data.length > MAX_EDITION_SIZE) {
					failure = new TransportFailure(TransportFailure.Kind.FATAL,
						"Edition too big: " + data.length + " bytes");
				}
			} catch(IOException e) {
				failure = new TransportFailure(TransportFailure.Kind.FATAL,
					"Reading the fetched data failed: " + e);
			} finally {
				result.asBucket().free();
			}
			if(!finish())
				return;
			if(failure != null) {
				Logger.warning(this, "Fetching " + uri + " failed: " + failure);
				callback.onFailed(edition, failure);
			} else
				callback.onFetched(edition, data);
		}

		@Override
		public void onFailure(FetchException e, ClientGetter state) {
			if(!finish())
				return; // Cancelled by Freechat
			if(FredFailures.isNotFound(e)) {
				if(Logger.shouldLog(Logger.LogLevel.MINOR, this))
					Logger.minor(this, "Not found: " + uri + ": " + e.getMessage());
				callback.onNotFound(edition);
				return;
			}
			TransportFailure failure = FredFailures.toFailure(e);
			if(failure.isTransient())
				Logger.normal(this, "Fetching " + uri + " failed, transient: " + e.getMessage());
			else
				Logger.warning(this, "Fetching " + uri + " failed: " + e.getMessage());
			callback.onFailed(edition, failure);
		}

		@Override
		public RequestClient getRequestClient() {
			return REAL_TIME_CLIENT;
		}

		@Override
		public void onResume(ClientContext context) throws ResumeFailedException {
			throw new ResumeFailedException("The requests of Freechat are not persistent");
		}
	}
}
