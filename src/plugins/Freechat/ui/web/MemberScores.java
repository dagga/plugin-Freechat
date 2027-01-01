/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

/**
 * The Scores of the members in the Web of Trust, which the room page shows next to their names:
 * the plugin gives it to {@link WebInterface}. Called by several threads of fred's web server.
 */
public interface MemberScores {

	/** Knows no Score: the pages show none. */
	MemberScores NONE = new MemberScores() {
		@Override public Integer getScore(String identityID) {
			return null;
		}
	};

	/**
	 * Answers at once, from what the plugin knows already: a page asks it for every member
	 * present.
	 *
	 * @param identityID The WoT identity ID of a member.
	 * @return The Score which the identity in use gives the member, or null if it is not known.
	 */
	Integer getScore(String identityID);
}
