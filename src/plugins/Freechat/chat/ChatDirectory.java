/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import plugins.Freechat.engine.MemberDirectory;
import plugins.Freechat.wot.Identity;
import plugins.Freechat.wot.OwnIdentity;
import plugins.Freechat.wot.WoTClient;

/**
 * What {@link ChatEngine} asks the Web of Trust: what the room reader asks, see
 * {@link MemberDirectory}, plus the one change which Freechat makes in WoT, on an explicit
 * choice of the user. An interface so that the tests can fake WoT; {@link #of(WoTClient)} is the
 * one of a running node.
 *
 * The futures may complete on any thread, or be complete already: the engine only hands their
 * result to its executor.
 */
public interface ChatDirectory extends MemberDirectory {

	/**
	 * See {@link WoTClient#addFreechatContext(String)}: makes an own identity usable in Freechat,
	 * and tells everyone that it uses Freechat.
	 */
	CompletableFuture<Void> addFreechatContext(String ownIdentityID);

	/** The directory of a running node, which asks the given client. */
	static ChatDirectory of(final WoTClient client) {
		return new ChatDirectory() {
			@Override
			public CompletableFuture<List<Identity>> getMembers(String viewIdentityID) {
				return client.getMembers(viewIdentityID);
			}

			@Override
			public CompletableFuture<Identity> getIdentity(String identityID,
					String viewIdentityID) {
				return client.getIdentity(identityID, viewIdentityID);
			}

			@Override
			public CompletableFuture<List<OwnIdentity>> getOwnIdentities() {
				return client.getOwnIdentities();
			}

			@Override
			public CompletableFuture<Void> addFreechatContext(String ownIdentityID) {
				return client.addFreechatContext(ownIdentityID);
			}
		};
	}
}
