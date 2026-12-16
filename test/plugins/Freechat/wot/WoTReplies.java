/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map.Entry;

import freenet.clients.fcp.FCPPluginMessage;
import freenet.support.SimpleFieldSet;

/**
 * Builds replies as the Web of Trust plugin build0022 builds them, in
 * src/plugins/WebOfTrust/ui/fcp/FCPInterface.java: each method below is a copy of the method of
 * the same name there, with the WoT objects replaced by the fake ones of this class and logMINOR
 * false, so with the deprecated fields but without the "DeprecatedField" markers.
 */
final class WoTReplies {

	/** Stands for plugins.WebOfTrust.Identity and OwnIdentity. */
	static final class FakeIdentity {
		final String id;
		final String nickname;
		final String requestURI;
		/** Null for an identity which is not own. */
		final String insertURI;
		final List<String> contexts;
		final LinkedHashMap<String, String> properties = new LinkedHashMap<String, String>();

		FakeIdentity(String id, String nickname, String requestURI, String insertURI,
				String... contexts) {
			this.id = id;
			this.nickname = nickname;
			this.requestURI = requestURI;
			this.insertURI = insertURI;
			this.contexts = new ArrayList<String>(Arrays.asList(contexts));
		}
	}

	/** Stands for plugins.WebOfTrust.Score. */
	static final class FakeScore {
		final FakeIdentity truster;
		final FakeIdentity trustee;
		final int value;
		final int rank;
		final int capacity;

		FakeScore(FakeIdentity truster, FakeIdentity trustee, int value, int rank,
				int capacity) {
			this.truster = truster;
			this.trustee = trustee;
			this.value = value;
			this.rank = rank;
			this.capacity = capacity;
		}
	}

	private WoTReplies() {}

	/** The reply to a request, as fred's FCPPluginMessage.constructReplyMessage() builds the
	 *  one of WoT from the SimpleFieldSet of its handler. */
	static FCPPluginMessage reply(FCPPluginMessage request, SimpleFieldSet result) {
		return FCPPluginMessage.constructReplyMessage(request, result, null, true, null, null);
	}

	/** FCPInterface.handleGetOwnIdentities(). */
	static SimpleFieldSet handleGetOwnIdentities(FakeIdentity... ownIdentities) {
		final SimpleFieldSet sfs = new SimpleFieldSet(true);
		sfs.putOverwrite("Message", "OwnIdentities");

		int i = 0;
		for(final FakeIdentity oid : ownIdentities) {
			sfs.putOverwrite("Identity" + i, oid.id);
			sfs.putOverwrite("RequestURI" + i, oid.requestURI);
			sfs.putOverwrite("InsertURI" + i, oid.insertURI);
			sfs.putOverwrite("Nickname" + i, oid.nickname);

			int contextCounter = 0;
			for (String context : oid.contexts) {
				sfs.putOverwrite("Contexts" + i + ".Context" + contextCounter++, context);
			}

			int propertiesCounter = 0;
			for (Entry<String, String> property : oid.properties.entrySet()) {
				sfs.putOverwrite("Properties" + i + ".Property" + propertiesCounter + ".Name",
					property.getKey());
				sfs.putOverwrite("Properties" + i + ".Property" + propertiesCounter++ + ".Value",
					property.getValue());
			}
			++i;
		}
		sfs.put("Amount", i);
		return sfs;
	}

	/** FCPInterface.handleAddContext(). */
	static SimpleFieldSet handleAddContext() {
		final SimpleFieldSet sfs = new SimpleFieldSet(true);
		sfs.putOverwrite("Message", "ContextAdded");
		return sfs;
	}

	/** FCPInterface.handleGetIdentitiesByScore(), with a Truster and WantTrustValues=false. */
	static SimpleFieldSet handleGetIdentitiesByScore(FakeScore... scores) {
		final SimpleFieldSet sfs = new SimpleFieldSet(true);
		sfs.putOverwrite("Message", "Identities");

		int i = 0;
		for(final FakeScore score : scores) {
			final FakeIdentity identity = score.trustee;
			final String suffix = Integer.toString(i);
			addIdentityFields(sfs, identity, "", suffix);
			addIdentityFields(sfs, identity, "Identities." + suffix + ".", "");
			addScoreFields(sfs, score, suffix);
			handleGetScore(sfs, score, suffix);
			++i;
		}
		sfs.put("Amount", i);
		sfs.put("Identities.Amount", i);
		return sfs;
	}

	/**
	 * FCPInterface.handleGetIdentity(SimpleFieldSet) and handleGetIdentity(Identity,
	 * OwnIdentity), with a truster which gives no trust to the identity.
	 *
	 * @param score Null if the truster has no Score for the identity.
	 */
	static SimpleFieldSet handleGetIdentity(FakeIdentity identity, FakeScore score) {
		final SimpleFieldSet sfs = new SimpleFieldSet(true);
		addIdentityFields(sfs, identity, "", "0");
		addIdentityFields(sfs, identity, "", "");
		addIdentityFields(sfs, identity, "Identities.0.", "");

		// handleGetTrust(sfs, null, "0"):
		sfs.putOverwrite("Trusts.0.Value", "Nonexistent");
		handleGetScore(sfs, score, "0");
		addTrustFields(sfs, "0");
		addScoreFields(sfs, score, "0");
		addTrustFields(sfs, "");
		addScoreFields(sfs, score, "");

		sfs.putOverwrite("Message", "Identity");
		return sfs;
	}

