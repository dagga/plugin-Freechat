/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.List;

import plugins.Freechat.protocol.RoomName;

/**
 * The members which the node sees present in a room, for the {@code Seen.<j>} entries of the
 * editions which {@link Publisher} inserts (doc/protocol.md section 6.1, "Members seen by the
 * others"). The reading side of the engine knows them and implements this.
 *
 * The publisher does the rest: it lists first the members which it never listed in the room,
 * which are the recent arrivals, then the others in turn, the least recently listed first,
 * within the space left in each edition.
 */
public interface SeenSource {

	/**
	 * Called on the engine's thread each time an edition of the room is composed: it must
	 * return quickly, without waiting for the network or WoT.
	 *
	 * @return The IDs of the members present in the room, as section 6 of the protocol defines
	 *     it, in the order of their arrival, the most recent first. Without the own identities
	 *     of the node. Invalid IDs and duplicates are ignored. Empty if none, never null.
	 */
	List<String> getPresentMembers(RoomName room);
}
