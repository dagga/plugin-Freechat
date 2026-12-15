/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.crypt.DummyRandomSource;
import freenet.keys.FreenetURI;
import freenet.keys.InsertableClientSSK;

/** The URIs of a WoT identity, in the form which WoT gives them: a USK of "WebOfTrust". */
final class TestIdentity {

	/** {@code USK@<private key>,<crypto key>,<extra>/WebOfTrust/3}. */
	final FreenetURI insertURI;

	/** {@code USK@<public key hash>,<crypto key>,<extra>/WebOfTrust/3}. */
	final FreenetURI requestURI;

	TestIdentity(long seed) {
		InsertableClientSSK key =
			InsertableClientSSK.createRandom(new DummyRandomSource(seed), "WebOfTrust");
		insertURI = key.getInsertURI().setKeyType("USK").setSuggestedEdition(3);
		requestURI = key.getURI().setKeyType("USK").setSuggestedEdition(3);
	}
}
