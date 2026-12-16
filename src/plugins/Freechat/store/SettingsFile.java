/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import java.io.File;
import java.io.IOException;

import freenet.support.Logger;
import freenet.support.SimpleFieldSet;
import plugins.Freechat.ui.IrcSettings;

/**
 * The settings which the user chooses on the settings page, in the file {@value #FILE_NAME} of
 * the state directory, written as {@link StateFile} describes in non-critical mode:
 * <pre>
 * Version=1
 * IRC.Enabled=true
 * IRC.Port=6667
 * End
 * CRC32=&lt;checksum&gt;
 * </pre>
 * Every key but {@code Version} is optional: a missing one keeps its default, so that later
 * versions can add settings within the same version, as {@link StateStore} does. A missing file
 * gives the defaults. A file which is damaged or of a later version cannot be read: the caller
 * then uses the defaults, and tells the user, since losing the settings may turn the IRC server
 * on again. It never costs a message.
 *
 * Thread-safe.
 */
public final class SettingsFile {

	static final String FILE_NAME = "settings.sfs";
	static final int FORMAT_VERSION = 1;

	private static final String IRC_ENABLED = "IRC.Enabled";
	private static final String IRC_PORT = "IRC.Port";

	private final StateFile file;

	/** @param directory The state directory, which must exist. */
	public SettingsFile(File directory) {
		file = new StateFile(directory, FILE_NAME, false);
	}

	/**
	 * @return The settings of the IRC server, or {@link IrcSettings#DEFAULT} if none were saved.
	 * @throws IOException If the file exists but cannot be read: damaged, which sets it aside
	 *     (see {@link StateFile#read(StateFile.Decoder)}), or of a later version, which keeps it as
	 *     it is until the settings are saved again. It is logged.
	 */
	public synchronized IrcSettings readIrc() throws IOException {
		boolean exists = file.getFile().exists();
		IrcSettings settings;
		try {
			settings = file.read(SettingsFile::decodeIrc);
		} catch(IOException e) {
			Logger.error(this, "Freechat cannot read its settings in " + file.getFile() + ": "
				+ e, e);
			throw e;
		}
		if(settings != null)
			return settings;
		if(exists)
			throw new IOException(file.getFile() + " is damaged, it was set aside");
		return IrcSettings.DEFAULT;
	}

	/**
	 * Saves the settings of the IRC server.
	 *
	 * @throws IOException If they cannot be written; the file is unchanged then.
	 */
	public synchronized void writeIrc(IrcSettings settings) throws IOException {
		SimpleFieldSet fs = new SimpleFieldSet(true);
		fs.put("Version", FORMAT_VERSION);
		fs.put(IRC_ENABLED, settings.isEnabled());
		fs.put(IRC_PORT, settings.getPort());
		file.write(fs);
	}

	/** @throws IllegalArgumentException If a value is invalid: the file is set aside then. */
	private static IrcSettings decodeIrc(SimpleFieldSet fs) throws IOException {
		String version = fs.get("Version");
		if(version == null)
			throw new IOException("No version");
		int parsed;
		try {
			parsed = Integer.parseInt(version);
		} catch(NumberFormatException e) {
			throw new IOException("Invalid version: " + version);
		}
		if(parsed > FORMAT_VERSION) {
			throw new UnsupportedFormatException("Format version " + parsed
				+ " is of a later version of Freechat");
		}
		if(parsed < 1)
			throw new IOException("Invalid version: " + version);
		boolean enabled = IrcSettings.DEFAULT.isEnabled();
		String enabledValue = fs.get(IRC_ENABLED);
		if(enabledValue != null) {
			if(!enabledValue.equals("true") && !enabledValue.equals("false"))
				throw new IOException("Invalid " + IRC_ENABLED + ": " + enabledValue);
			enabled = enabledValue.equals("true");
		}
		int port = IrcSettings.DEFAULT.getPort();
		String portValue = fs.get(IRC_PORT);
		if(portValue != null) {
			try {
				port = Integer.parseInt(portValue);
			} catch(NumberFormatException e) {
				throw new IOException("Invalid " + IRC_PORT + ": " + portValue);
			}
		}
		return new IrcSettings(enabled, port);
	}
}
