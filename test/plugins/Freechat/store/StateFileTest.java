/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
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

public final class StateFileTest {

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	private File directory;
	private StateFile stateFile;

	private static final StateFile.Decoder<String> VALUE = fs -> {
		String value = fs.get("Value");
		if(value == null)
			throw new IOException("No value");
		return value;
	};

	@Before
	public void setUp() throws IOException {
		directory = folder.newFolder();
		stateFile = new StateFile(directory, "test.sfs");
	}

	private void write(String value) throws IOException {
		SimpleFieldSet fs = new SimpleFieldSet(true);
		fs.putSingle("Value", value);
		stateFile.write(fs);
	}

	@Test
	public void testNothingWrittenReadsAsNull() throws IOException {
		assertNull(stateFile.read(VALUE));
	}

	@Test
	public void testFormatIsTheFieldSetFollowedByItsChecksum() throws IOException {
		write("a b=c");
		String content = new String(Files.readAllBytes(stateFile.getFile().toPath()),
			StandardCharsets.UTF_8);
		assertTrue(content, content.matches("Value=a b=c\nEnd\nCRC32=[0-9a-f]{8}\n"));
		assertEquals("a b=c", stateFile.read(VALUE));
	}

	/** Once a write returned, the backup holds the same version: falling back to it never
	 *  loses the last change. */
	@Test
	public void testBackupHoldsTheSameVersionAndNoTemporaryFileIsLeft() throws IOException {
		write("1");
		write("2");
		assertArrayEquals(Files.readAllBytes(stateFile.getFile().toPath()),
			Files.readAllBytes(stateFile.getBackup().toPath()));
		assertFalse(new File(directory, "test.sfs" + StateFile.TEMPORARY_SUFFIX).exists());
	}

	@Test
	public void testDamageInTheMiddleIsDetectedByTheChecksum() throws IOException {
		write("12345");
		File file = stateFile.getFile();
		byte[] bytes = Files.readAllBytes(file.toPath());
		bytes[7] = '9';
		Files.write(file.toPath(), bytes);
		try {
			StateFile.parse(file);
			fail();
		} catch(IOException e) {
			assertTrue(e.getMessage(), e.getMessage().contains("checksum"));
		}
		assertEquals("12345", stateFile.read(VALUE));
	}

	@Test
	public void testFallbackKeepsTheDamagedFileAndRepairsIt() throws IOException {
		write("v");
		Files.write(stateFile.getFile().toPath(), "garbage".getBytes(StandardCharsets.US_ASCII));
		assertEquals("v", stateFile.read(VALUE));
		File corrupt = new File(directory, "test.sfs" + StateFile.CORRUPT_SUFFIX);
		assertEquals("garbage", new String(Files.readAllBytes(corrupt.toPath()),
			StandardCharsets.US_ASCII));
		StateFile.parse(stateFile.getFile());
	}

	@Test
	public void testDecodingErrorFallsBackToTheBackup() throws IOException {
		write("good");
		SimpleFieldSet bad = new SimpleFieldSet(true);
		bad.putSingle("Other", "x");
		// Write a valid file which the decoder refuses, keeping the good backup.
		byte[] backup = Files.readAllBytes(stateFile.getBackup().toPath());
		stateFile.write(bad);
		Files.write(stateFile.getBackup().toPath(), backup);
		assertEquals("good", stateFile.read(VALUE));
	}

	@Test
	public void testBothCopiesInvalidThrows() throws IOException {
		write("v");
		Files.write(stateFile.getFile().toPath(), new byte[0]);
		Files.write(stateFile.getBackup().toPath(), "End\n".getBytes(StandardCharsets.US_ASCII));
		try {
			stateFile.read(VALUE);
			fail();
		} catch(IOException e) {
			// Expected.
		}
	}
}
