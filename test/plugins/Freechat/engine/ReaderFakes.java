/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import freenet.crypt.DummyRandomSource;
import freenet.keys.FreenetURI;
import freenet.keys.InsertableClientSSK;
import freenet.support.Base64;
import plugins.Freechat.protocol.RoomName;
import plugins.Freechat.transport.Cancellable;
import plugins.Freechat.transport.EditionFetcher;
import plugins.Freechat.transport.LatestEditionLookup;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.OwnIdentity;
import plugins.Freechat.wot.WoTClient;
import plugins.Freechat.wot.WoTException;

/** The fakes of the transport, of WoT and of the listener for {@link RoomReaderTest}. */
final class ReaderFakes {

	private ReaderFakes() {}

	/** A WoT identity with real keys, and a name for the events. */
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
		OwnIdentity own() {
			return new OwnIdentity(id, name, requestURI, insertURI,
				Arrays.asList(WoTClient.CONTEXT));
		}

		/** As WoT gives it to the view identity, with the given Score. */
		Identity identity(String viewID, int score) {
			return new Identity(id, name, requestURI, Arrays.asList(WoTClient.CONTEXT), false,
				viewID, score);
		}
	}

	/** A request of the fake transport, fetch or lookup. */
	static class Request implements Cancellable {
		final FreenetURI uri;
		final String room;
		final long edition;
		boolean cancelled = false;
		boolean answered = false;

		Request(FreenetURI uri, String room, long edition) {
			this.uri = uri;
			this.room = room;
			this.edition = edition;
		}

		@Override public void cancel() {
			cancelled = true;
		}

		boolean isPending() {
			return !cancelled && !answered;
		}
	}

	static final class Fetch extends Request {
		final EditionFetcher.Callback callback;

		Fetch(FreenetURI uri, String room, long edition, EditionFetcher.Callback callback) {
			super(uri, room, edition);
			this.callback = callback;
		}
	}

	static final class Lookup extends Request {
		final long timeout;
		final LatestEditionLookup.Callback callback;

		Lookup(FreenetURI uri, String room, long edition, long timeout,
				LatestEditionLookup.Callback callback) {
			super(uri, room, edition);
			this.timeout = timeout;
			this.callback = callback;
		}
	}

	static final class Fetcher implements EditionFetcher {
		final List<Fetch> requests = new ArrayList<Fetch>();

		/** If set, every fetch is answered "not found" on the caller's thread, before fetch()
		 *  returns, as fred does when it refuses a request at once. */
		boolean notFoundAtOnce = false;

		@Override public Cancellable fetch(FreenetURI uri, String room, long edition,
				Callback callback) {
			Fetch fetch = new Fetch(uri, room, edition, callback);
			requests.add(fetch);
			if(notFoundAtOnce) {
				fetch.answered = true;
				callback.onNotFound(edition);
			}
			return fetch;
		}

		/** The looks in the datastore, apart from the requests to the network. */
		final List<Fetch> local = new ArrayList<Fetch>();

		@Override public Cancellable fetchLocally(FreenetURI uri, String room, long edition,
				Callback callback) {
			Fetch fetch = new Fetch(uri, room, edition, callback);
			local.add(fetch);
			return fetch;
		}

		List<Fetch> pendingLocal() {
			List<Fetch> pending = new ArrayList<Fetch>();
			for(Fetch fetch : local) {
				if(fetch.isPending())
					pending.add(fetch);
			}
			return pending;
		}

		List<Long> editions(Member member) {
			List<Long> editions = new ArrayList<Long>();
			for(Fetch fetch : requests) {
				if(fetch.uri.equals(member.requestURI))
					editions.add(fetch.edition);
			}
			return editions;
		}

		List<Fetch> pending(Member member, RoomName room) {
			List<Fetch> pending = new ArrayList<Fetch>();
			for(Fetch fetch : requests) {
				if(fetch.isPending() && fetch.uri.equals(member.requestURI)
						&& fetch.room.equals(room.toString()))
					pending.add(fetch);
			}
			return pending;
		}

		List<Fetch> pending() {
			List<Fetch> pending = new ArrayList<Fetch>();
			for(Fetch fetch : requests) {
				if(fetch.isPending())
					pending.add(fetch);
			}
			return pending;
		}
	}

	static final class Lookups implements LatestEditionLookup {
		final List<Lookup> requests = new ArrayList<Lookup>();

		@Override public Cancellable lookUp(FreenetURI uri, String room, long fromEdition,
				long timeout, Callback callback) {
			Lookup lookup = new Lookup(uri, room, fromEdition, timeout, callback);
			requests.add(lookup);
			return lookup;
		}

		List<Lookup> pending(Member member, RoomName room) {
			List<Lookup> pending = new ArrayList<Lookup>();
			for(Lookup lookup : requests) {
				if(lookup.isPending() && lookup.uri.equals(member.requestURI)
						&& lookup.room.equals(room.toString()))
					pending.add(lookup);
			}
			return pending;
		}
	}

	static final class Directory implements MemberDirectory {
		/** The view identity of each request of the members, and its reply. */
		final List<String> memberViews = new ArrayList<String>();
		final List<CompletableFuture<List<Identity>>> memberReplies =
			new ArrayList<CompletableFuture<List<Identity>>>();
		final List<String> identityRequests = new ArrayList<String>();
		final List<CompletableFuture<Identity>> identityReplies =
			new ArrayList<CompletableFuture<Identity>>();

		/** The own identities given at once to every request, unless ownFails is set. */
		final List<OwnIdentity> own = new ArrayList<OwnIdentity>();
		boolean ownFails = false;

		@Override public CompletableFuture<List<OwnIdentity>> getOwnIdentities() {
			CompletableFuture<List<OwnIdentity>> reply = new CompletableFuture<List<OwnIdentity>>();
			if(ownFails)
				reply.completeExceptionally(new WoTException(WoTException.Kind.BUSY, "busy"));
			else
				reply.complete(new ArrayList<OwnIdentity>(own));
			return reply;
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
			identityRequests.add(identityID + " for " + viewIdentityID);
			identityReplies.add(reply);
			return reply;
		}

		CompletableFuture<List<Identity>> lastMemberReply() {
			return memberReplies.get(memberReplies.size() - 1);
		}
	}

	/** Records the events as short lines, with the names of the members. */
	static final class Listener implements ReaderListener {
		final List<String> events = new ArrayList<String>();
		final List<Member> members;

		/** Run after each join is recorded, if set. */
		Runnable onJoined;

		Listener(Member... members) {
			this.members = Arrays.asList(members);
		}

		String name(String id) {
			for(Member member : members) {
				if(member.id.equals(id))
					return member.name;
			}
			return id;
		}

		@Override public void memberJoined(RoomName room, String identityID) {
			events.add("joined #" + room + " " + name(identityID));
			if(onJoined != null)
				onJoined.run();
		}

		@Override public void memberLeft(RoomName room, String identityID, Departure departure) {
			events.add("left #" + room + " " + name(identityID) + " " + departure);
		}

		@Override public void messageReceived(IncomingMessage message) {
			events.add("message #" + message.getRoom() + " " + name(message.getAuthor()) + " "
				+ message.getNumber() + " " + message.getText());
		}

		@Override public void topicChanged(RoomName room, IncomingTopic topic) {
			events.add("topic #" + room + " " + (topic == null ? "none"
				: name(topic.getAuthor()) + " " + topic.getText()));
		}

		@Override public void problemStarted(Problem problem, String detail) {
			events.add("problem " + problem);
		}

		@Override public void problemEnded(Problem problem) {
			events.add("solved " + problem);
		}

		/** The events since the last call. */
		List<String> take() {
			List<String> taken = new ArrayList<String>(events);
			events.clear();
			return taken;
		}
	}
}
