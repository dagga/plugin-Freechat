/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import plugins.Freechat.chat.FakeChatService;
import plugins.Freechat.chat.RoomView;
import plugins.Freechat.protocol.RoomName;

/**
 * A {@link FakeChatService} whose room views, once {@link #delay} is set, come only when the
 * test releases them: each view is taken when it is asked for, so that the events which come
 * meanwhile are not in it.
 */
final class SlowViews extends FakeChatService {

	/** Whether the views wait for {@link #release()}. */
	volatile boolean delay = false;

	/** Runs once after the next join, if set. */
	volatile Runnable afterJoin = null;

	private final List<CompletableFuture<RoomView>> held =
		new ArrayList<CompletableFuture<RoomView>>();
	private final List<RoomView> views = new ArrayList<RoomView>();

	@Override public synchronized CompletableFuture<RoomView> getRoomView(RoomName room) {
		CompletableFuture<RoomView> real = super.getRoomView(room);
		if(!delay)
			return real;
		CompletableFuture<RoomView> later = new CompletableFuture<RoomView>();
		held.add(later);
		views.add(real.join());
		return later;
	}

	@Override public CompletableFuture<Void> join(RoomName room) {
		CompletableFuture<Void> result = super.join(room);
		Runnable after = afterJoin;
		afterJoin = null;
		if(after != null)
			after.run();
		return result;
	}

	/** @return How many views wait for {@link #release()}. */
	synchronized int heldCount() {
		return held.size();
	}

	/** Gives the views which wait, in the order they were asked for. */
	void release() {
		List<CompletableFuture<RoomView>> futures;
		List<RoomView> taken;
		synchronized(this) {
			futures = new ArrayList<CompletableFuture<RoomView>>(held);
			taken = new ArrayList<RoomView>(views);
			held.clear();
			views.clear();
		}
		for(int i = 0; i < futures.size(); i++)
			futures.get(i).complete(taken.get(i));
	}
}
