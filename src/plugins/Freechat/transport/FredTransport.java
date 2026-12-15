/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.transport;

import freenet.pluginmanager.PluginRespirator;

/**
 * The transport of Freechat over fred: its {@link EditionInserter}, {@link EditionFetcher} and
 * {@link LatestEditionLookup}. The room engine depends only on these interfaces, so that it can be
 * tested with fakes.
 *
 * All the inserts and requests are real time and of interactive priority, see doc/protocol.md
 * sections 5 and 6. None is persistent: Freechat starts its requests again after a restart.
 */
public final class FredTransport {

	private final EditionInserter inserter;

	private final EditionFetcher fetcher;

	private final LatestEditionLookup lookup;

	/** To be created once the node runs, for example in {@code runPlugin()}. */
	public FredTransport(PluginRespirator pluginRespirator) {
		this(new PluginFredNode(pluginRespirator.getNode()));
	}

	FredTransport(FredNode node) {
		inserter = new FredEditionInserter(node);
		fetcher = new FredEditionFetcher(node);
		lookup = new FredLatestEditionLookup(node);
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
}
