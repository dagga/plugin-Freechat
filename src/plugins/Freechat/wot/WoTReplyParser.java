/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import java.net.MalformedURLException;
import java.util.ArrayList;
import java.util.List;

import freenet.clients.fcp.FCPPluginMessage;
import freenet.keys.FreenetURI;
import freenet.support.SimpleFieldSet;

/**
 * Parses the replies of the Web of Trust plugin to the FCP messages which {@link WoTClient}
 * sends. Kept apart from the client, without any state, so that the tests can feed it replies
 * built as WoT builds them.
 *
 * The field names are those of WoT build0022, plugins.WebOfTrust.ui.fcp.FCPInterface. Its
 * replies carry the same data several times, under deprecated names kept for old clients; this
 * class reads only the current names, "Identities.X.*" and "Scores.X.*", except for
 * GetOwnIdentities whose reply has only one layout.
 */
final class WoTReplyParser {

	/** The part of the "Description" of a WoT error which tells that an identity is unknown:
	 *  WoT puts the Exception.toString() of plugins.WebOfTrust.exceptions.UnknownIdentityException
	 *  there. */
	static final String UNKNOWN_IDENTITY_EXCEPTION = "UnknownIdentityException";

	private WoTReplyParser() {}

	/**
	 * Checks that a reply of WoT tells success with the expected message.
	 *
	 * @param request The "Message" of the request, for the error messages.
	 * @param expectedReply The "Message" which WoT puts in the reply on success.
	 * @param identityID The identity which the request is about, null if none.
	 * @param ownIdentityID The own identity of the request, null if none.
	 * @return The params of the reply.
	 * @throws WoTException {@link WoTException.Kind#UNKNOWN_IDENTITY} or
	 *     {@link WoTException.Kind#UNKNOWN_OWN_IDENTITY} if WoT does not know an identity of the
	 *     request, see {@link #unknownIdentityKind(String, String, String)};
	 *     {@link WoTException.Kind#ERROR} for another error, {@link WoTException.Kind#BAD_REPLY}
	 *     for an unexpected message.
	 */
	static SimpleFieldSet checkReply(String request, String expectedReply, String identityID,
			String ownIdentityID, FCPPluginMessage reply) throws WoTException {
		// fred replies without params when the message handler of WoT threw, and WoT replies
		// with "Message=Error" when it caught the failure itself.
		if(reply.params == null || reply.params.isEmpty()) {
			if(Boolean.FALSE.equals(reply.success)) {
				throw new WoTException(WoTException.Kind.ERROR, request + " failed: "
					+ reply.errorCode + ", " + reply.errorMessage);
			}
			throw new WoTException(WoTException.Kind.BAD_REPLY, "Empty reply to " + request);
		}

		String message = reply.params.get("Message");
		if("Error".equals(message)) {
			String description = reply.params.get("Description");
			if(description == null)
				description = reply.errorMessage;
			if(description != null && description.contains(UNKNOWN_IDENTITY_EXCEPTION)) {
				throw new WoTException(
					unknownIdentityKind(description, identityID, ownIdentityID),
					request + " failed: " + description);
			}
			throw new WoTException(WoTException.Kind.ERROR, request + " failed: " + description);
		}
		if(!expectedReply.equals(message)) {
			throw new WoTException(WoTException.Kind.BAD_REPLY,
				"Unexpected reply to " + request + ": " + message);
		}
		return reply.params;
	}

	/**
	 * Tells which identity of a request WoT does not know. WoT throws the same
	 * UnknownIdentityException for both, but with the ID as message, so its Description, the
	 * Exception.toString(), ends with ": " and the ID. GetIdentity looks the identity up before
	 * the truster, so when both IDs are equal the identity is the unknown one.
	 *
	 * @return {@link WoTException.Kind#UNKNOWN_OWN_IDENTITY} if the request has no other
	 *     identity than the own one, or if the Description names the own identity and not the
	 *     other one; else {@link WoTException.Kind#UNKNOWN_IDENTITY}.
	 */
	static WoTException.Kind unknownIdentityKind(String description, String identityID,
			String ownIdentityID) {
		if(ownIdentityID == null)
			return WoTException.Kind.UNKNOWN_IDENTITY;
		if(identityID == null)
			return WoTException.Kind.UNKNOWN_OWN_IDENTITY;
		if(!description.endsWith(": " + identityID) && description.endsWith(": " + ownIdentityID))
			return WoTException.Kind.UNKNOWN_OWN_IDENTITY;
		return WoTException.Kind.UNKNOWN_IDENTITY;
	}

