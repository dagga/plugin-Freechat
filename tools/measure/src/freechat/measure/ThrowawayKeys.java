/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.security.SecureRandom;

import freenet.crypt.DummyRandomSource;
import freenet.keys.InsertableClientSSK;

/**
 * Makes the SSK key pairs of a run. They come from {@link SecureRandom}, never from the seed of
 * the run: with the keys of an earlier run, the editions would already be on the network. They are
 * only kept in memory, and lost at the end of the run.
 */
final class ThrowawayKeys {

	/** Fred's key generation wants a RandomSource, whose real implementation needs a node. */
	private static final class SecureSource extends DummyRandomSource {
		private static final long serialVersionUID = 1L;

		private final transient SecureRandom secure = new SecureRandom();

		@Override protected synchronized int next(int bits) {
			// Null while the constructor of Random runs.
			return secure == null ? 0 : secure.nextInt() >>> (32 - bits);
		}
	}

	private final SecureSource random = new SecureSource();

	InsertableClientSSK create() {
		return InsertableClientSSK.createRandom(random, "freechat-measurement");
	}
}
