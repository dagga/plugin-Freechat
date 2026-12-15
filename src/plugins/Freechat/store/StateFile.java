/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.store;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;

import freenet.support.Logger;
import freenet.support.SimpleFieldSet;

/**
 * A {@link SimpleFieldSet} stored in a file, in one of two modes:
 * <ul>
 * <li><b>Critical</b>: a crash of the node, at any moment, never loses a version which
 *     {@link #write(SimpleFieldSet)} returned from, and a damaged file falls back to a backup.
 *     For the counters, which must never go back.</li>
 * <li><b>Non-critical</b>: a single fsync and no backup. A crash may give back the previous
 *     version, and a damaged file is set aside and read as absent. For data whose loss only
 *     costs some work, such as the known members.</li>
 * </ul>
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
 * <li>{@code state.sfs.bak}, critical mode only: a second copy, written after the first. It is
 *     therefore the same version once a write completed, and the previous version while a write
 *     is in progress. Keeping the same version rather than always the previous one matters: if
 *     the main file were damaged later, a backup one version behind would give back a message
 *     number which was already published (protocol, section 4.3).</li>
 * <li>{@code state.sfs.tmp}: the file being written. It is renamed over its target only once it
 *     was entirely written and synced to the disk, so the target is always either the old or the
 *     new version, never a mix.</li>
 * <li>{@code state.sfs.corrupt-<time>}: a damaged file which was set aside, kept for
 *     inspection. The time, in milliseconds, keeps the earlier ones.</li>
 * </ul>
 *
 * <h2>Durability</h2>
 * On Linux and macOS, the directory is synced after each rename of a critical file, so that the
 * rename itself survives a power failure; a failure to sync it fails the write. Java cannot do
 * this on Windows: {@link Files#move} renames without MOVEFILE_WRITE_THROUGH, and a directory
 * cannot be opened to be synced. There the content of the new file is on the disk when a write
 * returns, but a power failure shortly after may undo the rename and give back the previous
 * version. This is a known limit on Windows. Windows also refuses a rename while an antivirus or
 * an indexer holds the target open, so a rename refused there is retried for a short while.
 *
 * Not thread-safe: the caller serializes the calls.
 */
final class StateFile {

	/** Turns a field set read from the disk into an object. It throws an {@link IOException} if
	 *  the content is invalid, or an {@link UnsupportedFormatException} if it is of a later
	 *  format. */
	interface Decoder<T> {
		T decode(SimpleFieldSet fieldSet) throws IOException;
	}

	static final String CHECKSUM_PREFIX = "CRC32=";
	static final String END_MARKER = "End";
	static final String BACKUP_SUFFIX = ".bak";
	static final String TEMPORARY_SUFFIX = ".tmp";
	static final String CORRUPT_SUFFIX = ".corrupt-";

	private static final boolean WINDOWS =
		System.getProperty("os.name", "").startsWith("Windows");

	/** Delays between the attempts of a rename refused on Windows, in milliseconds. */
	private static final long[] MOVE_RETRY_DELAYS = { 20, 50, 100, 200, 400, 800 };

	private final File directory;
	private final File file;
	private final File backup;
	private final File temporary;
	private final boolean critical;

	StateFile(File directory, String name, boolean critical) {
		this.directory = directory;
		this.critical = critical;
		file = new File(directory, name);
		backup = new File(directory, name + BACKUP_SUFFIX);
		temporary = new File(directory, name + TEMPORARY_SUFFIX);
	}

	File getFile() {
		return file;
	}

	File getBackup() {
		return backup;
	}

	/**
	 * Reads the file.
	 *
	 * In critical mode, if the file is missing or damaged, it reads the backup instead, logs an
	 * error, and replaces the damaged file with the backup at once, so that a second fault does
	 * not find both copies bad. If the file is valid but its backup is damaged or missing, the
	 * backup is rewritten.
	 *
	 * In non-critical mode, a damaged file is set aside, logged, and read as absent.
	 *
	 * @return null if nothing was ever written (or, in non-critical mode, the file was damaged).
	 * @throws UnsupportedFormatException if the file, or the backup which would replace it, is
	 *     of a later format. Neither is then changed.
	 * @throws IOException in critical mode, if a copy exists but none is valid. The caller must
	 *     not start from an empty state then: it would number the messages from 0 again.
	 */
	<T> T read(Decoder<T> decoder) throws IOException {
		return critical ? readCritical(decoder) : readNonCritical(decoder);
	}

	private <T> T readNonCritical(Decoder<T> decoder) throws IOException {
		if(!file.exists())
			return null;
		try {
			return decode(decoder, parse(file));
		} catch(UnsupportedFormatException e) {
			throw e;
		} catch(IOException e) {
			Logger.error(this, "Freechat file " + file + " is invalid, its content is lost: " + e,
				e);
			setAside(file);
			return null;
		}
	}

