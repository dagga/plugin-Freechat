/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A message of FCP 2: a name, lines {@code key=value}, and {@code EndMessage}, or {@code Data}
 * followed by {@code DataLength} bytes. The classes of fred for the messages can write what the
 * node sends and read what the client sends, but not the reverse, hence this one.
 */
final class FcpMessage {

	/** A line of a node is never near this long: something else than a node answers. */
	private static final int MAX_LINE = 64 * 1024;

	/** The announcements and the editions are at most 1024 bytes. */
	private static final int MAX_DATA = 1024 * 1024;

	final String name;

	private final Map<String, String> fields = new LinkedHashMap<String, String>();

	/** The data after the message, or null. */
	private byte[] data;

	FcpMessage(String name) {
		this.name = name;
	}

	FcpMessage put(String key, String value) {
		if(value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
			throw new IllegalArgumentException("Line break in " + key);
		fields.put(key, value);
		return this;
	}

	FcpMessage put(String key, long value) {
		return put(key, Long.toString(value));
	}

	FcpMessage put(String key, boolean value) {
		return put(key, Boolean.toString(value));
	}

	/** Adds the data, and the field DataLength. */
	FcpMessage setData(byte[] data) {
		this.data = data;
		return put("DataLength", data.length);
	}

	/** The value of a field, or null. */
	String get(String key) {
		return fields.get(key);
	}

	int getInt(String key, int defaultValue) {
		String value = fields.get(key);
		try {
			return value == null ? defaultValue : Integer.parseInt(value);
		} catch(NumberFormatException e) {
			return defaultValue;
		}
	}

	byte[] getData() {
		return data;
	}

	void writeTo(OutputStream out) throws IOException {
		StringBuilder text = new StringBuilder(name).append('\n');
		for(Map.Entry<String, String> field : fields.entrySet())
			text.append(field.getKey()).append('=').append(field.getValue()).append('\n');
		text.append(data == null ? "EndMessage" : "Data").append('\n');
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		bytes.write(text.toString().getBytes(StandardCharsets.UTF_8));
		if(data != null)
			bytes.write(data);
		out.write(bytes.toByteArray());
		out.flush();
	}

	/** @return The next message, or null at the end of the stream. */
	static FcpMessage readFrom(InputStream in) throws IOException {
		String name;
		do {
			name = readLine(in);
			if(name == null)
				return null;
		} while(name.isEmpty());
		FcpMessage message = new FcpMessage(name);
		while(true) {
			String line = readLine(in);
			if(line == null)
				throw new EOFException("The connection ended within " + name);
			if(line.equals("Data")) {
				int length = message.getInt("DataLength", -1);
				if(length < 0 || length > MAX_DATA)
					throw new IOException("DataLength of " + name + ": "
						+ message.get("DataLength"));
				message.data = new byte[length];
				new DataInputStream(in).readFully(message.data);
				return message;
			}
			int separator = line.indexOf('=');
			if(separator < 0) {
				if(line.startsWith("End"))
					return message;
				throw new IOException("Not FCP, in " + name);
			}
			message.fields.put(line.substring(0, separator), line.substring(separator + 1));
		}
	}

	private static String readLine(InputStream in) throws IOException {
		ByteArrayOutputStream line = new ByteArrayOutputStream();
		while(true) {
			int b = in.read();
			if(b == -1) {
				if(line.size() == 0)
					return null;
				throw new EOFException("The connection ended within a line");
			}
			if(b == '\n')
				break;
			if(line.size() >= MAX_LINE)
				throw new IOException("Line too long: not FCP");
			line.write(b);
		}
		String text = new String(line.toByteArray(), StandardCharsets.UTF_8);
		return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
	}
}
