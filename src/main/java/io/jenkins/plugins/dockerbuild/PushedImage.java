package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import jenkins.security.MasterToSlaveCallable;

/**
 * Asks the registry about an image that Docker has pushed.
 */
class PushedImage extends MasterToSlaveCallable<BuiltImage, IOException> {
    private static final long serialVersionUID = 1L;

    private final ImageName image;
    private final RegistryLogin login;
    private final ImageName base;
    private final RegistryLogin baseLogin;
    private final List<String> tags;
    private final int newLayers;
    private final long started;

    /** @param base {@code null} for {@code FROM scratch} */
    PushedImage(
            ImageName image,
            RegistryLogin login,
            ImageName base,
            RegistryLogin baseLogin,
            List<String> tags,
            int newLayers,
            long started) {
        this.image = image;
        this.login = login;
        this.base = base;
        this.baseLogin = baseLogin;
        this.tags = tags;
        this.newLayers = newLayers;
        this.started = started;
    }

    @Override
    public BuiltImage call() throws IOException {
        ImageManifest manifest;
        try (Repository repository = Repository.forPull(image, login)) {
            manifest = repository.pullManifest().manifest();
        }
        long baseSize = 0;
        Instant baseCreated = null;
        String baseDigest = null;
        if (base != null) {
            try (Repository repository = Repository.forPull(base, baseLogin)) {
                Repository.PulledManifest pulled = repository.pullManifest();
                baseDigest = pulled.digest();
                baseSize = pulled.manifest().totalSize();
                String config = pulled.manifest().config().path("digest").asText();
                baseCreated = ImageConfig.readCreated(new ObjectMapper().readTree(repository.pull(config)));
            }
        }
        BuiltImage built = new BuiltImage(
                image,
                tags,
                Instant.ofEpochMilli(started),
                image.qualifier(),
                base == null ? FullDockerfile.SCRATCH : base.toString(),
                baseDigest);
        built.setBaseCreated(baseCreated);
        built.setSizes(manifest.totalSize(), Math.max(0, manifest.totalSize() - baseSize));
        built.setLayers(manifest.layers().size(), newLayers);
        return built;
    }
}
