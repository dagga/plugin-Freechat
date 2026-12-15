/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import freenet.keys.FreenetURI;

/**
 * An identity of the user in the Web of Trust, as {@link WoTClient#getOwnIdentities()} returns
 * it. Immutable: it is a snapshot of what WoT replied, so a new request is needed to see a
 * change, for example after {@link WoTClient#addFreechatContext(String)}.
 *
 * It holds the insert URI, which is secret: never publish it nor show it in a log.
 */
public final class OwnIdentity {

	private final String id;
	private final String nickname;
	private final FreenetURI requestURI;
	private final FreenetURI insertURI;
	private final List<String> contexts;

	/**
	 * @param nickname Null if WoT did not set one, which it allows for an identity just created.
	 * @param contexts The contexts in the order of WoT; copied.
	 */
	public OwnIdentity(String id, String nickname, FreenetURI requestURI, FreenetURI insertURI,
			List<String> contexts) {
		if(id == null || requestURI == null || insertURI == null || contexts == null)
			throw new NullPointerException();
		this.id = id;
		this.nickname = nickname;
		this.requestURI = requestURI;
		this.insertURI = insertURI;
		this.contexts = Collections.unmodifiableList(new ArrayList<String>(contexts));
	}

	/** The ID which WoT gives the identity, the Base64 of the routing key of its URIs. */
	public String getID() {
		return id;
	}

	/** @return Null if the identity has no nickname. */
	public String getNickname() {
		return nickname;
	}

	public FreenetURI getRequestURI() {
		return requestURI;
	}

	/** The secret key of the identity: Freechat inserts its editions with it. */
	public FreenetURI getInsertURI() {
		return insertURI;
	}

	/** The contexts of the identity, in the order of WoT. Unmodifiable. */
	public List<String> getContexts() {
		return contexts;
	}

	public boolean hasContext(String context) {
		return contexts.contains(context);
	}

	/**
	 * Whether the user enabled this identity for Freechat by giving it the context
	 * {@link WoTClient#CONTEXT}: only these identities may be used in Freechat (protocol,
	 * section 2).
	 */
	public boolean hasFreechatContext() {
		return hasContext(WoTClient.CONTEXT);
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof OwnIdentity))
			return false;
		OwnIdentity other = (OwnIdentity)o;
		return id.equals(other.id)
			&& (nickname == null ? other.nickname == null : nickname.equals(other.nickname))
			&& requestURI.equals(other.requestURI) && insertURI.equals(other.insertURI)
			&& contexts.equals(other.contexts);
	}

	@Override
	public int hashCode() {
		return id.hashCode();
	}

	/** Without the insert URI, so that it cannot leak into a log. */
	@Override
	public String toString() {
		return "OwnIdentity[" + id + ", " + nickname + ", contexts " + contexts + "]";
	}
}
