/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import freenet.clients.http.Toadlet;
import freenet.clients.http.ToadletContext;
import freenet.clients.http.ToadletContextClosedException;
import freenet.support.api.HTTPRequest;

/**
 * Serves the files of the web interface which never change while the plugin runs, such as its
 * style sheet, from the resources next to this class. Public, as every toadlet: fred calls
 * the methods of the toadlets by reflection.
 */
public final class StaticToadlet extends Toadlet {

	private final String path;
	private final Map<String, byte[]> files;
	private final Map<String, String> types;

	/**
	 * @param path The prefix of the files, ending with a slash.
	 * @param names The names of the files and their MIME types.
	 */
	StaticToadlet(String path, Map<String, String> names) {
		super(null);
		this.path = path;
		Map<String, byte[]> loaded = new HashMap<String, byte[]>();
		for(String name : names.keySet())
			loaded.put(name, read(name));
		this.files = Collections.unmodifiableMap(loaded);
		this.types = Collections.unmodifiableMap(new HashMap<String, String>(names));
	}

	/** @return The content of a resource next to this class. */
	static byte[] read(String name) {
		try(InputStream in = StaticToadlet.class.getResourceAsStream(name)) {
			if(in == null)
				throw new IllegalStateException("Missing resource " + name);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buffer = new byte[4096];
			for(int read; (read = in.read(buffer)) > 0; )
				out.write(buffer, 0, read);
			return out.toByteArray();
		} catch(IOException e) {
			throw new IllegalStateException("Cannot read " + name, e);
		}
	}

	@Override public String path() {
		return path;
	}

	@Override public void handleMethodGET(URI uri, HTTPRequest request, ToadletContext ctx)
			throws ToadletContextClosedException, IOException {
		if(!ctx.checkFullAccess(this))
			return;
		String name = uri.getPath().startsWith(path) ? uri.getPath().substring(path.length())
			: "";
		byte[] data = files.get(name);
		if(data == null) {
			writeHTMLReply(ctx, 404, "Not Found", Text.get("Error.NotFound"));
			return;
		}
		writeReply(ctx, 200, types.get(name), "OK", data, 0, data.length);
	}
}
