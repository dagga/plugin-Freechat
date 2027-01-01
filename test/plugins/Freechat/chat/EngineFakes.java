/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;

import freenet.crypt.DummyRandomSource;
import freenet.keys.FreenetURI;
import freenet.keys.InsertableClientSSK;
import freenet.support.Base64;
import plugins.Freechat.protocol.Edition;
import plugins.Freechat.protocol.EditionDecoder;
import plugins.Freechat.protocol.InvalidEditionException;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.EditionInserter;
import plugins.Freechat.transport.LatestEditionLookup;
import plugins.Freechat.transport.TransportFailure;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.OwnIdentity;
import plugins.Freechat.wot.WoTClient;
import plugins.Freechat.wot.WoTException;

/**
 * The fakes of the transport and of WoT for the tests of {@link ChatEngine}. The fakes of the
 * engine's own tests are package-private there. Thread-safe, so that a test can also run the
 * engine on a real executor.
 */
final class EngineFakes {

	private EngineFakes() {}

	/** A WoT identity with real keys, whose ID is the Base64 of its routing key as in WoT. */
	static final class Member {
		final String name;
		final FreenetURI requestURI;
		final FreenetURI insertURI;
		final String id;

		Member(String name, long seed) {
			this.name = name;
			InsertableClientSSK key =
				InsertableClientSSK.createRandom(new DummyRandomSource(seed), "WebOfTrust");
			requestURI = key.getURI().setKeyType("USK").setSuggestedEdition(0);
			insertURI = key.getInsertURI().setKeyType("USK").setSuggestedEdition(0);
			id = Base64.encode(requestURI.getRoutingKey());
		}

		/** As WoT gives it when it is an own identity of the node. */
		OwnIdentity own(boolean freechatContext) {
			return new OwnIdentity(id, name, requestURI, insertURI, freechatContext
				? Arrays.asList(WoTClient.CONTEXT) : Collections.<String>emptyList());
		}

		/** As WoT gives it to the view identity, with the given nickname. */
		Identity identity(String viewID, String nickname) {
			return new Identity(id, nickname, requestURI, Arrays.asList(WoTClient.CONTEXT),
				false, viewID, 10);
		}

		Identity identity(String viewID) {
			return identity(viewID, name);
		}
	}

	/** A {@link Random} whose {@link #nextInt(int)} returns the same fraction of its bound: 0
	 *  gives the shortest delays. */
	static final class ControlledRandom extends Random {
		private static final long serialVersionUID = 1L;
		volatile double fraction = 0;

		@Override public int nextInt(int bound) {
			return (int) Math.round(fraction * (bound - 1));
		}
	}

	/** A request of the fake transport. */
	static class Request implements Cancellable {
		final FreenetURI uri;
		final String room;
		final long edition;
		volatile boolean cancelled = false;
		volatile boolean ended = false;

		Request(FreenetURI uri, String room, long edition) {
			this.uri = uri;
			this.room = room;
			this.edition = edition;
		}

		@Override public void cancel() {
			cancelled = true;
		}

		boolean isPending() {
			return !cancelled && !ended;
		}

		void end() {
			if(!isPending())
				throw new AssertionError("Already ended or cancelled");
			ended = true;
		}
	}

	static final class Insert extends Request {
		final byte[] data;
		final EditionInserter.Callback callback;

		Insert(FreenetURI uri, String room, long edition, byte[] data,
				EditionInserter.Callback callback) {
			super(uri, room, edition);
			this.data = data;
			this.callback = callback;
		}

