/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import java.security.SecureRandom;
import java.util.Random;

import freenet.pluginmanager.PluginRespirator;

/**
 * The transport of Freechat over fred: its {@link EditionInserter}, {@link EditionFetcher} and
 * {@link LatestEditionLookup}. The room engine depends only on these interfaces, so that it can be
 * tested with fakes.
 *
 * The inserts of editions, the requests and the lookups are real time and of interactive
 * priority, see doc/protocol.md sections 5 and 6. The date hints which follow some presence
 * editions are bulk inserts of low priority, since nobody waits for them (section 3). None is
 * persistent: Freechat starts its requests again after a restart.
 */
public final class FredTransport {

	private final RequestSet requests = new RequestSet();

	private final EditionInserter inserter;

	private final EditionFetcher fetcher;

	private final LatestEditionLookup lookup;

	/** To be created once the node runs, for example in {@code runPlugin()}. */
	public FredTransport(PluginRespirator pluginRespirator) {
		this(new PluginFredNode(pluginRespirator.getNode()), new SecureRandom());
	}

	FredTransport(FredNode node, Random random) {
		inserter = new FredEditionInserter(node, requests, random);
		FredEditionFetcher editionFetcher = new FredEditionFetcher(node, requests);
		fetcher = editionFetcher;
		lookup = new FredLatestEditionLookup(node, editionFetcher, requests);
	}

	public EditionInserter getInserter() {
		return inserter;
	}

	public EditionFetcher getFetcher() {
		return fetcher;
	}

	public LatestEditionLookup getLookup() {
		return lookup;
	}

	/**
	 * Cancels every insert, request, lookup and pending date hint, so that fred calls nothing of
	 * Freechat once the plugin is unloaded. No callback is called afterwards, and the transport
	 * refuses new requests with an IllegalStateException. To be called from the plugin's
	 * {@code terminate()}.
	 */
	public void terminate() {
		requests.terminate();
	}

	/** @return The number of requests which have not finished, including pending date hints. */
	int runningCount() {
		return requests.size();
	}
}
