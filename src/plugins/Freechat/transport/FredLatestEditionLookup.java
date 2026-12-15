/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.net.MalformedURLException;

import freenet.client.FetchContext;
import freenet.client.async.ClientContext;
import freenet.client.async.USKFetcherCallback;
import freenet.keys.FreenetURI;
import freenet.keys.USK;
import freenet.support.Logger;

/**
 * {@link LatestEditionLookup} with fred's USK search: a one-shot, real time {@code USKFetcher}
 * started through {@code USKManager.getFetcher()}, as Freetalk's checks of identities which did
 * not post recently.
 *
 * The fetcher of fred 1507 first requests the date hints of the USK for the current day, week,
 * month and year (inserted by {@link FredEditionInserter}), then the editions after the latest
 * one known, and random ones further on, until 3 consecutive editions are missing. It reports the
 * latest edition found once, at its end, or that it found none. It updates the node's USKManager
 * as it finds editions, so on timeout the latest edition found so far is still known.
 *
 * A USK request with a negative edition would do the same search, but would then fetch the data
 * and could follow a redirect: the transport fetches the data itself, as a single SSK.
 */
final class FredLatestEditionLookup implements LatestEditionLookup {

	private final FredNode node;

	FredLatestEditionLookup(FredNode node) {
		this.node = node;
	}

	@Override
	public Cancellable lookUp(FreenetURI identityRequestURI, String room, long fromEdition,
			long timeoutMillis, Callback callback) {
		if(callback == null)
			throw new NullPointerException("callback");
		if(timeoutMillis <= 0)
			throw new IllegalArgumentException("Timeout not positive: " + timeoutMillis);
		USK usk;
		try {
			usk = USK.create(RoomKeys.roomUSK(identityRequestURI, room, fromEdition));
		} catch(MalformedURLException e) {
			throw new IllegalArgumentException("Not the request URI of a WoT identity: "
				+ identityRequestURI, e);
		}
		Lookup lookup = new Lookup(usk, callback);
		lookup.timeout = node.schedule(new Runnable() {
			@Override public void run() {
				lookup.onTimeout();
			}
		}, timeoutMillis);
		lookup.started(node.lookUp(usk, newFetchContext(), true, lookup));
		return lookup;
	}

	/** @return The context of the requests of the lookup: fred's defaults, with date hints. */
	FetchContext newFetchContext() {
		FetchContext context = node.newFetchContext();
		// The date hints are what makes a lookup from edition 0 fast, see the class documentation.
		context.ignoreUSKDatehints = false;
		context.ignoreStore = false;
		context.localRequestOnly = false;
		return context;
	}

	private final class Lookup extends FredRequest implements USKFetcherCallback {

		private final USK usk;

		private final Callback callback;

		/** Set before the lookup starts. */
		volatile Cancellable timeout;

		Lookup(USK usk, Callback callback) {
			this.usk = usk;
			this.callback = callback;
		}

		void onTimeout() {
			if(!finish())
				return;
			stopFredRequest();
			long latest = node.latestKnownEdition(usk);
			Logger.normal(this, "Lookup of " + usk + " timed out, latest known edition: " + latest);
			callback.onTimedOut(latest);
		}

		@Override
		void onCancelledByFreechat() {
			timeout.cancel();
		}

		@Override
		public void onFoundEdition(long edition, USK key, ClientContext context, boolean metadata,
				short codec, byte[] data, boolean newKnownGood, boolean newSlotToo) {
			if(!finish())
				return;
			timeout.cancel();
			// The fetcher may report what the node knew already, which can be older.
			if(edition >= usk.suggestedEdition)
				callback.onFound(edition);
			else
				callback.onNoneFound();
		}

		/** The lookup found no edition. */
		@Override
		public void onFailure(ClientContext context) {
			if(!finish())
				return;
			timeout.cancel();
			callback.onNoneFound();
		}

		/** Fred stopped the lookup, for example at shutdown. */
		@Override
		public void onCancelled(ClientContext context) {
			if(!finish())
				return; // Cancelled by Freechat, or timed out
			timeout.cancel();
			callback.onTimedOut(node.latestKnownEdition(usk));
		}

		@Override
		public short getPollingPriorityNormal() {
			return PRIORITY;
		}

		@Override
		public short getPollingPriorityProgress() {
			return PRIORITY;
		}
	}
}
