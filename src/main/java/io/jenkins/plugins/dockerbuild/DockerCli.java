package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.databind.ObjectMapper;
import hudson.AbortException;
import hudson.EnvVars;
import hudson.FilePath;
import hudson.Launcher;
import hudson.console.LineTransformationOutputStream;
import hudson.model.TaskListener;
import hudson.slaves.WorkspaceList;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jenkinsci.plugins.workflow.steps.StepContext;

/**
 * The Docker of the node, for Dockerfiles that need one. Has a configuration of its own, so that the node does not stay
 * logged in to the registries.
 */
class DockerCli implements AutoCloseable {
    private static final Pattern DIGEST = Pattern.compile("digest: (sha256:[0-9a-f]{64})");
    private static final Pattern NEW_LAYER = Pattern.compile("([0-9a-f]{12}): Pushed");
    private static final String DOCKER_HUB = "registry-1.docker.io";

    private final Launcher launcher;
    private final FilePath workspace;
    private final TaskListener listener;
    private final EnvVars environment;
    private final FilePath configuration;

    DockerCli(StepContext context) throws IOException, InterruptedException {
        launcher = context.get(Launcher.class);
        workspace = context.get(FilePath.class);
        listener = context.get(TaskListener.class);
        environment = new EnvVars(context.get(EnvVars.class));
        FilePath temp = WorkspaceList.tempDir(workspace);
        if (temp == null) {
            throw new AbortException("No temporary directory next to the workspace " + workspace);
        }
        configuration = temp.child("docker-config-" + UUID.randomUUID());
    }

    boolean isAvailable() throws InterruptedException {
        try {
            // the version of the server, because the client alone cannot build
            return run(
                            List.of("docker", "version", "--format", "{{.Server.Version}}"),
                            null,
                            new ByteArrayOutputStream())
                    == 0;
        } catch (IOException e) {
            return false;
        }
    }

    /** @param home of the user on the node, where Buildx may be installed */
    void configure(String home) throws IOException, InterruptedException {
        String own = environment.get("DOCKER_CONFIG", home == null ? null : home + "/.docker");
        Map<String, List<String>> plugins =
                own == null ? Map.of() : Map.of("cliPluginsExtraDirs", List.of(own + "/cli-plugins"));
        configuration.mkdirs();
        configuration.chmod(0700);
        configuration.child("config.json").write(new ObjectMapper().writeValueAsString(plugins), "UTF-8");
        environment.put("DOCKER_CONFIG", configuration.getRemote());
        environment.put("DOCKER_BUILDKIT", "1");
        environment.put("BUILDKIT_PROGRESS", "plain");
        environment.put("BUILDX_NO_DEFAULT_ATTESTATIONS", "1"); // they would make a list of images out of one
    }

    void login(String registry, RegistryLogin login) throws IOException, InterruptedException {
        List<String> command =
                new ArrayList<>(List.of("docker", "login", "--username", login.user(), "--password-stdin"));
        if (!registry.equals(DOCKER_HUB)) {
            command.add(registry);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (run(command, login.password(), out) != 0) {
            throw new AbortException("Docker cannot log in to " + registry + ": "
                    + out.toString(StandardCharsets.UTF_8).trim());
        }
    }

    void build(FilePath context, FilePath dockerfile, Map<String, String> arguments, List<String> names)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("docker", "build", "--pull", "--file", dockerfile.getRemote()));
        names.forEach(name -> command.addAll(List.of("--tag", name)));
        arguments.forEach((name, value) -> {
            // only the name, Docker takes the value from the environment
            command.addAll(List.of("--build-arg", name));
            environment.put(name, value);
        });
        command.add(context.getRemote());
        int code = run(command, null, listener.getLogger());
        if (code != 0) {
            throw new AbortException("docker build ended with code " + code);
        }
    }

    /** @param newLayers those that the registry did not have */
    record Pushed(String digest, int newLayers) {}

    Pushed push(String name) throws IOException, InterruptedException {
        PushOutput out = new PushOutput(listener.getLogger());
        int code = run(List.of("docker", "push", name), null, out);
        out.forceEol();
        if (code != 0 || out.digest == null) {
            throw new AbortException("docker push ended with code " + code);
        }
        return new Pushed(out.digest, out.layers.size());
    }

    private static class PushOutput extends LineTransformationOutputStream {
        private final OutputStream log;
        private final Set<String> layers = new HashSet<>();
        private String digest;

        PushOutput(OutputStream log) {
            this.log = log;
        }

        @Override
        protected void eol(byte[] bytes, int length) throws IOException {
            log.write(bytes, 0, length);
            String line = new String(bytes, 0, length, StandardCharsets.UTF_8);
            Matcher layer = NEW_LAYER.matcher(line);
            if (layer.find()) {
                layers.add(layer.group(1));
            }
            Matcher end = DIGEST.matcher(line);
            if (end.find()) {
                digest = end.group(1);
            }
        }
    }

    private int run(List<String> command, String input, OutputStream out) throws IOException, InterruptedException {
        List<String> all = new ArrayList<>();
        if (launcher.isUnix()) {
            all.add("env"); // looks on the PATH of the build, Java only on that of the agent
        }
        all.addAll(command);
        return launcher.launch()
                .cmds(all)
                .envs(environment)
                .pwd(workspace)
                .quiet(true)
                .stdin(
                        input == null
                                ? InputStream.nullInputStream()
                                : new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)))
                .stdout(out)
                .join();
    }

    @Override
    public void close() throws IOException {
        try {
            configuration.deleteRecursive();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Cannot delete " + configuration, e);
        }
    }
}
