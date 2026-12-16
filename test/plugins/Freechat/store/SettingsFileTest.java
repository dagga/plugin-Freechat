/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import freenet.support.SimpleFieldSet;
import plugins.Freechat.ui.IrcSettings;

public final class SettingsFileTest {

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private File directory;
	private SettingsFile settings;

	@Before
	public void setUp() throws IOException {
		directory = folder.newFolder();
		settings = new SettingsFile(directory);
	}

	private File file() {
		return new File(directory, SettingsFile.FILE_NAME);
	}

	/** Writes a valid file with the given lines, as a later or an earlier version could. */
	private void writeRaw(String... lines) throws IOException {
		SimpleFieldSet fs = new SimpleFieldSet(true);
		for(int i = 0; i < lines.length; i += 2)
			fs.putSingle(lines[i], lines[i + 1]);
		new StateFile(directory, SettingsFile.FILE_NAME, false).write(fs);
	}

	/** Asserts that the file cannot be read. */
	private void assertUnreadable() {
		try {
			settings.readIrc();
			fail();
		} catch(IOException e) {
			// Expected.
		}
	}

	@Test
	public void testDefaultsWithoutFile() throws IOException {
		assertEquals(IrcSettings.DEFAULT, settings.readIrc());
		assertFalse(file().exists());
	}

	@Test
	public void testWriteAndRead() throws IOException {
		settings.writeIrc(new IrcSettings(false, 6697));
		assertEquals(new IrcSettings(false, 6697), settings.readIrc());
		assertEquals(new IrcSettings(false, 6697), new SettingsFile(directory).readIrc());
		String text = new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8);
		assertTrue(text, text.startsWith("Version=1\nIRC.Enabled=false\nIRC.Port=6697\nEnd\n"));
	}

	@Test
	public void testMissingKeysKeepTheirDefaults() throws IOException {
		writeRaw("Version", "1", "IRC.Port", "7000");
		assertEquals(new IrcSettings(true, 7000), settings.readIrc());
		writeRaw("Version", "1", "IRC.Enabled", "false");
		assertEquals(new IrcSettings(false, 6667), settings.readIrc());
	}

	@Test
	public void testInvalidValuesAreUnreadable() throws IOException {
		String[][] invalid = { { "Version", "1", "IRC.Port", "0" },
			{ "Version", "1", "IRC.Port", "65536" }, { "Version", "1", "IRC.Port", "x" },
			{ "Version", "1", "IRC.Enabled", "yes" }, { "IRC.Port", "7000" },
			{ "Version", "0" } };
		for(String[] lines : invalid) {
			writeRaw(lines);
			assertUnreadable();
			// Set aside, as every damaged file which is not critical: absent next time.
			assertFalse(file().exists());
			assertEquals(IrcSettings.DEFAULT, settings.readIrc());
		}
	}

	@Test
	public void testDamagedFileIsUnreadable() throws IOException {
		settings.writeIrc(new IrcSettings(false, 6697));
		byte[] bytes = Files.readAllBytes(file().toPath());
		bytes[bytes.length / 2] ^= 1;
		Files.write(file().toPath(), bytes);
		assertUnreadable();
		assertEquals(1, directory.list((dir, name) -> name.startsWith(SettingsFile.FILE_NAME
			+ ".corrupt-")).length);
		settings.writeIrc(new IrcSettings(true, 6697));
		assertEquals(new IrcSettings(true, 6697), settings.readIrc());
	}

	@Test
	public void testLaterVersionIsUnreadableAndKept() throws IOException {
		writeRaw("Version", "2", "IRC.Port", "7000");
		byte[] before = Files.readAllBytes(file().toPath());
		assertUnreadable();
		assertArrayEquals(before, Files.readAllBytes(file().toPath()));
	}

	@Test
	public void testWriteFailure() {
		SettingsFile missing = new SettingsFile(new File(directory, "missing"));
		try {
			missing.writeIrc(IrcSettings.DEFAULT);
			fail();
		} catch(IOException e) {
			// Expected.
		}
	}
}
