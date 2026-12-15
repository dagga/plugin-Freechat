/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;

import freenet.support.Logger;
import freenet.support.SimpleFieldSet;

/**
 * A {@link SimpleFieldSet} stored in a file so that a crash of the node, at any moment, never
 * loses a version which {@link #write(SimpleFieldSet)} returned from.
 *
 * <h2>Format</h2>
 * The file is the text of the field set, as {@link SimpleFieldSet#toOrderedString()} writes it in
 * UTF-8 (lines {@code key=value}, then a line {@code End}), followed by one last line
 * {@code CRC32=<8 hex digits>}: the CRC-32 of all the bytes before that line. The checksum
 * detects a truncated or damaged file, which the end marker alone would not when the damage is
 * in the middle.
 *
 * <h2>Files</h2>
 * For a name {@code state.sfs} in a directory:
 * <ul>
 * <li>{@code state.sfs}: the current version.</li>
 * <li>{@code state.sfs.bak}: a second copy, written after the first. It is therefore the same
 *     version once a write completed, and the previous version while a write is in progress.
 *     Keeping the same version rather than always the previous one matters: if the main file
 *     were damaged later, a backup one version behind would give back a message number which was
 *     already published (protocol, section 4.3).</li>
 * <li>{@code state.sfs.tmp}: the file being written. It is renamed over its target only once it
 *     was entirely written and synced to the disk, so the target is always either the old or the
 *     new version, never a mix.</li>
 * <li>{@code state.sfs.corrupt}: a damaged main file which {@link #read(Decoder)} replaced with
 *     the backup, kept for inspection.</li>
 * </ul>
 *
 * Not thread-safe: the caller serializes the calls.
 */
final class StateFile {

	/** Turns a field set read from the disk into an object. It throws an {@link IOException} if
	 *  the content is invalid: {@link StateFile#read(Decoder)} then tries the backup. */
	interface Decoder<T> {
		T decode(SimpleFieldSet fieldSet) throws IOException;
	}

	static final String CHECKSUM_PREFIX = "CRC32=";
	static final String END_MARKER = "End";
	static final String BACKUP_SUFFIX = ".bak";
	static final String TEMPORARY_SUFFIX = ".tmp";
	static final String CORRUPT_SUFFIX = ".corrupt";

	private final File directory;
	private final File file;
	private final File backup;
	private final File temporary;
	private final File corrupt;

	StateFile(File directory, String name) {
		this.directory = directory;
		file = new File(directory, name);
		backup = new File(directory, name + BACKUP_SUFFIX);
		temporary = new File(directory, name + TEMPORARY_SUFFIX);
		corrupt = new File(directory, name + CORRUPT_SUFFIX);
	}

	File getFile() {
		return file;
	}

	File getBackup() {
		return backup;
	}

	/**
	 * Reads the file, or its backup if the file is missing or invalid.
	 *
	 * Falling back to the backup is logged as an error, and the damaged file is replaced with the
	 * backup at once, so that a second fault does not find both copies bad.
	 *
	 * @return null if neither the file nor its backup exists: nothing was ever written.
	 * @throws IOException if a copy exists but none is valid. The caller must not start from an
	 *     empty state then: it would number the messages from 0 again.
	 */
	<T> T read(Decoder<T> decoder) throws IOException {
		boolean fileExists = file.exists();
		boolean backupExists = backup.exists();
		if(!fileExists && !backupExists)
			return null;

		IOException fileError = null;
		if(fileExists) {
			try {
				return decode(decoder, parse(file));
			} catch(IOException e) {
				fileError = e;
				Logger.error(this, "Freechat state file " + file + " is invalid: " + e, e);
			}
		} else {
			Logger.error(this, "Freechat state file " + file + " is missing, but its backup "
				+ "exists.");
		}

		if(!backupExists)
			throw new IOException("Freechat state file " + file + " is invalid and has no "
				+ "backup", fileError);

		SimpleFieldSet fieldSet;
		T decoded;
		try {
			fieldSet = parse(backup);
			decoded = decode(decoder, fieldSet);
		} catch(IOException e) {
			Logger.error(this, "Backup " + backup + " is invalid too: " + e, e);
			IOException failure = new IOException("Freechat state file " + file
				+ " and its backup are both invalid", e);
			if(fileError != null)
				failure.addSuppressed(fileError);
			throw failure;
		}
		Logger.error(this, "Freechat state restored from the backup " + backup);
		restoreFromBackup(fieldSet);
		return decoded;
	}

