/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import freenet.support.HTMLNode;

/**
 * A page to show, before it is put in the node's page with its menu and theme: the part which
 * the tests can check without a node.
 */
final class Page {

	private final String title;
	private final HTMLNode content;
	private final int refreshSeconds;

	/**
	 * @param refreshSeconds After how many seconds the browser reloads the page, or 0 never.
	 */
	Page(String title, HTMLNode content, int refreshSeconds) {
		this.title = title;
		this.content = content;
		this.refreshSeconds = refreshSeconds;
	}

	String getTitle() {
		return title;
	}

	/** @return The content, which goes into the content node of fred's page. */
	HTMLNode getContent() {
		return content;
	}

	int getRefreshSeconds() {
		return refreshSeconds;
	}
}
