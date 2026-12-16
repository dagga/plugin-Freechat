/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Reads the lines which an IRC client sends, never holding more than one line of
 * {@link IrcLine#MAX_LINE_BYTES} in memory, whatever the client sends.
 *
 * A line ends with CR, LF or both, as RFC 1459 allows; empty lines are skipped. It is decoded
 * as UTF-8, the only encoding of Freechat: an invalid sequence becomes U+FFFD, so that the
 * rest of the line is kept. A line longer than {@link IrcLine#MAX_BYTES} without its end is
 * refused with a {@link LineTooLongException}, and the rest of it, up to its end, is skipped.
 *
 * Not thread-safe: one thread reads a connection.
 */
public final class IrcLineReader {

	/** A line was longer than {@link IrcLine#MAX_BYTES}: it is dropped, the next ones are not. */
	public static final class LineTooLongException extends Exception {
		private static final long serialVersionUID = 1L;

		LineTooLongException() {
			super("Line longer than " + IrcLine.MAX_BYTES + " bytes");
		}
	}

	private final InputStream in;
	private final byte[] line = new byte[IrcLine.MAX_BYTES];
	private final byte[] buffer = new byte[4096];
	private int bufferStart = 0;
	private int bufferEnd = 0;
	private int length = 0;
	/** Whether the rest of a line which was too long is being skipped. */
	private boolean skipping = false;

	public IrcLineReader(InputStream in) {
		if(in == null)
			throw new NullPointerException();
		this.in = in;
	}

	/**
	 * @return The next line which is not empty, without its end, or null at the end of the
	 *     stream. A last line without its end is returned too.
	 * @throws LineTooLongException If the next line is too long: it is not returned, and the
	 *     next call skips the rest of it.
	 * @throws IOException If the stream fails, for example on a socket timeout: the part of
	 *     the line read so far is kept for the next call.
	 */
	public String readLine() throws IOException, LineTooLongException {
		while(true) {
			if(bufferStart == bufferEnd) {
				int read = in.read(buffer, 0, buffer.length);
				if(read < 0) {
					if(length == 0 || skipping) {
						length = 0;
						return null;
					}
					return takeLine();
				}
				bufferStart = 0;
				bufferEnd = read;
			}
			byte b = buffer[bufferStart++];
			if(b == '\r' || b == '\n') {
				if(skipping) {
					skipping = false;
					length = 0;
				} else if(length > 0)
					return takeLine();
				continue;
			}
			if(skipping)
				continue;
			if(length == line.length) {
				skipping = true;
				length = 0;
				throw new LineTooLongException();
			}
			line[length++] = b;
		}
	}

	private String takeLine() {
		// new String() replaces every invalid sequence of UTF-8 with U+FFFD.
		String result = new String(line, 0, length, StandardCharsets.UTF_8);
		length = 0;
		return result;
	}
}