	/** FCPInterface.errorMessageFCP(FCPPluginMessage, Throwable), for an exception whose
	 *  toString() is the given text. */
	static FCPPluginMessage errorMessageFCP(FCPPluginMessage originalFCPMessage,
			String exceptionToString) {
		FCPPluginMessage reply = FCPPluginMessage.constructErrorReply(
			originalFCPMessage, "InternalError", exceptionToString);

		final SimpleFieldSet sfs = reply.params;
		sfs.putOverwrite("OriginalMessage", originalFCPMessage.params.get("Message"));
		sfs.putOverwrite("Message", "Error");
		sfs.putOverwrite("Description", exceptionToString);
		return reply;
	}

	/** FCPInterface.addIdentityFields(). */
	private static void addIdentityFields(SimpleFieldSet sfs, FakeIdentity identity,
			final String prefix, String suffix) {
		if(identity == null) {
			sfs.putOverwrite(prefix + "Type" + suffix, "Nonexistent");
			return;
		}

		sfs.putOverwrite(prefix + "Type" + suffix,
			(identity.insertURI != null) ? "OwnIdentity" : "Identity");
		sfs.putOverwrite(prefix + "Nickname" + suffix, identity.nickname);
		sfs.putOverwrite(prefix + "RequestURI" + suffix, identity.requestURI);
		sfs.putOverwrite(prefix + "Identity" + suffix, identity.id);
		sfs.putOverwrite(prefix + "ID" + suffix, identity.id);
		sfs.putOverwrite(prefix + "VersionID" + suffix, "0b6e3f43-9e8a-4a4e-8e5c-2c1f6f7d1a00");
		sfs.put(prefix + "PublishesTrustList" + suffix, true);
		if(identity.insertURI != null)
			sfs.putOverwrite(prefix + "InsertURI" + suffix, identity.insertURI);
		sfs.putOverwrite(prefix + "CurrentEditionFetchState" + suffix, "Fetched");

		if (suffix.isEmpty()) {
			int contextCounter = 0;
			int propertyCounter = 0;
			for(String context : identity.contexts) {
				sfs.putOverwrite(prefix + "Context" + contextCounter++, context);
			}
			for (Entry<String, String> property : identity.properties.entrySet()) {
				sfs.putOverwrite(prefix + "Property" + propertyCounter + ".Name",
					property.getKey());
				sfs.putOverwrite(prefix + "Property" + propertyCounter++ + ".Value",
					property.getValue());
			}
		} else {
			int contextCounter = 0;
			int propertyCounter = 0;
			for(String context : identity.contexts) {
				sfs.putOverwrite(prefix + "Contexts" + suffix + ".Context" + contextCounter++,
					context);
			}
			for (Entry<String, String> property : identity.properties.entrySet()) {
				sfs.putOverwrite(prefix + "Properties" + suffix + ".Property" + propertyCounter
					+ ".Name", property.getKey());
				sfs.putOverwrite(prefix + "Properties" + suffix + ".Property"
					+ propertyCounter++ + ".Value", property.getValue());
			}
		}

		int contextCounter = 0;
		int propertyCounter = 0;
		for(String context : identity.contexts) {
			sfs.putOverwrite(prefix + "Contexts." + contextCounter++ + ".Name", context);
		}
		for (Entry<String, String> property : identity.properties.entrySet()) {
			sfs.putOverwrite(prefix + "Properties." + propertyCounter + ".Name",
				property.getKey());
			sfs.putOverwrite(prefix + "Properties." + propertyCounter++ + ".Value",
				property.getValue());
		}
		sfs.put(prefix + "Contexts" + suffix + ".Amount", contextCounter);
		sfs.put(prefix + "Properties" + suffix + ".Amount", propertyCounter);
		sfs.putOverwrite("Identities.Amount", "1");
	}

	/** FCPInterface.handleGetScore(SimpleFieldSet, Score, String). */
	private static SimpleFieldSet handleGetScore(final SimpleFieldSet sfs,
			final FakeScore score, final String suffix) {
		final String prefix = "Scores." + suffix + ".";
		if(score == null) {
			sfs.putOverwrite(prefix + "Value", "Nonexistent");
			return sfs;
		}
		sfs.putOverwrite(prefix + "Truster", score.truster.id);
		sfs.putOverwrite(prefix + "Trustee", score.trustee.id);
		sfs.putOverwrite(prefix + "Capacity", Integer.toString(score.capacity));
		sfs.putOverwrite(prefix + "Rank", Integer.toString(score.rank));
		sfs.putOverwrite(prefix + "Value", Integer.toString(score.value));
		sfs.putOverwrite(prefix + "VersionID", "5a4f0f2e-7c55-4bd0-9a4c-6f1c1c1e0b11");
		sfs.putOverwrite("Scores.Amount", "1");
		return sfs;
	}

	/** FCPInterface.addTrustFields(), for no trust. */
	private static void addTrustFields(SimpleFieldSet sfs, String suffix) {
		sfs.putOverwrite("Trust" + suffix, "null");
	}

	/** FCPInterface.addScoreFields(). */
	private static void addScoreFields(SimpleFieldSet sfs, FakeScore score, String suffix) {
		if(score != null) {
			sfs.putOverwrite("Score" + suffix, Integer.toString(score.value));
			sfs.putOverwrite("Rank" + suffix, Integer.toString(score.rank));
		} else {
			sfs.putOverwrite("Score" + suffix, "null");
			sfs.putOverwrite("Rank" + suffix, "null");
		}
	}
}
