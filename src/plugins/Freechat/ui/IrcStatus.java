/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui;

/**
 * What the user should know of the local IRC server: whether it runs, where it listens, or why
 * it does not run. The plugin gives it to the web pages, which thus know nothing of the server
 * itself. Immutable.
 */
public final class IrcStatus {

	/** Whether the server runs. */
	public enum State {
		/** It listens on {@link #getAddress()}, port {@link #getPort()}. */
		RUNNING,
		/** It could not open the port {@link #getPort()}, for the {@link #getReason()}. */
		FAILED,
		/** The user turned it off in the settings. */
		DISABLED,
		/** It is not started yet, or stopped. */
		STOPPED
	}

	private static final IrcStatus STOPPED = new IrcStatus(State.STOPPED, null, 0, null, null);
	private static final IrcStatus DISABLED = new IrcStatus(State.DISABLED, null, 0, null, null);

	private final State state;
	private final String address;
	private final int port;
	private final String reason;
	private final String settingsProblem;

	private IrcStatus(State state, String address, int port, String reason,
			String settingsProblem) {
		this.state = state;
		this.address = address;
		this.port = port;
		this.reason = reason;
		this.settingsProblem = settingsProblem;
	}

	/**
	 * @param address The address listened on, as text, such as "127.0.0.1".
	 * @param port The port listened on.
	 */
	public static IrcStatus running(String address, int port) {
		if(address == null)
			throw new NullPointerException();
		return new IrcStatus(State.RUNNING, address, checkPort(port), null, null);
	}

	/**
	 * @param port The port which could not be opened.
	 * @param reason Why, as the system tells it, such as "Address already in use".
	 */
	public static IrcStatus failed(int port, String reason) {
		if(reason == null)
			throw new NullPointerException();
		return new IrcStatus(State.FAILED, null, checkPort(port), reason, null);
	}

	public static IrcStatus stopped() {
		return STOPPED;
	}

	public static IrcStatus disabled() {
		return DISABLED;
	}

	/**
	 * @param problem Why the saved settings could not be read, so that the defaults are in use.
	 * @return The same status, which also tells that.
	 */
	public IrcStatus withSettingsProblem(String problem) {
		if(problem == null)
			throw new NullPointerException();
		return new IrcStatus(state, address, port, reason, problem);
	}

	private static int checkPort(int port) {
		if(port < 1 || port > 65535)
			throw new IllegalArgumentException("Invalid port: " + port);
		return port;
	}

	public State getState() {
		return state;
	}

	/** @return The address listened on if it runs, else null. */
	public String getAddress() {
		return address;
	}

	/** @return The port listened on, or which could not be opened; 0 otherwise. */
	public int getPort() {
		return port;
	}

	/** @return Why the port could not be opened if it failed, else null. */
	public String getReason() {
		return reason;
	}

	/**
	 * @return Why the saved settings could not be read, so that the defaults are in use, or null
	 *     if they were read or none were saved.
	 */
	public String getSettingsProblem() {
		return settingsProblem;
	}

	@Override public String toString() {
		switch(state) {
			case RUNNING:
				return "IRC server listening on " + address + ":" + port;
			case FAILED:
				return "IRC server failed on port " + port + ": " + reason;
			case DISABLED:
				return "IRC server disabled";
			default:
				return "IRC server stopped";
		}
	}
}
