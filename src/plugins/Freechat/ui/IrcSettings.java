/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui;

/**
 * The settings of the local IRC server which the user chooses: whether it runs, and its port.
 * It always listens on the loopback address, without a password. A plain immutable value, which
 * the settings page edits and {@code store.SettingsFile} keeps.
 */
public final class IrcSettings {

	/** The usual port of IRC. */
	public static final int DEFAULT_PORT = 6667;
	public static final int MIN_PORT = 1;
	public static final int MAX_PORT = 65535;
	/** The ports below this one usually need the rights of an administrator. */
	public static final int FIRST_UNPRIVILEGED_PORT = 1024;

	/** Off, with the usual port of IRC: the settings until the user changes them. The server has
	 *  no password, so it only opens a port once the user wants it. */
	public static final IrcSettings DEFAULT = new IrcSettings(false, DEFAULT_PORT);

	private final boolean enabled;
	private final int port;

	/**
	 * @param port The TCP port, from {@link #MIN_PORT} to {@link #MAX_PORT}, even if the server
	 *     is off: it is kept for when it is on again.
	 * @throws IllegalArgumentException If the port is out of range.
	 */
	public IrcSettings(boolean enabled, int port) {
		if(port < MIN_PORT || port > MAX_PORT)
			throw new IllegalArgumentException("Invalid port: " + port);
		this.enabled = enabled;
		this.port = port;
	}

	/** @return Whether the server runs. */
	public boolean isEnabled() {
		return enabled;
	}

	public int getPort() {
		return port;
	}

	/** @return Whether the port usually needs the rights of an administrator. */
	public boolean isPrivilegedPort() {
		return port < FIRST_UNPRIVILEGED_PORT;
	}

	@Override public boolean equals(Object o) {
		if(!(o instanceof IrcSettings))
			return false;
		IrcSettings other = (IrcSettings)o;
		return enabled == other.enabled && port == other.port;
	}

	@Override public int hashCode() {
		return (enabled ? 1 : 0) * 65536 + port;
	}

	@Override public String toString() {
		return "IRC " + (enabled ? "on" : "off") + ", port " + port;
	}
}
