package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * The directories and links in a layer.
 *
 * @param entries by absolute path
 * @param removed paths of lower layers that this layer deletes
 */
record LayerIndex(Map<String, Entry> entries, Set<String> removed) {
    /** @param link target if this is a symbolic link, else {@code null} */
    record Entry(int mode, long user, long group, long modified, String link) {}

    private static final String WHITEOUT = ".wh.";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static LayerIndex scan(Path layer) throws IOException {
        Map<String, Entry> entries = new HashMap<>();
        Set<String> removed = new HashSet<>();
        try (InputStream in = new BufferedInputStream(Files.newInputStream(layer));
                TarArchiveInputStream tar = new TarArchiveInputStream(new GZIPInputStream(in), "UTF-8")) {
            for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry()) {
                String path = ImageConfig.resolve("/", entry.getName());
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (name.startsWith(WHITEOUT)) {
                    removed.add(path.substring(0, path.length() - name.length()) + name.substring(WHITEOUT.length()));
                } else if (entry.isDirectory() || entry.isSymbolicLink()) {
                    entries.put(
                            path,
                            new Entry(
                                    entry.getMode() & 07777,
                                    entry.getLongUserId(),
                                    entry.getLongGroupId(),
                                    entry.getModTime().getTime(),
                                    entry.isSymbolicLink() ? entry.getLinkName() : null));
                }
            }
        }
        return new LayerIndex(entries, removed);
    }

    static LayerIndex load(Path file) throws IOException {
        return MAPPER.readValue(file.toFile(), LayerIndex.class);
    }

    /** Other builds can read and write the same file at any time. */
    void save(Path directory, String name) throws IOException {
        Path temp = Files.createTempFile(Files.createDirectories(directory), "index", ".tmp");
        MAPPER.writeValue(temp.toFile(), this);
        Files.move(temp, directory.resolve(name), StandardCopyOption.REPLACE_EXISTING);
    }
}
