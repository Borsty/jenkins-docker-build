package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Looks up directories in the base image, from the top layer down. Reads only as many layers as needed and remembers
 * what is in them for the next builds.
 */
class BaseFiles {
    private final Repository repository;
    private final List<JsonNode> layers;
    private final Path cache;
    private final Path temp;
    private final Map<String, LayerIndex> indexes = new HashMap<>();

    BaseFiles(Repository repository, List<JsonNode> layers, Path cache, Path temp) {
        this.repository = repository;
        this.layers = layers;
        this.cache = cache;
        this.temp = temp;
    }

    /** The directory or symbolic link at a path, {@code null} if there is none. */
    LayerIndex.Entry find(String path) throws IOException {
        for (int i = layers.size() - 1; i >= 0; i--) {
            LayerIndex index = index(layers.get(i));
            LayerIndex.Entry entry = index.entries().get(path);
            if (entry != null) {
                return entry;
            }
            if (index.removed().stream().anyMatch(gone -> path.equals(gone) || path.startsWith(gone + "/"))) {
                return null;
            }
        }
        return null;
    }

    boolean isDirectory(String path) throws IOException {
        LayerIndex.Entry entry = find(path);
        return entry != null && entry.link() == null;
    }

    private LayerIndex index(JsonNode layer) throws IOException {
        String digest = layer.path("digest").asText();
        LayerIndex index = indexes.get(digest);
        if (index == null) {
            String name = digest.replace(':', '-') + ".json";
            Path file = cache.resolve(name);
            if (Files.exists(file)) {
                index = LayerIndex.load(file);
            } else {
                index = download(layer, digest);
                index.save(cache, name);
            }
            indexes.put(digest, index);
        }
        return index;
    }

    private LayerIndex download(JsonNode layer, String digest) throws IOException {
        String type = layer.path("mediaType").asText();
        if (!type.endsWith("gzip")) {
            throw new IOException("Cannot read a layer of the base image, its format is " + type);
        }
        Path file = Files.createTempFile(temp, "base-", ".tar.gz");
        try {
            try (OutputStream out = Files.newOutputStream(file)) {
                repository.pullLater(digest).writeTo(out);
            }
            return LayerIndex.scan(file);
        } finally {
            Files.delete(file);
        }
    }
}
