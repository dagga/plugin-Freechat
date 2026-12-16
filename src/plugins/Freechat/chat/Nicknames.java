/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import freenet.support.Logger;
import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.wot.Identity;

/**
 * The nicknames of the members, which WoT knows: {@link ChatEngine} shows each member with
 * one.
 *
 * Most nicknames come for free with the lists which the engine asks WoT anyway, the members
 * accepted by the view identity and the own identities, see {@link #learn(String, String)}. A
 * member which is shown without a nickname, for example while WoT has not fetched it yet, is
 * asked alone with {@link Requester}, at most {@link #MAX_REQUESTS} at a time and at most once
 * per {@link #RETRY} if WoT does not know its nickname, so that a busy WoT is not flooded.
 * Every nickname which WoT gives is told to the {@link Learner}, which renames the members.
 *
 * Touched only on the engine's thread: the replies of WoT are handed to the executor.
 */
final class Nicknames {

	/** At most this many requests of single identities wait for WoT at a time. */
	static final int MAX_REQUESTS = 2;

	/** At most this many members wait for a request: the others are asked when they are shown
	 *  again. */
	static final int MAX_QUEUED = 256;

	/** At most this many members are remembered, the least recently used are forgotten. */
	static final int MAX_ENTRIES = 10000;

	/** A nickname is asked again after this delay when the member is shown, unless a list of
	 *  WoT gave it since. */
	static final long REFRESH = TimeUnit.HOURS.toMillis(1);

	/** A member whose nickname WoT did not give is asked again after this delay at the
	 *  earliest. */
	static final long RETRY = TimeUnit.MINUTES.toMillis(5);

	/** Asks WoT for one identity. */
	interface Requester {
		/** @return Whether WoT can be asked now: false while there is no view identity. */
		boolean canRequest();

		CompletableFuture<Identity> request(String identityID);
	}

	/** Told of every nickname which WoT gives, so that the engine can rename the members it
	 *  shows. Most are unchanged: the lists of WoT repeat them. */
	interface Learner {
		void learned(String id, String nickname);
	}

	private static final long NEVER = Long.MIN_VALUE;

	private static final class Known {
		String nickname;
		/** When the nickname was last given or asked, or {@link #NEVER}. */
		long checked = NEVER;
		/** Whether the last request did not give a nickname. */
		boolean failed;
		boolean asking;
	}

	private final EngineExecutor executor;
	private final Requester requester;
	private final Learner learner;

	private final Map<String, Known> entries = new LinkedHashMap<String, Known>(16, 0.75f, true) {
		private static final long serialVersionUID = 1L;

		@Override protected boolean removeEldestEntry(Map.Entry<String, Known> eldest) {
			return size() > MAX_ENTRIES && !eldest.getValue().asking;
		}
	};

	private final LinkedHashSet<String> queue = new LinkedHashSet<String>();

	/** The futures of {@link #resolve(String)} which wait for a reply, by identity ID. */
	private final Map<String, List<CompletableFuture<String>>> waiting =
		new HashMap<String, List<CompletableFuture<String>>>();
	private int inFlight = 0;
	private boolean stopped = false;

	Nicknames(EngineExecutor executor, Requester requester, Learner learner) {
		this.executor = executor;
		this.requester = requester;
		this.learner = learner;
	}

	/** The nickname as known now, without asking WoT, or null. */
	String nickname(String id) {
		Known entry = entries.get(id);
		return entry == null ? null : entry.nickname;
	}

	/**
	 * A nickname which a reply of WoT gave, which is told to the {@link Learner}. Null is
	 * ignored: the last nickname known is kept.
	 */
	void learn(String id, String nickname) {
		if(nickname == null)
			return;
		Known entry = entries.get(id);
		if(entry == null) {
			entry = new Known();
			entries.put(id, entry);
			entry.nickname = nickname;
		} else {
			entry.nickname = nickname;
		}
		entry.checked = executor.currentTimeMillis();
		entry.failed = false;
		queue.remove(id);
		if(!entry.asking)
			complete(id); // Those which waited in the queue: no request will answer them.
		learner.learned(id, nickname);
	}

	/** The member is shown: asks WoT for its nickname if it is unknown or old. */
	void want(String id) {
		Known entry = entries.get(id);
		if(entry == null) {
			entry = new Known();
			entries.put(id, entry);
		}
		if(entry.asking || queue.contains(id) || isFresh(entry))
			return;
		if(queue.size() < MAX_QUEUED)
			queue.add(id);
		pump();
	}

	/**
	 * The nickname as WoT gives it, or null: at once if it is fresh, else after a request, or
	 * as known now if WoT cannot be asked. Never fails.
	 */
	CompletableFuture<String> resolve(String id) {
		want(id);
		Known entry = entries.get(id);
		boolean asked = entry != null && (entry.asking
			|| (queue.contains(id) && requester.canRequest()));
		if(!asked || stopped)
			return CompletableFuture.completedFuture(nickname(id));
		CompletableFuture<String> result = new CompletableFuture<String>();
		List<CompletableFuture<String>> list = waiting.get(id);
		if(list == null) {
			list = new ArrayList<CompletableFuture<String>>();
			waiting.put(id, list);
		}
		list.add(result);
		return result;
	}

	/** Sends the queued requests which the bound allows, for example once a view identity is
	 *  known. */
	void pump() {
		if(!requester.canRequest())
			return; // Called again once there is a view identity.
		while(!stopped && inFlight < MAX_REQUESTS && !queue.isEmpty()) {
			Iterator<String> iterator = queue.iterator();
			final String id = iterator.next();
			iterator.remove();
			CompletableFuture<Identity> reply;
			try {
				reply = requester.request(id);
			} catch(RuntimeException e) {
				reply = new CompletableFuture<Identity>();
				reply.completeExceptionally(e);
			}
			Known entry = entries.get(id);
			if(entry == null) {
				entry = new Known();
				entries.put(id, entry);
			}
			entry.asking = true;
			inFlight++;
			reply.whenComplete((identity, failure) -> executor.execute(new Runnable() {
				@Override public void run() {
					onReply(id, identity, failure);
				}

				@Override public String toString() {
					return "Nickname from WoT";
				}
			}));
		}
	}

	/** Stops asking WoT. The futures which wait are left: the engine fails its own. */
	void stop() {
		stopped = true;
		queue.clear();
	}

	private void onReply(String id, Identity identity, Throwable failure) {
		inFlight--;
		Known entry = entries.get(id);
		if(entry == null) {
			entry = new Known();
			entries.put(id, entry);
		}
		entry.asking = false;
		if(identity != null && identity.getNickname() != null) {
			learn(id, identity.getNickname());
		} else {
			if(failure != null)
				Logger.minor(this, "Cannot get the nickname of " + id + ": " + failure);
			entry.checked = executor.currentTimeMillis();
			entry.failed = true;
		}
		complete(id);
		pump();
	}

	private boolean isFresh(Known entry) {
		if(entry.checked == NEVER)
			return false;
		long age = executor.currentTimeMillis() - entry.checked;
		return age < (entry.failed || entry.nickname == null ? RETRY : REFRESH);
	}

	private void complete(String id) {
		List<CompletableFuture<String>> list = waiting.remove(id);
		if(list == null)
			return;
		String nickname = nickname(id);
		for(CompletableFuture<String> future : list)
			future.complete(nickname);
	}
}
