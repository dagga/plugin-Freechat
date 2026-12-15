/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import java.io.IOException;

/**
 * A state file is valid but was written by a later version of Freechat, in a format which this
 * version does not know.
 *
 * It is distinct from a damaged file on purpose: a damaged file is replaced with its backup, but
 * a file of a later format must never be replaced or overwritten, since a downgrade of Freechat
 * would then lose counters which the later version handed out.
 */
public final class UnsupportedFormatException extends IOException {

	private static final long serialVersionUID = 1L;

	public UnsupportedFormatException(String message) {
		super(message);
	}
}
