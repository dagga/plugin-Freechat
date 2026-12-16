/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

/**
 * The fields of a request: the parameters of a GET, the parts of a POST. Fred's HTTPRequest in
 * the node, a map in the tests.
 */
interface Form {

	/** The longest value read from a POST, in bytes. */
	int MAX_LENGTH = 16384;

	/** @return The value of the field, or an empty string if it is missing. */
	String get(String name);
}
