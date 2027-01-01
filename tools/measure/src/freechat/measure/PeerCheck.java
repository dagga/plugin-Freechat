/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Checks that the two nodes are neither the same node nor direct peers: a block would then cross
 * no other node, and the latency would mean nothing. Nothing of what the nodes answer is kept.
 */
final class PeerCheck {

	enum Result {
		NOT_PEERS("not peers of each other"),
		PEERS("DIRECT PEERS: the latencies mean nothing"),
		SAME_NODE("THE SAME NODE: the latencies mean nothing"),
		UNKNOWN("not checked");

		final String description;

		Result(String description) {
			this.description = description;
		}
	}

	private PeerCheck() {}

	static Result check(FcpTransport author, FcpTransport subscriber) {
		try {
			List<String> authorIds = author.getIdentities();
			List<String> subscriberIds = subscriber.getIdentities();
			if(authorIds.isEmpty() || subscriberIds.isEmpty())
				return Result.UNKNOWN;
			if(!Collections.disjoint(authorIds, subscriberIds))
				return Result.SAME_NODE;
			// Each side: a peer may be known to one node before the other.
			List<String> peers = new ArrayList<String>(author.getPeerIdentities());
			if(!Collections.disjoint(peers, subscriberIds))
				return Result.PEERS;
			peers = subscriber.getPeerIdentities();
			return Collections.disjoint(peers, authorIds) ? Result.NOT_PEERS : Result.PEERS;
		} catch(IOException e) {
			System.err.println("The peers cannot be checked: " + e.getMessage());
			return Result.UNKNOWN;
		}
	}
}
