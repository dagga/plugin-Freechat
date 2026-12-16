/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * An IRC client for the tests, over a real socket. Every wait has a timeout, so that a test
 * fails instead of hanging; nothing waits for a fixed time.
 */
final class TestIrcClient implements Closeable {

	/** How long a test waits for a line it expects. */
	static final int TIMEOUT_MILLIS = 10000;

	private final Socket socket;
	private final BufferedReader in;
	private final OutputStream out;
	/** Every line read, in order. */
	final List<String> received = new ArrayList<String>();
	private int syncs = 0;

	TestIrcClient(int port) throws IOException {
		this(port, 0);
	}

	/** @param receiveBuffer The receive buffer of the socket, or 0 for the system's. */
	TestIrcClient(int port, int receiveBuffer) throws IOException {
		socket = new Socket();
		if(receiveBuffer > 0)
			socket.setReceiveBufferSize(receiveBuffer);
		socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port),
			TIMEOUT_MILLIS);
		socket.setSoTimeout(TIMEOUT_MILLIS);
		in = new BufferedReader(new InputStreamReader(socket.getInputStream(),
			StandardCharsets.UTF_8));
		out = socket.getOutputStream();
	}

	void send(String line) throws IOException {
		sendRaw((line + "\r\n").getBytes(StandardCharsets.UTF_8));
	}

	void sendRaw(byte[] bytes) throws IOException {
		out.write(bytes);
		out.flush();
	}

	/** @return The next line, or null if the server closed the connection. */
	String readLine() throws IOException {
		try {
			String line = in.readLine();
			if(line != null)
				received.add(line);
			return line;
		} catch(SocketTimeoutException e) {
			fail("Timed out; read so far: " + received);
			return null;
		}
	}

	/** Reads until a line contains the text, and returns that line. */
	String expect(String text) throws IOException {
		return readUntil(text).get(0);
	}

	/**
	 * Reads until a line contains the text.
	 *
	 * @return That line first, then the lines read before it.
	 */
	List<String> readUntil(String text) throws IOException {
		List<String> before = new ArrayList<String>();
		while(true) {
			String line = readLine();
			if(line == null)
				fail("Closed while waiting for \"" + text + "\"; read: " + received);
			if(line.contains(text)) {
				before.add(0, line);
				return before;
			}
			before.add(line);
		}
	}

	/**
	 * Sends a PING and reads until its PONG: the server handled everything it had queued for
	 * this client before.
	 *
	 * @return The lines read before the PONG.
	 */
	List<String> sync() throws IOException {
		String token = "sync" + (++syncs);
		send("PING :" + token);
		List<String> lines = readUntil(" PONG ");
		while(!lines.get(0).endsWith(token))
			lines = readUntil(" PONG ");
		return lines.subList(1, lines.size());
	}

	/** Registers with the nickname, and reads up to the end of the welcome. */
	void register(String nick) throws IOException {
		send("CAP LS 302");
		send("NICK " + nick);
		send("USER guest 0 * :Real Name");
		expect(" CAP * LS ");
		send("CAP END");
		expect(" 376 ");
	}

	/** Reads until the server closes the connection; fails if it does not. */
	void expectClosed() throws IOException {
		try {
			while(in.readLine() != null) {
				// Skip.
			}
		} catch(SocketTimeoutException e) {
			fail("Not closed by the server");
		} catch(IOException e) {
			// Reset by the server: closed too.
		}
	}

	@Override public void close() throws IOException {
		socket.close();
	}
}
