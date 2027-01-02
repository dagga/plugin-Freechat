# Freechat

Freechat is a chat plugin for [Hyphanet](https://www.hyphanet.org/) (formerly Freenet).

It is a "half-minute chat": a message usually takes half a minute to a minute to reach the other
members of a room, never as fast as IRC. It uses:

- the [Web of Trust](https://github.com/hyphanet/plugin-WebOfTrust) plugin for identities and
  spam filtering, like Freetalk, Sone and Freemail;
- small SSK editions under a USK per identity and per room as its transport;
- a local IRC server as its first user interface, off by default, so that an ordinary IRC client can be used.

**Status:** early development. The plugin does not do anything useful yet. The design, the
latency measured on the real network and the work items are in the epic, issue #1.

## License

GNU General Public License, version 2, or at your option any later version. See
[LICENSE.md](LICENSE.md).