	private <T> T readCritical(Decoder<T> decoder) throws IOException {
		boolean fileExists = file.exists();
		boolean backupExists = backup.exists();
		if(!fileExists && !backupExists)
			return null;

		IOException fileError = null;
		if(fileExists) {
			try {
				SimpleFieldSet fieldSet = parse(file);
				T decoded = decode(decoder, fieldSet);
				repairBackupIfDamaged();
				return decoded;
			} catch(UnsupportedFormatException e) {
				throw e;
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
		} catch(UnsupportedFormatException e) {
			throw e;
		} catch(IOException e) {
			Logger.error(this, "Backup " + backup + " is invalid too: " + e, e);
			IOException failure = new IOException("Freechat state file " + file
				+ " and its backup are both invalid", e);
			if(fileError != null)
				failure.addSuppressed(fileError);
			throw failure;
		}
		Logger.error(this, "Freechat state restored from the backup " + backup);
		try {
			if(file.exists())
				setAside(file);
			write(fieldSet);
		} catch(IOException e) {
			// The state was read: the next write will try again.
			Logger.error(this, "Cannot restore " + file + " from its backup: " + e, e);
		}
		return decoded;
	}

	/** Rewrites the backup from the valid main file if it is missing or damaged. A backup which
	 *  is valid, even of a later format, is left alone. */
	private void repairBackupIfDamaged() {
		if(!backup.exists()) {
			// A crash between the first write of the file and the first of its backup.
			Logger.warning(this, "Backup " + backup + " is missing, writing it.");
		} else {
			try {
				parse(backup);
				return;
			} catch(IOException e) {
				Logger.error(this, "Backup " + backup + " is invalid, rewriting it: " + e, e);
			}
		}
		try {
			if(backup.exists())
				setAside(backup);
			byte[] bytes = Files.readAllBytes(file.toPath());
			writeAtomically(backup, bytes, new byte[0]);
		} catch(IOException e) {
			Logger.error(this, "Cannot rewrite the backup " + backup + ": " + e, e);
		}
	}

	/** Writes the file, and its backup in critical mode. In critical mode, when this returns,
	 *  the new version survives a crash. */
	void write(SimpleFieldSet fieldSet) throws IOException {
		byte[] body = fieldSet.toOrderedString().getBytes(StandardCharsets.UTF_8);
		CRC32 crc = new CRC32();
		crc.update(body, 0, body.length);
		byte[] trailer = (CHECKSUM_PREFIX + String.format("%08x", crc.getValue()) + "\n")
			.getBytes(StandardCharsets.US_ASCII);
		writeAtomically(file, body, trailer);
		if(critical)
			writeAtomically(backup, body, trailer);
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

	/** Renames a damaged file to a name of its own, never over an earlier damaged file. */
	private void setAside(File damaged) throws IOException {
		String prefix = damaged.getName() + CORRUPT_SUFFIX + System.currentTimeMillis();
		File target = new File(directory, prefix);
		for(int i = 1; target.exists(); i++)
			target = new File(directory, prefix + "-" + i);
		move(damaged, target, critical);
		Logger.error(this, "Damaged file kept as " + target);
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
		move(temporary, target, critical);
	}

	/** Renames atomically and, if asked, syncs the directory so that the rename itself
	 *  survives a crash. */
	private void move(File source, File target, boolean syncDirectory) throws IOException {
		for(int attempt = 0; ; attempt++) {
			try {
				try {
					Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
						StandardCopyOption.REPLACE_EXISTING);
				} catch(AtomicMoveNotSupportedException e) {
					Files.move(source.toPath(), target.toPath(),
						StandardCopyOption.REPLACE_EXISTING);
				}
				break;
			} catch(AccessDeniedException e) {
				// On Windows, an antivirus or an indexer which holds the target open makes the
				// rename fail for a moment. Elsewhere, it is a real lack of permission.
				if(!WINDOWS || attempt >= MOVE_RETRY_DELAYS.length)
					throw e;
				try {
					Thread.sleep(MOVE_RETRY_DELAYS[attempt]);
				} catch(InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw e;
				}
			}
		}
		if(syncDirectory)
			syncDirectory();
	}

	/**
	 * Syncs the directory, so that a rename in it is on the disk. On Windows it cannot be done,
	 * see the class description.
	 *
	 * The interrupt flag of the thread is cleared during the sync and restored afterwards: a
	 * {@link FileChannel} closes itself, without syncing, if its thread is interrupted, so a
	 * write by an interrupted thread would otherwise not be durable.
	 */
	private void syncDirectory() throws IOException {
		if(WINDOWS)
			return;
		boolean interrupted = Thread.interrupted();
		try {
			FileChannel channel = FileChannel.open(directory.toPath(), StandardOpenOption.READ);
			try {
				channel.force(true);
			} finally {
				channel.close();
			}
		} catch(IOException e) {
			Logger.error(this, "Cannot sync the directory " + directory + ": " + e, e);
			throw new IOException("Cannot sync the directory " + directory, e);
		} finally {
			if(interrupted)
				Thread.currentThread().interrupt();
		}
	}
}
