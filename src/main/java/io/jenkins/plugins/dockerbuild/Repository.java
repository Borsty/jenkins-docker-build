package io.jenkins.plugins.dockerbuild;

import com.google.cloud.tools.jib.api.Credential;
import com.google.cloud.tools.jib.api.DescriptorDigest;
import com.google.cloud.tools.jib.api.RegistryException;
import com.google.cloud.tools.jib.blob.Blob;
import com.google.cloud.tools.jib.blob.Blobs;
import com.google.cloud.tools.jib.event.EventHandlers;
import com.google.cloud.tools.jib.http.FailoverHttpClient;
import com.google.cloud.tools.jib.image.json.ManifestListTemplate;
import com.google.cloud.tools.jib.image.json.ManifestTemplate;
import com.google.cloud.tools.jib.registry.ManifestAndDigest;
import com.google.cloud.tools.jib.registry.RegistryClient;
import hudson.AbortException;
import java.io.IOException;
import java.nio.file.Path;
import java.security.DigestException;
import java.util.List;

/** One repository in a registry. */
class Repository implements AutoCloseable {
    private static final String ARCHITECTURE = "amd64";
    private static final String OPERATING_SYSTEM = "linux";

    /** @param digest of what the tag points to, also if that is a list of images for several platforms */
    record PulledManifest(ImageManifest manifest, String digest) {}

    private final ImageName name;
    private final FailoverHttpClient http;
    private final RegistryClient client;

    private Repository(ImageName name, FailoverHttpClient http, RegistryClient client) {
        this.name = name;
        this.http = http;
        this.client = client;
    }

    static Repository forPull(ImageName name, RegistryLogin login) throws IOException {
        return open(name, null, login);
    }

    /** @param mountFrom other repository of the same registry to take layers from, else {@code null} */
    static Repository forPush(ImageName name, String mountFrom, RegistryLogin login) throws IOException {
        return open(name, mountFrom == null ? "" : mountFrom, login);
    }

    private static Repository open(ImageName name, String pushSource, RegistryLogin login) throws IOException {
        boolean local = isLocal(name.registry());
        FailoverHttpClient http = new FailoverHttpClient(local, local, event -> {});
        RegistryClient.Factory factory = pushSource == null || pushSource.isEmpty()
                ? RegistryClient.factory(EventHandlers.NONE, name.registry(), name.repository(), http)
                : RegistryClient.factory(EventHandlers.NONE, name.registry(), name.repository(), pushSource, http);
        if (login != null) {
            factory.setCredential(Credential.from(login.user(), login.password()));
        }
        RegistryClient client = factory.setUserAgent("jenkins-docker-build").newRegistryClient();
        try {
            boolean bearer = pushSource == null ? client.doPullBearerAuth() : client.doPushBearerAuth();
            if (!bearer && login != null) {
                client.configureBasicAuth();
            }
        } catch (RegistryException e) {
            throw failure(name, e);
        }
        return new Repository(name, http, client);
    }

    /** Like Docker, allows HTTP without encryption only on the same machine. */
    private static boolean isLocal(String registry) {
        return registry.matches("(localhost|127\\.0\\.0\\.1)(:\\d+)?");
    }

    PulledManifest pullManifest() throws IOException {
        try {
            ManifestAndDigest<ManifestTemplate> pulled = client.pullManifest(name.qualifier());
            ManifestTemplate manifest = pulled.getManifest();
            if (manifest instanceof ManifestListTemplate platforms) {
                List<String> digests = platforms.getDigestsForPlatform(ARCHITECTURE, OPERATING_SYSTEM);
                if (digests.isEmpty()) {
                    throw new AbortException(name + " has no image for " + OPERATING_SYSTEM + "/" + ARCHITECTURE);
                }
                manifest = client.pullManifest(digests.get(0)).getManifest();
            }
            if (manifest.getSchemaVersion() != 2) {
                throw new AbortException(name + " has an outdated image format");
            }
            return new PulledManifest(
                    ImageManifest.copyOf(manifest), pulled.getDigest().toString());
        } catch (RegistryException e) {
            throw failure(name, e);
        }
    }

    byte[] pull(String digest) throws IOException {
        return Blobs.writeToByteArray(pullLater(digest));
    }

    /** Downloads the content when it is written, without a copy on the disk. */
    Blob pullLater(String digest) throws IOException {
        return client.pullBlob(parse(digest), size -> {}, bytes -> {});
    }

    boolean has(String digest) throws IOException {
        try {
            return client.checkBlob(parse(digest)).isPresent();
        } catch (RegistryException e) {
            throw failure(name, e);
        }
    }

    /** @param mountFrom repository of the same registry that has the content already, else {@code null} */
    void push(String digest, Blob content, String mountFrom) throws IOException {
        try {
            client.pushBlob(parse(digest), content, mountFrom, bytes -> {});
        } catch (RegistryException e) {
            throw failure(name, e);
        }
    }

    void push(LayerFile layer) throws IOException {
        Path file = layer.file();
        push(layer.digest(), Blobs.from(file), null);
    }

    /** Registries can forbid to push a tag twice. That is fine if the tag has this image already. */
    void tag(ImageManifest manifest, String tag) throws IOException {
        try {
            client.pushManifest(manifest, tag);
        } catch (RegistryException e) {
            if (!isTagged(tag, LayerFile.digestOf(manifest.toBytes()))) {
                throw failure(name, e);
            }
        }
    }

    private boolean isTagged(String tag, String digest) throws IOException {
        try {
            return client.pullManifest(tag).getDigest().toString().equals(digest);
        } catch (RegistryException e) {
            return false; // the reason why the push failed says more
        }
    }

    private static DescriptorDigest parse(String digest) throws IOException {
        try {
            return DescriptorDigest.fromDigest(digest);
        } catch (DigestException e) {
            throw new IOException("Not a digest: " + digest, e);
        }
    }

    private static AbortException failure(ImageName name, RegistryException e) {
        Throwable cause = e.getCause();
        String reason = cause == null || cause.getMessage() == null ? "" : "\n" + cause.getMessage();
        return new AbortException(name.registry() + "/" + name.repository() + ": " + e.getMessage() + reason);
    }

    @Override
    public void close() throws IOException {
        http.shutDown();
    }
}
