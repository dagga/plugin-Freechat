/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import freenet.keys.InsertableClientSSK;
import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.protocol.RoomName;

/**
 * One measurement: the authors publish through one transport, one reader follows them all through
 * the other. The same code runs for the plan, on a {@link SimulatedNetwork}, and for the
 * measurement itself. Every method must be called on the thread of the executor.
 */
final class Run {

	/** The keys are only used by one run, so the name of the room does not matter. */
	private static final RoomName ROOM = RoomName.parse("measurement");

	private final Settings settings;
	private final EngineExecutor executor;
	private final Recorder recorder;
	private final Runnable onEnd;
	private final List<Author> authors = new ArrayList<Author>();
	private final List<Follower> followers = new ArrayList<Follower>();
	private long start;
	private String endReason;

	/** @param onEnd Called once, when the run ends by itself or by {@link #stop(String)}. */
	Run(Settings settings, EngineExecutor executor, Transport author, Transport subscriber,
			Recorder recorder, Runnable onEnd) {
		this.settings = settings;
		this.executor = executor;
		this.recorder = recorder;
		this.onEnd = onEnd;
		ThrowawayKeys keys = new ThrowawayKeys();
		Map<Integer, List<Follower>> rooms = new HashMap<Integer, List<Follower>>();
		Map<Integer, Follower.Room> roomStates = new HashMap<Integer, Follower.Room>();
		for(int i = 0; i < settings.streams.size(); i++) {
			Settings.Stream stream = settings.streams.get(i);
			InsertableClientSSK key = keys.create();
			authors.add(new Author(stream.name, key.getInsertURI(), ROOM, settings, executor,
				author, recorder, settings.random("author", i)));
			if(!rooms.containsKey(stream.room)) {
				List<Follower> list = new ArrayList<Follower>();
				rooms.put(stream.room, list);
				roomStates.put(stream.room, new Follower.Room(list));
			}
			Follower follower = new Follower(stream.name, key.getURI(), ROOM,
				roomStates.get(stream.room), settings, executor, subscriber, recorder,
				settings.random("reader", i));
			rooms.get(stream.room).add(follower);
			followers.add(follower);
		}
	}

	void start() {
		start = executor.currentTimeMillis();
		for(Follower follower : followers)
			follower.start();
		for(int i = 0; i < authors.size(); i++) {
			final Author author = authors.get(i);
			Settings.Stream stream = settings.streams.get(i);
			executor.schedule(new Runnable() {
				@Override public void run() {
					author.join();
				}
			}, stream.joinTime);
			for(long time : stream.sendTimes) {
				executor.schedule(new Runnable() {
					@Override public void run() {
						author.send();
					}
				}, time);
			}
		}
		if(settings.maxDuration != Long.MAX_VALUE) {
			executor.schedule(new Runnable() {
				@Override public void run() {
					stop("limit of " + settings.maxDuration / 1000 + " s reached");
				}
			}, settings.maxDuration);
		}
		scheduleCheck();
	}

	private void scheduleCheck() {
		executor.schedule(new Runnable() {
			@Override public void run() {
				if(endReason != null)
					return;
				long now = executor.currentTimeMillis();
				long sinceLastMessage = now - start - settings.lastSendTime();
				if(recorder.getLimitReached() != null)
					stop(recorder.getLimitReached());
				else if(sinceLastMessage > 0 && recorder.isSettled(now) && areAuthorsIdle())
					stop("complete");
				else if(sinceLastMessage > 2 * settings.grace)
					stop("complete, but some inserts never succeeded");
				else
					scheduleCheck();
			}
		}, settings.checkInterval);
	}

	private boolean areAuthorsIdle() {
		for(Author author : authors)
			if(!author.isIdle())
				return false;
		return true;
	}

	/** Starts nothing more. The transports still have to be closed. */
	void stop(String reason) {
		if(endReason != null)
			return;
		endReason = reason;
		for(Author author : authors)
			author.stop();
		for(Follower follower : followers)
			follower.stop();
		onEnd.run();
	}

	/** Why the run ended, or null while it goes on. */
	String getEndReason() {
		return endReason;
	}
}