	/**
	 * Parses the reply "OwnIdentities" to "GetOwnIdentities". Its layout is the old one, with
	 * the index as suffix: "Identity0", "Nickname0", "Contexts0.Context0"...
	 */
	static List<OwnIdentity> parseOwnIdentities(SimpleFieldSet sfs) throws WoTException {
		int amount = getAmount(sfs, "Amount");
		List<OwnIdentity> result = new ArrayList<OwnIdentity>(amount);
		for(int i = 0; i < amount; i++) {
			List<String> contexts = new ArrayList<String>();
			for(int j = 0; ; j++) {
				String context = sfs.get("Contexts" + i + ".Context" + j);
				if(context == null)
					break;
				contexts.add(context);
			}
			result.add(new OwnIdentity(getMandatory(sfs, "Identity" + i),
				sfs.get("Nickname" + i), getURI(sfs, "RequestURI" + i),
				getURI(sfs, "InsertURI" + i), contexts));
		}
		return result;
	}

	/**
	 * Parses the reply "Identities" to "GetIdentitiesByScore". It returns every identity of the
	 * reply: the caller filters them.
	 *
	 * @param trusterID The own identity given as "Truster" in the request.
	 */
	static List<Identity> parseIdentitiesByScore(SimpleFieldSet sfs, String trusterID)
			throws WoTException {
		// Not "Identities.Amount": WoT sets it to 1 for each identity, then fails to overwrite
		// it with the count, since SimpleFieldSet.put(String, int) silently keeps the existing
		// value of a key with a dot. Freetalk reads "Amount" too.
		int amount = getAmount(sfs, "Amount");
		List<Identity> result = new ArrayList<Identity>(amount);
		for(int i = 0; i < amount; i++)
			result.add(parseIdentity(sfs, i, trusterID));
		return result;
	}

	/**
	 * Parses the reply "Identity" to "GetIdentity" sent with a "Truster".
	 *
	 * @param trusterID The own identity given as "Truster" in the request.
	 */
	static Identity parseIdentity(SimpleFieldSet sfs, String trusterID) throws WoTException {
		return parseIdentity(sfs, 0, trusterID);
	}

	/** Parses "Identities.{index}.*" and "Scores.{index}.*". */
	private static Identity parseIdentity(SimpleFieldSet sfs, int index, String trusterID)
			throws WoTException {
		String prefix = "Identities." + index + ".";
		// "OwnIdentity" for an own identity of the node, which GetIdentity may describe.
		String type = getMandatory(sfs, prefix + "Type");
		if(!type.equals("Identity") && !type.equals("OwnIdentity")) {
			throw new WoTException(WoTException.Kind.BAD_REPLY,
				"Unexpected type of identity at " + prefix + ": " + type);
		}

		int contextAmount = getAmount(sfs, prefix + "Contexts.Amount");
		List<String> contexts = new ArrayList<String>(contextAmount);
		for(int j = 0; j < contextAmount; j++)
			contexts.add(getMandatory(sfs, prefix + "Contexts." + j + ".Name"));

		return new Identity(getMandatory(sfs, prefix + "ID"), sfs.get(prefix + "Nickname"),
			getURI(sfs, prefix + "RequestURI"), contexts, type.equals("OwnIdentity"), trusterID,
			parseScore(sfs, index, trusterID));
	}

	/**
	 * Parses "Scores.{index}.Value".
	 *
	 * @return Null if WoT has no Score from the truster: it writes "Nonexistent" then.
	 */
	private static Integer parseScore(SimpleFieldSet sfs, int index, String trusterID)
			throws WoTException {
		String prefix = "Scores." + index + ".";
		String value = sfs.get(prefix + "Value");
		if(value == null || value.equals("Nonexistent"))
			return null;

		String truster = sfs.get(prefix + "Truster");
		if(truster != null && !truster.equals(trusterID)) {
			throw new WoTException(WoTException.Kind.BAD_REPLY,
				"Score of " + truster + " instead of " + trusterID + " at " + prefix);
		}
		try {
			return Integer.valueOf(value);
		} catch(NumberFormatException e) {
			throw new WoTException(WoTException.Kind.BAD_REPLY,
				"Invalid score at " + prefix + ": " + value, e);
		}
	}

	private static int getAmount(SimpleFieldSet sfs, String key) throws WoTException {
		String value = getMandatory(sfs, key);
		try {
			int amount = Integer.parseInt(value);
			if(amount < 0)
				throw new NumberFormatException();
			return amount;
		} catch(NumberFormatException e) {
			throw new WoTException(WoTException.Kind.BAD_REPLY, "Invalid " + key + ": " + value);
		}
	}

	private static String getMandatory(SimpleFieldSet sfs, String key) throws WoTException {
		String value = sfs.get(key);
		if(value == null)
			throw new WoTException(WoTException.Kind.BAD_REPLY, "Missing field " + key);
		return value;
	}

	private static FreenetURI getURI(SimpleFieldSet sfs, String key) throws WoTException {
		String value = getMandatory(sfs, key);
		try {
			return new FreenetURI(value);
		} catch(MalformedURLException e) {
			// Neither the value nor the cause: it may be an insert URI, which is secret.
			throw new WoTException(WoTException.Kind.BAD_REPLY, "Invalid URI in " + key);
		}
	}
}