		Edition decode() {
			try {
				return EditionDecoder.decode(data, RoomName.parse(room), 4102444800L);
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
	}

	static final class Fetch extends Request {
		final EditionFetcher.Callback callback;

		Fetch(FreenetURI uri, String room, long edition, EditionFetcher.Callback callback) {
			super(uri, room, edition);
			this.callback = callback;
		}

		void fetched(byte[] data) {
			end();
			callback.onFetched(edition, data);
		}

		void notFound() {
			end();
			callback.onNotFound(edition);
		}

		void failed(TransportFailure.Kind kind) {
			end();
			callback.onFailed(edition, new TransportFailure(kind, "test"));
		}
	}

	static final class Lookup extends Request {
		final LatestEditionLookup.Callback callback;

		Lookup(FreenetURI uri, String room, long edition, LatestEditionLookup.Callback callback) {
			super(uri, room, edition);
			this.callback = callback;
		}

		void found(long latest) {
			end();
			callback.onFound(latest);
		}

		void noneFound() {
			end();
			callback.onNoneFound();
		}
	}

	/** The three parts of the transport, which record their requests. */
	static final class Transport implements EditionInserter, EditionFetcher,
			LatestEditionLookup {
		final List<Insert> inserts = Collections.synchronizedList(new ArrayList<Insert>());
		final List<Fetch> fetches = Collections.synchronizedList(new ArrayList<Fetch>());
		final List<Lookup> lookups = Collections.synchronizedList(new ArrayList<Lookup>());

		@Override public Cancellable insert(FreenetURI identityInsertURI, String room,
				long edition, byte[] data, boolean isPresenceEdition,
				EditionInserter.Callback callback) {
			Insert insert = new Insert(identityInsertURI, room, edition, data, callback);
			inserts.add(insert);
			return insert;
		}

		@Override public Cancellable fetch(FreenetURI identityRequestURI, String room,
				long edition, EditionFetcher.Callback callback) {
			Fetch fetch = new Fetch(identityRequestURI, room, edition, callback);
			fetches.add(fetch);
			return fetch;
		}

		/** The looks in the datastore, which the tests leave without an answer. */
		final List<Fetch> localFetches = Collections.synchronizedList(new ArrayList<Fetch>());

		@Override public Cancellable fetchLocally(FreenetURI identityRequestURI, String room,
				long edition, EditionFetcher.Callback callback) {
			Fetch fetch = new Fetch(identityRequestURI, room, edition, callback);
			localFetches.add(fetch);
			return fetch;
		}

		@Override public Cancellable lookUp(FreenetURI identityRequestURI, String room,
				long fromEdition, long timeoutMillis, LatestEditionLookup.Callback callback) {
			Lookup lookup = new Lookup(identityRequestURI, room, fromEdition, callback);
			lookups.add(lookup);
			return lookup;
		}

		/** The pending inserts. */
		List<Insert> runningInserts() {
			return pending(inserts);
		}

		/** The pending fetches of a member. */
		List<Fetch> pendingFetches(FreenetURI uri) {
			return pendingOf(fetches, uri);
		}

		/** The pending lookups of an identity: a member, or an own one which checks its
		 *  counters. */
		List<Lookup> pendingLookups(FreenetURI uri) {
			return pendingOf(lookups, uri);
		}

		/** Every request ended or was cancelled. */
		boolean allStopped() {
			return pending(inserts).isEmpty() && pending(fetches).isEmpty()
				&& pending(localFetches).isEmpty()
				&& pending(lookups).isEmpty();
		}

		private static <T extends Request> List<T> pending(List<T> requests) {
			List<T> result = new ArrayList<T>();
			synchronized(requests) {
				for(T request : requests) {
					if(request.isPending())
						result.add(request);
				}
			}
			return result;
		}

		private static <T extends Request> List<T> pendingOf(List<T> requests,
				FreenetURI uri) {
			List<T> result = new ArrayList<T>();
			for(T request : pending(requests)) {
				if(request.uri.equals(uri))
					result.add(request);
			}
			return result;
		}
	}

	/**
	 * A fake WoT. The own identities and the context are answered at once, unless
	 * {@link #ownFails} is set; the lists of members and the single identities wait for the
	 * test, which completes their futures.
	 */
	static final class Directory implements ChatDirectory {
		final List<OwnIdentity> own = Collections.synchronizedList(new ArrayList<OwnIdentity>());
		volatile boolean ownFails = false;
		/** If set, the requests of the own identities wait in {@link #ownReplies}. */
		volatile boolean ownWaits = false;
		final List<CompletableFuture<List<OwnIdentity>>> ownReplies = Collections
			.synchronizedList(new ArrayList<CompletableFuture<List<OwnIdentity>>>());
		final List<String> contextsAdded = Collections.synchronizedList(new ArrayList<String>());
		/** If set, adding the context fails with it. */
		volatile WoTException.Kind contextFailure;
		final List<String> memberViews = Collections.synchronizedList(new ArrayList<String>());
		final List<CompletableFuture<List<Identity>>> memberReplies = Collections
			.synchronizedList(new ArrayList<CompletableFuture<List<Identity>>>());
		final List<String> identityRequests =
			Collections.synchronizedList(new ArrayList<String>());
		final List<CompletableFuture<Identity>> identityReplies =
			Collections.synchronizedList(new ArrayList<CompletableFuture<Identity>>());

		@Override public CompletableFuture<List<OwnIdentity>> getOwnIdentities() {
			CompletableFuture<List<OwnIdentity>> reply =
				new CompletableFuture<List<OwnIdentity>>();
			if(ownWaits)
				ownReplies.add(reply);
			else if(ownFails)
				reply.completeExceptionally(new WoTException(WoTException.Kind.NOT_LOADED, "no"));
			else
				reply.complete(new ArrayList<OwnIdentity>(own));
			return reply;
		}

		@Override public CompletableFuture<Void> addFreechatContext(String ownIdentityID) {
			contextsAdded.add(ownIdentityID);
			WoTException.Kind failure = contextFailure;
			if(failure != null) {
				CompletableFuture<Void> reply = new CompletableFuture<Void>();
				reply.completeExceptionally(new WoTException(failure, "refused"));
				return reply;
			}
			synchronized(own) {
				for(int i = 0; i < own.size(); i++) {
					OwnIdentity identity = own.get(i);
					if(identity.getID().equals(ownIdentityID)) {
						List<String> contexts = new ArrayList<String>(identity.getContexts());
						contexts.add(WoTClient.CONTEXT);
						own.set(i, new OwnIdentity(identity.getID(), identity.getNickname(),
							identity.getRequestURI(), identity.getInsertURI(), contexts));
					}
				}
			}
			return CompletableFuture.completedFuture(null);
		}

		@Override public CompletableFuture<List<Identity>> getMembers(String viewIdentityID) {
			CompletableFuture<List<Identity>> reply = new CompletableFuture<List<Identity>>();
			memberViews.add(viewIdentityID);
			memberReplies.add(reply);
			return reply;
		}

		@Override public CompletableFuture<Identity> getIdentity(String identityID,
				String viewIdentityID) {
			CompletableFuture<Identity> reply = new CompletableFuture<Identity>();
			identityRequests.add(identityID);
			identityReplies.add(reply);
			return reply;
		}

		CompletableFuture<List<Identity>> lastMemberReply() {
			return memberReplies.get(memberReplies.size() - 1);
		}
	}
}
