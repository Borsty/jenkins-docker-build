package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.cloud.tools.jib.blob.Blobs;
import hudson.FilePath;
import hudson.Util;
import hudson.model.TaskListener;
import hudson.remoting.VirtualChannel;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import jenkins.MasterToSlaveFileCallable;

/** Builds and pushes an image on the agent. */
class ImageBuild extends MasterToSlaveFileCallable<BuiltImage> {
    private static final long serialVersionUID = 1L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final BuildRequest request;
    private final FilePath temp;
    private final FilePath cache;
    private final TaskListener listener;

    ImageBuild(BuildRequest request, FilePath temp, FilePath cache, TaskListener listener) {
        this.request = request;
        this.temp = temp;
        this.cache = cache;
        this.listener = listener;
    }

    @Override
    public BuiltImage invoke(File context, VirtualChannel channel) throws IOException {
        long start = System.nanoTime();
        Path directory = Files.createTempDirectory(Files.createDirectories(Path.of(temp.getRemote())), "docker-build-");
        try (Repository base = Repository.forPull(request.base(), request.baseLogin());
                Repository target = Repository.forPush(request.target(), mountFrom(), request.targetLogin())) {
            BuiltImage image = build(context.toPath(), directory, base, target);
            image.setMillis((System.nanoTime() - start) / 1_000_000);
            return image;
        } finally {
            Util.deleteRecursive(directory.toFile());
        }
    }

    private BuiltImage build(Path context, Path directory, Repository base, Repository target) throws IOException {
        Repository.PulledManifest pulled = base.pullManifest();
        ImageManifest manifest = pulled.manifest();
        ObjectNode baseConfig = (ObjectNode)
                MAPPER.readTree(base.pull(manifest.config().path("digest").asText()));
        Instant baseCreated = ImageConfig.readCreated(baseConfig);
        ImageConfig config = new ImageConfig(baseConfig, request.created());
        log("FROM " + request.base() + " (" + pulled.digest() + ")");
        List<JsonNode> baseLayers = new ArrayList<>();
        manifest.layers().forEach(baseLayers::add);
        BaseFiles baseFiles = new BaseFiles(base, baseLayers, Path.of(cache.getRemote()), directory);

        List<LayerFile> added = new ArrayList<>();
        for (Instruction instruction : request.dockerfile().instructions()) {
            if (instruction.keyword().equals("COPY")) {
                Path file = directory.resolve("layer-" + added.size() + ".tar.gz");
                LayerFile layer = copy(context, instruction, config, baseFiles, file);
                added.add(layer);
                config.addLayer(instruction, layer.uncompressedDigest());
                manifest.addLayer(layer, Files.size(file));
            } else {
                config.apply(instruction, request.dockerfile(), request.buildArguments());
                log(instruction.toString());
            }
        }
        byte[] configBytes = MAPPER.writeValueAsBytes(config.toJson());
        String configDigest = LayerFile.digestOf(configBytes);
        manifest.setConfig(configDigest, configBytes.length);

        int uploaded = pushBaseLayers(baseLayers, base, target) + pushLayers(added, target);
        target.push(configDigest, Blobs.from(new ByteArrayInputStream(configBytes)), null);
        BuiltImage image = new BuiltImage(request, LayerFile.digestOf(manifest.toBytes()), pulled.digest());
        for (String tag : request.tags()) {
            target.tag(manifest, tag);
        }
        image.setBaseCreated(baseCreated);
        image.setSizes(
                manifest.totalSize(),
                added.stream().mapToLong(LayerFile::contentSize).sum());
        image.setLayers(manifest.layers().size(), uploaded);
        return image;
    }

    private LayerFile copy(Path context, Instruction instruction, ImageConfig config, BaseFiles baseFiles, Path file)
            throws IOException {
        CopyInstruction copy = new CopyInstruction(instruction, config::variable, config.workingDirectory());
        List<CopyInstruction.Entry> entries =
                copy.findFiles(context, path -> path.equals(config.workingDirectory()) || baseFiles.isDirectory(path));
        LayerFile layer = LayerFile.write(file, entries, copy, baseFiles);
        String target = entries.size() == 1 ? entries.get(0).target() : entries.size() + " files";
        log(instruction + " → " + target + " (" + BuiltImage.format(layer.contentSize()) + ")");
        return layer;
    }

    /** Returns how many layers the registry did not have yet. */
    private int pushBaseLayers(List<JsonNode> layers, Repository base, Repository target) throws IOException {
        int pushed = 0;
        for (JsonNode layer : layers) {
            String digest = layer.path("digest").asText();
            if (!target.has(digest)) {
                log("Copying layer " + digest + " of the base image ("
                        + BuiltImage.format(layer.path("size").asLong()) + ")");
                target.push(digest, base.pullLater(digest), mountFrom());
                pushed++;
            }
        }
        return pushed;
    }

    private static int pushLayers(List<LayerFile> layers, Repository target) throws IOException {
        int pushed = 0;
        for (LayerFile layer : layers) {
            if (!target.has(layer.digest())) {
                target.push(layer);
                pushed++;
            }
        }
        return pushed;
    }

    /** Inside of one registry, layers need no download. */
    private String mountFrom() {
        boolean sameRegistry = request.base().registry().equals(request.target().registry());
        return sameRegistry ? request.base().repository() : null;
    }

    private void log(String line) {
        listener.getLogger().println("[Docker] " + line);
    }
}
