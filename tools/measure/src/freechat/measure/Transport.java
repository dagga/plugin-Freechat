/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import plugins.Freechat.transport.Cancellable;

/**
 * Inserts and requests single keys through one node: {@link FcpTransport} through a real one,
 * {@link SimulatedNetwork} for the plan and the tests.
 */
interface Transport {

	/** Called exactly once, on the thread of the executor of the run. */
	interface Callback {
		void onDone(Outcome outcome);
	}

	/** Inserts data of at most 1024 bytes at an SSK, in real time. */
	Cancellable insert(String insertURI, byte[] data, Callback callback);

	/** Requests a key once, without retries. */
	Cancellable fetch(String requestURI, FetchKind kind, Callback callback);

	/** How a key is requested. */
	enum FetchKind {
		/** An edition of Freechat: at most 1024 bytes, in real time, at the priority of
		 *  Freechat. */
		EDITION(1024, true, 1),
		/** The same, but only in the datastore of the node: nothing is sent to the network. */
		LOCAL_EDITION(1024, true, 1),
		/** An announcement of FLIP: at most 512 bytes as FLIP itself requests, bulk, at a low
		 *  priority, since nobody waits for it. */
		ANNOUNCEMENT(512, false, 3);

		final int maxSize;
		final boolean realTime;
		final int priority;

		FetchKind(int maxSize, boolean realTime, int priority) {
			this.maxSize = maxSize;
			this.realTime = realTime;
			this.priority = priority;
		}
	}

	/** The end of an insert or of a request. */
	final class Outcome {

		/** The code of a success, which FCP does not number. */
		static final int SUCCESS = 0;

		/** The code of a request which FCP refused with a ProtocolError. */
		static final int REFUSED = -1;

		/** Codes of fred's FetchExceptionMode. */
		static final int GET_DATA_NOT_FOUND = 13;
		static final int GET_CANCELLED = 25;
		static final int GET_RECENTLY_FAILED = 30;

		/** Codes of fred's InsertExceptionMode. */
		static final int PUT_COLLISION = 9;
		static final int PUT_CANCELLED = 10;

		/** {@link #SUCCESS}, {@link #REFUSED}, or the code of fred for the failure. */
		final int code;

		/** Whether fred calls the failure fatal: trying again would not help. */
		final boolean fatal;

		/** The data of a request which succeeded, or null. */
		final byte[] data;

		Outcome(int code, boolean fatal, byte[] data) {
			this.code = code;
			this.fatal = fatal;
			this.data = data;
		}

		boolean isSuccess() {
			return code == SUCCESS;
		}
	}
}
