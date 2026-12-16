/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.engine;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.WoTClient;

/**
 * What {@link RoomReader} asks the Web of Trust: the members which the view identity accepts,
 * and single identities read in the {@code Seen} entries of editions (doc/protocol.md sections 2
 * and 6.1). An interface so that the tests can fake WoT; {@link #of(WoTClient)} is the one of a
 * running node.
 *
 * The futures may complete on any thread, or be complete already: the reader only hands their
 * result to its executor.
 */
public interface MemberDirectory {

	/**
	 * See {@link WoTClient#getMembers(String)}: the identities with the context Freechat and a
	 * Score of 0 or more from the view identity, never an own identity.
	 */
	CompletableFuture<List<Identity>> getMembers(String viewIdentityID);

	/**
	 * See {@link WoTClient#getIdentity(String, String)}: one identity with its Score from the
	 * view identity, which may be any identity.
	 */
	CompletableFuture<Identity> getIdentity(String identityID, String viewIdentityID);

	/** The directory of a running node, which asks the given client. */
	static MemberDirectory of(final WoTClient client) {
		return new MemberDirectory() {
			@Override
			public CompletableFuture<List<Identity>> getMembers(String viewIdentityID) {
				return client.getMembers(viewIdentityID);
			}

			@Override
			public CompletableFuture<Identity> getIdentity(String identityID,
					String viewIdentityID) {
				return client.getIdentity(identityID, viewIdentityID);
			}
		};
	}
}
