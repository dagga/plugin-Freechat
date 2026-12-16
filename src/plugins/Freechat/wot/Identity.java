/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import freenet.keys.FreenetURI;

/**
 * An identity of the Web of Trust as seen from one own identity, the truster: its public data
 * and the Score which the truster gives it. Immutable: it is a snapshot of what WoT replied.
 *
 * It may be an own identity of the node, see {@link #isOwnIdentity()}, but it is never given
 * an insert URI.
 */
public final class Identity {

	private final String id;
	private final String nickname;
	private final FreenetURI requestURI;
	private final List<String> contexts;
	private final boolean ownIdentity;
	private final String trusterID;
	/** Null if the truster has no Score for the identity. */
	private final Integer score;

	/**
	 * @param nickname Null if WoT did not fetch the identity yet.
	 * @param contexts The contexts in the order of WoT; copied.
	 * @param ownIdentity Whether it is an own identity of the node.
	 * @param trusterID The own identity from whose point of view {@code score} is.
	 * @param score Null if the truster has no Score for the identity: it is not in its trust
	 *     tree.
	 */
	public Identity(String id, String nickname, FreenetURI requestURI, List<String> contexts,
			boolean ownIdentity, String trusterID, Integer score) {
		if(id == null || requestURI == null || contexts == null || trusterID == null)
			throw new NullPointerException();
		this.id = id;
		this.nickname = nickname;
		this.requestURI = requestURI;
		this.contexts = Collections.unmodifiableList(new ArrayList<String>(contexts));
		this.ownIdentity = ownIdentity;
		this.trusterID = trusterID;
		this.score = score;
	}

	/** The ID which WoT gives the identity, the Base64 of the routing key of its URIs. */
	public String getID() {
		return id;
	}

	/** @return Null if WoT did not fetch the identity yet, so does not know its nickname. */
	public String getNickname() {
		return nickname;
	}

	/** The request URI of the identity: Freechat reads its editions under its keys. */
	public FreenetURI getRequestURI() {
		return requestURI;
	}

	/** The contexts of the identity, in the order of WoT. Unmodifiable. */
	public List<String> getContexts() {
		return contexts;
	}

	public boolean hasContext(String context) {
		return contexts.contains(context);
	}

	/**
	 * Whether it is an own identity of the node, the truster itself or another one. WoT gives
	 * the truster a Score of its own, the highest possible.
	 */
	public boolean isOwnIdentity() {
		return ownIdentity;
	}

	/** The ID of the own identity from whose point of view {@link #getScore()} is. */
	public String getTrusterID() {
		return trusterID;
	}

	/** Whether the truster has a Score for the identity, i.e. it is in its trust tree. */
	public boolean hasScore() {
		return score != null;
	}

	/**
	 * The Score which the truster gives the identity.
	 *
	 * @throws IllegalStateException If {@link #hasScore()} is false.
	 */
	public int getScore() {
		if(score == null)
			throw new IllegalStateException("No score from " + trusterID + " for " + id);
		return score;
	}

	/**
	 * Whether Freechat may read and show this identity for the truster: it has the context
	 * {@link WoTClient#CONTEXT} and a Score of 0 or more (protocol, sections 2 and 6.1), and
	 * it is not an own identity of the node. The node never follows its own editions, for
	 * example when another node lists one of its identities in "Seen": the active identity
	 * knows what it publishes, and only one own identity is in use at a time (section 7.2).
	 */
	public boolean isAcceptedMember() {
		return !ownIdentity && hasContext(WoTClient.CONTEXT) && score != null && score >= 0;
	}

	@Override
	public boolean equals(Object o) {
		if(!(o instanceof Identity))
			return false;
		Identity other = (Identity)o;
		return id.equals(other.id)
			&& (nickname == null ? other.nickname == null : nickname.equals(other.nickname))
			&& requestURI.equals(other.requestURI) && contexts.equals(other.contexts)
			&& ownIdentity == other.ownIdentity && trusterID.equals(other.trusterID)
			&& (score == null ? other.score == null : score.equals(other.score));
	}

	@Override
	public int hashCode() {
		return id.hashCode() * 31 + trusterID.hashCode();
	}

	@Override
	public String toString() {
		return (ownIdentity ? "OwnIdentity[" : "Identity[") + id + ", " + nickname
			+ ", contexts " + contexts + ", score "
			+ score + " from " + trusterID + "]";
	}
}
