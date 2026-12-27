package io.jenkins.plugins.dockerbuild;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;

/** A registry in memory that needs a login and does not allow to push a tag twice, as Amazon ECR can do. */
class FakeRegistry implements AutoCloseable {
    static final String LOGIN = "AWS:registry-token";
    private static final String MANIFEST = "application/vnd.docker.distribution.manifest.v2+json";

    final Map<String, byte[]> blobs = new ConcurrentHashMap<>();
    final Map<String, byte[]> manifests = new ConcurrentHashMap<>();
    final List<String> uploads = new CopyOnWriteArrayList<>();
    /** Uploads wait for it. */
    volatile CountDownLatch gate = new CountDownLatch(0);

    private final HttpServer server;

    FakeRegistry() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", this::handle);
        server.start();
    }

    String host() {
        return "localhost:" + server.getAddress().getPort();
    }

    /** Adds an image with two layers. */
    void addBase(String repository, String tag) throws IOException {
        String layer = addBlob(repository, layer("app/", "gone/", "link"));
        String upper = addBlob(repository, layer(".wh.gone"));
        String config = addBlob(repository, """
                {"architecture": "amd64", "os": "linux", "created": "%s",
                 "config": {"Env": ["PATH=/bin"], "WorkingDir": "/app", "Entrypoint": ["java", "-jar", "app.jar"]},
                 "rootfs": {"type": "layers", "diff_ids": ["%s"]}, "history": [{"created_by": "base"}]}""".formatted(
                        java.time.Instant.now().minus(java.time.Duration.ofHours(6 * 24 + 1)),
                        LayerFile.digestOf(new byte[0]))
                .getBytes(StandardCharsets.UTF_8));
        manifests.put(repository + ":" + tag, """
                {"schemaVersion": 2, "mediaType": "%s",
                 "config": {"mediaType": "application/vnd.docker.container.image.v1+json", "size": 1, "digest": "%s"},
                 "layers": [{"mediaType": "application/vnd.docker.image.rootfs.diff.tar.gzip", "size": 30,
                             "digest": "%s"},
                            {"mediaType": "application/vnd.docker.image.rootfs.diff.tar.gzip", "size": 30,
                             "digest": "%s"}]}""".formatted(MANIFEST, config, layer, upper)
                .getBytes(StandardCharsets.UTF_8));
    }

    private String addBlob(String repository, byte[] content) {
        String digest = LayerFile.digestOf(content);
        blobs.put(repository + "@" + digest, content);
        return digest;
    }

    /** {@code /app} of user 1500, {@code /gone} that the upper layer deletes and the link {@code /link}. */
    private static byte[] layer(String... names) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GZIPOutputStream(out))) {
            for (String name : names) {
                TarArchiveEntry entry = name.equals("link")
                        ? new TarArchiveEntry(name, TarConstants.LF_SYMLINK)
                        : new TarArchiveEntry(name);
                entry.setLinkName(name.equals("link") ? "app" : "");
                entry.setMode(0750);
                entry.setIds(1500, 1500);
                tar.putArchiveEntry(entry);
                tar.closeArchiveEntry();
            }
        }
        return out.toByteArray();
    }

    /** Names, modes and content of the files in a layer. */
    static Map<String, String> read(byte[] layer) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (TarArchiveInputStream tar =
                new TarArchiveInputStream(new GZIPInputStream(new ByteArrayInputStream(layer)))) {
            for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry()) {
                files.put(
                        entry.getName(),
                        Integer.toOctalString(entry.getMode() & 0777) + " " + entry.getLongUserId() + " "
                                + new String(tar.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String expected = "Basic " + Base64.getEncoder().encodeToString(LOGIN.getBytes(StandardCharsets.UTF_8));
            if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"test\"");
                send(exchange, 401, new byte[0]);
                return;
            }
            String path = exchange.getRequestURI().getPath().substring("/v2/".length());
            if (path.contains("/blobs/uploads/")) {
                upload(exchange, path.substring(0, path.indexOf("/blobs/uploads/")));
            } else if (path.contains("/blobs/")) {
                content(exchange, blobs.get(path.replace("/blobs/", "@")), "application/octet-stream");
            } else if (path.contains("/manifests/")) {
                manifest(exchange, path.replace("/manifests/", ":"));
            } else {
                send(exchange, 200, new byte[0]);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void upload(HttpExchange exchange, String repository) throws IOException, InterruptedException {
        gate.await();
        String query = String.valueOf(exchange.getRequestURI().getQuery());
        byte[] body = exchange.getRequestBody().readAllBytes();
        if (exchange.getRequestMethod().equals("POST") && query.contains("mount=")) {
            String digest = query.replaceAll(".*mount=([^&]*).*", "$1");
            blobs.put(repository + "@" + digest, blobs.get(query.replaceAll(".*from=([^&]*).*", "$1") + "@" + digest));
            uploads.add("mount " + digest);
            send(exchange, 201, new byte[0]);
        } else if (exchange.getRequestMethod().equals("PUT")) {
            uploads.add("done " + query.replaceAll(".*digest=([^&]*).*", "$1"));
            send(exchange, 201, new byte[0]);
        } else {
            if (body.length > 0) {
                addBlob(repository, body);
            }
            exchange.getResponseHeaders().add("Location", "/v2/" + repository + "/blobs/uploads/1");
            send(exchange, 202, new byte[0]);
        }
    }

    private void manifest(HttpExchange exchange, String name) throws IOException {
        if (!exchange.getRequestMethod().equals("PUT")) {
            content(exchange, manifests.get(name), MANIFEST);
        } else if (manifests.containsKey(name)) {
            send(exchange, 400, """
                    {"errors": [{"code": "TAG_INVALID", "message": "The image tag already exists and is immutable"}]}""".getBytes(StandardCharsets.UTF_8));
        } else {
            byte[] body = exchange.getRequestBody().readAllBytes();
            manifests.put(name, body);
            exchange.getResponseHeaders().add("Docker-Content-Digest", LayerFile.digestOf(body));
            send(exchange, 201, new byte[0]);
        }
    }

    private static void content(HttpExchange exchange, byte[] content, String type) throws IOException {
        if (content == null) {
            send(exchange, 404, """
                    {"errors": [{"code": "NAME_UNKNOWN", "message": "not found"}]}""".getBytes(StandardCharsets.UTF_8));
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", type);
        exchange.getResponseHeaders().add("Docker-Content-Digest", LayerFile.digestOf(content));
        send(exchange, 200, content);
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        if (exchange.getRequestMethod().equals("HEAD")) {
            exchange.getResponseHeaders().add("Content-Length", String.valueOf(body.length));
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            exchange.getResponseBody().write(body);
        }
    }

    @Override
    public void close() {
        gate.countDown();
        server.stop(0);
    }
}