	/** Writes both copies. When this returns, the new version survives a crash. */
	void write(SimpleFieldSet fieldSet) throws IOException {
		byte[] body = fieldSet.toOrderedString().getBytes(StandardCharsets.UTF_8);
		CRC32 crc = new CRC32();
		crc.update(body, 0, body.length);
		byte[] trailer = (CHECKSUM_PREFIX + String.format("%08x", crc.getValue()) + "\n")
			.getBytes(StandardCharsets.US_ASCII);
		writeAtomically(file, body, trailer);
		writeAtomically(backup, body, trailer);
	}

	private void restoreFromBackup(SimpleFieldSet fieldSet) {
		try {
			if(file.exists())
				move(file, corrupt);
			write(fieldSet);
		} catch(IOException e) {
			// The state was read: the next write will try again.
			Logger.error(this, "Cannot restore " + file + " from its backup: " + e, e);
		}
	}

	/** A value out of range, such as a negative number, is an invalid file as well. */
	private static <T> T decode(Decoder<T> decoder, SimpleFieldSet fieldSet) throws IOException {
		try {
			return decoder.decode(fieldSet);
		} catch(IllegalArgumentException e) {
			throw new IOException("Invalid value: " + e.getMessage(), e);
		}
	}

	/** Checks the checksum and the end marker, and parses the field set. */
	static SimpleFieldSet parse(File source) throws IOException {
		byte[] bytes = Files.readAllBytes(source.toPath());
		int length = bytes.length;
		if(length == 0 || bytes[length - 1] != '\n')
			throw new IOException(source + " is truncated: no line feed at its end");
		int trailerStart = length - 1;
		while(trailerStart > 0 && bytes[trailerStart - 1] != '\n')
			trailerStart--;
		String trailer = new String(bytes, trailerStart, length - 1 - trailerStart,
			StandardCharsets.US_ASCII);
		if(!trailer.startsWith(CHECKSUM_PREFIX))
			throw new IOException(source + " has no checksum line");
		long expected;
		try {
			expected = Long.parseLong(trailer.substring(CHECKSUM_PREFIX.length()), 16);
		} catch(NumberFormatException e) {
			throw new IOException(source + " has an invalid checksum line: " + trailer);
		}
		CRC32 crc = new CRC32();
		crc.update(bytes, 0, trailerStart);
		if(crc.getValue() != expected)
			throw new IOException(source + " is damaged: wrong checksum");

		String content = new String(bytes, 0, trailerStart, StandardCharsets.UTF_8);
		SimpleFieldSet fieldSet = new SimpleFieldSet(content, false, true, false);
		if(!END_MARKER.equals(fieldSet.getEndMarker()))
			throw new IOException(source + " has no end marker");
		return fieldSet;
	}

	private void writeAtomically(File target, byte[] body, byte[] trailer) throws IOException {
		FileOutputStream out = new FileOutputStream(temporary);
		try {
			out.write(body);
			out.write(trailer);
			out.getFD().sync();
		} finally {
			out.close();
		}
		move(temporary, target);
	}

	/** Renames atomically, then syncs the directory so that the rename itself survives a
	 *  crash. */
	private void move(File source, File target) throws IOException {
		try {
			Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
				StandardCopyOption.REPLACE_EXISTING);
		} catch(AtomicMoveNotSupportedException e) {
			Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		syncDirectory();
	}

	private void syncDirectory() {
		// Supported on Linux and macOS. Windows cannot open a directory: its renames are
		// journaled by NTFS, so there is nothing more to do there.
		try {
			FileChannel channel = FileChannel.open(directory.toPath(), StandardOpenOption.READ);
			try {
				channel.force(true);
			} finally {
				channel.close();
			}
		} catch(IOException e) {
			Logger.minor(this, "Cannot sync directory " + directory + ": " + e);
		}
	}
}
