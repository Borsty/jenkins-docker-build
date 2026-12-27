package io.jenkins.plugins.dockerbuild;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;

/**
 * A layer as a compressed archive. It has no entries for the parent directories, so those of the base image keep their
 * owner and mode.
 *
 * @param digest of the compressed archive
 * @param uncompressedDigest of the archive itself, goes to the image configuration
 * @param contentSize of all files in it
 */
record LayerFile(Path file, String digest, String uncompressedDigest, long contentSize) {
    private static final int EXECUTABLE = 0755;
    private static final int PLAIN = 0644;

    static LayerFile write(Path file, List<CopyInstruction.Entry> entries, CopyInstruction copy) throws IOException {
        MessageDigest compressed = sha256();
        MessageDigest uncompressed = sha256();
        long size = 0;
        try (OutputStream out = new DigestOutputStream(Files.newOutputStream(file), compressed);
                OutputStream gzip = new GZIPOutputStream(out);
                TarArchiveOutputStream tar =
                        new TarArchiveOutputStream(new DigestOutputStream(gzip, uncompressed), "UTF-8")) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            tar.setAddPaxHeadersForNonAsciiNames(true);
            for (CopyInstruction.Entry entry : entries) {
                size += add(tar, entry, copy);
            }
        }
        return new LayerFile(file, format(compressed), format(uncompressed), size);
    }

    private static long add(TarArchiveOutputStream tar, CopyInstruction.Entry entry, CopyInstruction copy)
            throws IOException {
        Path source = entry.source();
        String name = entry.target().substring(1);
        boolean link = Files.isSymbolicLink(source);
        boolean directory = !link && Files.isDirectory(source);
        TarArchiveEntry header = link
                ? new TarArchiveEntry(name, TarConstants.LF_SYMLINK)
                : new TarArchiveEntry(directory ? name + "/" : name);
        header.setModTime(
                Files.getLastModifiedTime(source, LinkOption.NOFOLLOW_LINKS).toMillis() / 1000 * 1000);
        header.setIds(copy.getUser(), copy.getGroup());
        long size = 0;
        if (link) {
            header.setLinkName(Files.readSymbolicLink(source).toString());
        } else {
            header.setMode(copy.getMode() != null ? copy.getMode() : modeOf(source));
            size = directory ? 0 : Files.size(source);
            header.setSize(size);
        }
        tar.putArchiveEntry(header);
        if (size > 0) {
            Files.copy(source, tar);
        }
        tar.closeArchiveEntry();
        return size;
    }

    private static int modeOf(Path file) throws IOException {
        if (!file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return Files.isDirectory(file) ? EXECUTABLE : PLAIN;
        }
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
        int mode = 0;
        for (PosixFilePermission permission : PosixFilePermission.values()) { // from owner read to others execute
            mode = mode << 1 | (permissions.contains(permission) ? 1 : 0);
        }
        return mode;
    }

    static String digestOf(byte[] content) {
        MessageDigest digest = sha256();
        digest.update(content);
        return format(digest);
    }

    private static String format(MessageDigest digest) {
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
