/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

/**
 * The answer to a POST: "303 See Other" to the page to show next, so that reloading it does
 * not send the form again, or "403 Forbidden" if the form password is wrong.
 */
final class Reply {

	private final int status;
	private final String location;

	private Reply(int status, String location) {
		this.status = status;
		this.location = location;
	}

	static Reply seeOther(String location) {
		return new Reply(303, location);
	}

	static Reply forbidden() {
		return new Reply(403, null);
	}

	int getStatus() {
		return status;
	}

	/** @return The path to go to after a 303, or null. */
	String getLocation() {
		return location;
	}

	@Override public String toString() {
		return status + (location != null ? " " + location : "");
	}
}
