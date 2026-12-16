/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.IOException;
import java.net.URI;

import freenet.clients.http.Toadlet;
import freenet.clients.http.ToadletContext;
import freenet.clients.http.ToadletContextClosedException;
import freenet.support.api.HTTPRequest;

/**
 * Serves the live updates of the room page, see {@link LiveUpdates}: GET only, full access.
 * Public, as every toadlet: fred calls the methods of the toadlets by reflection.
 */
public final class EventsToadlet extends Toadlet {

	private final LiveUpdates updates;

	EventsToadlet(LiveUpdates updates) {
		super(null);
		this.updates = updates;
	}

	@Override public String path() {
		return WebInterface.EVENTS_PATH;
	}

	@Override public void handleMethodGET(URI uri, HTTPRequest request, ToadletContext ctx)
			throws ToadletContextClosedException, IOException {
		if(!ctx.checkFullAccess(this))
			return;
		String json = updates.get(new Form() {
			@Override public String get(String name) {
				return request.getParam(name);
			}
		});
		if(LiveUpdates.RETRY.equals(json))
			writeReply(ctx, 503, "application/json; charset=utf-8", "Service Unavailable", json);
		else
			writeReply(ctx, 200, "application/json; charset=utf-8", "OK", json);
	}
}
