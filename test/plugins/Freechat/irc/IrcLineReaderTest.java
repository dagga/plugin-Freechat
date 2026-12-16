/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public final class IrcLineReaderTest {

	private static IrcLineReader reader(String text) {
		return new IrcLineReader(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
	}

	private static String repeat(char c, int count) {
		StringBuilder result = new StringBuilder(count);
		for(int i = 0; i < count; i++)
			result.append(c);
		return result.toString();
	}

	@Test public void readsLinesEndedByCrLfLfOrCr() throws Exception {
		IrcLineReader reader = reader("NICK a\r\nUSER b\nPING c\rQUIT");
		assertEquals("NICK a", reader.readLine());
		assertEquals("USER b", reader.readLine());
		assertEquals("PING c", reader.readLine());
		assertEquals("QUIT", reader.readLine());
		assertNull(reader.readLine());
		assertNull(reader.readLine());
	}

	@Test public void skipsEmptyLines() throws Exception {
		IrcLineReader reader = reader("\r\n\r\n\nPING x\r\n\r\n");
		assertEquals("PING x", reader.readLine());
		assertNull(reader.readLine());
	}

	@Test public void decodesUtf8AndReplacesInvalidSequences() throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		bytes.write("PRIVMSG #a :caf\u00e9 ".getBytes(StandardCharsets.UTF_8));
		bytes.write(new byte[] {(byte) 0xff, (byte) 0xc3, 'x', '\n'});
		bytes.write("PING ok\n".getBytes(StandardCharsets.UTF_8));
		IrcLineReader reader = new IrcLineReader(new ByteArrayInputStream(bytes.toByteArray()));
		assertEquals("PRIVMSG #a :caf\u00e9 \ufffd\ufffdx", reader.readLine());
		assertEquals("PING ok", reader.readLine());
	}

	@Test public void acceptsTheLongestLine() throws Exception {
		String longest = repeat('a', IrcLine.MAX_BYTES);
		IrcLineReader reader = reader(longest + "\r\nPING x\r\n");
		assertEquals(longest, reader.readLine());
		assertEquals("PING x", reader.readLine());
	}

	@Test public void refusesALongerLineAndKeepsTheNextOnes() throws Exception {
		IrcLineReader reader = reader(repeat('a', 100000) + "\r\nPING x\r\n"
			+ repeat('b', IrcLine.MAX_BYTES + 1) + "\nPING y");
		try {
			reader.readLine();
			fail();
		} catch(IrcLineReader.LineTooLongException e) {
			// Expected.
		}
		assertEquals("PING x", reader.readLine());
		try {
			reader.readLine();
			fail();
		} catch(IrcLineReader.LineTooLongException e) {
			// Expected.
		}
		assertEquals("PING y", reader.readLine());
		assertNull(reader.readLine());
	}

	@Test public void endsInsideALongLine() throws Exception {
		IrcLineReader reader = reader(repeat('a', 1000));
		try {
			reader.readLine();
			fail();
		} catch(IrcLineReader.LineTooLongException e) {
			// Expected.
		}
		assertNull(reader.readLine());
	}

	@Test public void readsOneByteAtATime() throws Exception {
		// A character of 2 bytes, one of 4, and CR LF are all split between two reads.
		final byte[] bytes = "PRIVMSG #a :\u00e9\ud83d\ude00\r\nPING x\r\n"
			.getBytes(StandardCharsets.UTF_8);
		InputStream in = new InputStream() {
			private int position = 0;

			@Override public int read() {
				return position < bytes.length ? bytes[position++] & 0xff : -1;
			}

			@Override public int read(byte[] b, int off, int len) {
				if(position >= bytes.length)
					return -1;
				b[off] = bytes[position++];
				return 1;
			}
		};
		IrcLineReader reader = new IrcLineReader(in);
		assertEquals("PRIVMSG #a :\u00e9\ud83d\ude00", reader.readLine());
		assertEquals("PING x", reader.readLine());
		assertNull(reader.readLine());
	}

	@Test public void keepsThePartOfALineAcrossATimeout() throws Exception {
		// Gives "PI", times out once, then gives "NG x\n".
		InputStream in = new InputStream() {
			private int calls = 0;
			private final byte[][] parts = {
				"PI".getBytes(StandardCharsets.US_ASCII), null,
				"NG x\n".getBytes(StandardCharsets.US_ASCII)};

			@Override public int read() {
				throw new UnsupportedOperationException();
			}

			@Override public int read(byte[] b, int off, int len) throws IOException {
				if(calls >= parts.length)
					return -1;
				byte[] part = parts[calls++];
				if(part == null)
					throw new SocketTimeoutException();
				System.arraycopy(part, 0, b, off, part.length);
				return part.length;
			}
		};
		IrcLineReader reader = new IrcLineReader(in);
		try {
			reader.readLine();
			fail();
		} catch(SocketTimeoutException e) {
			// Expected.
		}
		assertEquals("PING x", reader.readLine());
	}
}
