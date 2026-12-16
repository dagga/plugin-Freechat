/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import freenet.clients.http.PageNode;
import freenet.clients.http.Toadlet;
import freenet.clients.http.ToadletContext;
import freenet.clients.http.ToadletContextClosedException;
import freenet.support.HTMLEncoder;
import freenet.support.HTMLNode;
import freenet.support.MultiValueTable;
import freenet.support.api.HTTPRequest;

/**
 * The glue between fred's web server and a page of Freechat: it checks the access, reads the
 * request into a {@link Form}, and puts the {@link Page} into the node's page, with its menu
 * and theme. What the page shows and does is in its {@link Handler}, which the tests use
 * without a node.
 *
 * Public, as is its POST method: fred calls handleMethodPOST by reflection, which fails on a
 * class of another package which is not public.
 */
public final class PageToadlet extends Toadlet {

	/** What a page shows and does. */
	interface Handler {

		/** @return The page to show for a GET. */
		Page get(Form query);

		/** Handles a POST, including the check of its form password. */
		Reply post(Form form);
	}

	private final String path;
	private final Handler handler;
	private final PageToadlet menuEntry;

	/**
	 * @param path The exact path of the page; other paths under it are not found.
	 * @param menuEntry The page whose menu entry is marked when this one is shown, or null for
	 *     this one.
	 */
	PageToadlet(String path, Handler handler, PageToadlet menuEntry) {
		super(null);
		this.path = path;
		this.handler = handler;
		this.menuEntry = menuEntry;
	}

	@Override public String path() {
		return path;
	}

	@Override public Toadlet showAsToadlet(ToadletContext context) {
		return menuEntry != null ? menuEntry : this;
	}

	@Override public void handleMethodGET(URI uri, HTTPRequest request, ToadletContext ctx)
			throws ToadletContextClosedException, IOException {
		if(!ctx.checkFullAccess(this))
			return;
		if(!path.equals(uri.getPath())) {
			writeHTMLReply(ctx, 404, "Not Found", Text.get("Error.NotFound"));
			return;
		}
		Page page = handler.get(new Form() {
			@Override public String get(String name) {
				return request.getParam(name);
			}
		});
		PageNode node = ctx.getPageMaker().getPageNode(page.getTitle(), ctx);
		HTMLNode head = node.getHeadNode();
		head.addChild("link", new String[] { "rel", "href", "type" },
			new String[] { "stylesheet", WebInterface.CSS_PATH, "text/css" });
		// Fred's Content-Security-Policy allows the node's own scripts only if JavaScript is
		// enabled in the settings of fproxy: otherwise the script is not even included. With
		// the script, the page needs no reload: a reload would lose the line being typed.
		boolean script = page.hasScript() && ctx.getContainer().isFProxyJavascriptEnabled();
		if(page.getRefreshSeconds() > 0 && !script) {
			head.addChild("meta", new String[] { "http-equiv", "content" },
				new String[] { "refresh", Integer.toString(page.getRefreshSeconds()) });
		}
		node.getContentNode().addChild(page.getContent());
		if(script) {
			node.getContentNode().addChild("script", new String[] { "type", "src" },
				new String[] { "text/javascript", WebInterface.SCRIPT_PATH });
		}
		writeHTMLReply(ctx, 200, "OK", node.getOuterNode().generate());
	}

	/** Fred checks the form password before it calls this; the handler checks it again. */
	public void handleMethodPOST(URI uri, HTTPRequest request, ToadletContext ctx)
			throws ToadletContextClosedException, IOException {
		if(!ctx.checkFullAccess(this))
			return;
		if(!path.equals(uri.getPath())) {
			writeHTMLReply(ctx, 404, "Not Found", Text.get("Error.NotFound"));
			return;
		}
		Reply reply = handler.post(new Form() {
			@Override public String get(String name) {
				return request.getPartAsStringFailsafe(name, MAX_LENGTH);
			}
		});
		if(reply.getStatus() != 303) {
			writeHTMLReply(ctx, 403, "Forbidden", Text.get("Error.FormPassword"));
			return;
		}
		String target = reply.getLocation();
		byte[] page = ("<html><head><title>See Other</title></head><body><a href=\""
			+ HTMLEncoder.encode(target) + "\">" + HTMLEncoder.encode(target)
			+ "</a></body></html>").getBytes(StandardCharsets.UTF_8);
		ctx.sendReplyHeaders(303, "See Other", MultiValueTable.from("Location", target),
			"text/html; charset=utf-8", page.length);
		ctx.writeData(page, 0, page.length);
	}
}
