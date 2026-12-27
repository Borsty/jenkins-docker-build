package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;
import hudson.FilePath;
import hudson.init.Terminator;
import hudson.model.Computer;
import hudson.model.Node;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.slaves.WorkspaceList;
import hudson.util.DaemonThreadFactory;
import hudson.util.NamingThreadFactory;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/**
 * Builds the image in a background thread. After a restart of Jenkins it builds again: the result is the same image, and
 * what was uploaded before is not uploaded twice. Public because Jenkins calls the terminator by reflection.
 */
@Restricted(NoExternalUse.class)
public class DockerBuildExecution extends StepExecution {
    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = Logger.getLogger(DockerBuildExecution.class.getName());
    private static final Set<DockerBuildExecution> ACTIVE = ConcurrentHashMap.newKeySet();
    private static final ExecutorService POOL = Executors.newCachedThreadPool(
            new NamingThreadFactory(new DaemonThreadFactory(), DockerBuildExecution.class.getName()));

    private final DockerBuildStep step;
    private final long created = Instant.now().truncatedTo(ChronoUnit.SECONDS).toEpochMilli();
    private transient volatile boolean stopped;
    private transient volatile Future<?> worker;

    DockerBuildExecution(DockerBuildStep step, StepContext context) {
        super(context);
        this.step = step;
    }

    @Override
    public boolean start() {
        startWorker();
        return false;
    }

    @Override
    public void onResume() {
        startWorker();
    }

    @Override
    public void stop(Throwable cause) {
        stopWorker();
        getContext().onFailure(cause);
    }

    /** The step starts again with Jenkins; a thread that outlives this Jenkins must not end it. */
    @Terminator
    public static void stopAllWorkers() {
        ACTIVE.forEach(DockerBuildExecution::stopWorker);
    }

    private void startWorker() {
        ACTIVE.add(this);
        worker = POOL.submit(this::work);
    }

    private void stopWorker() {
        stopped = true;
        worker.cancel(true);
        ACTIVE.remove(this);
    }

    private void work() {
        try {
            BuiltImage image = build();
            if (!stopped) {
                DockerBuildAction.add(getContext().get(Run.class), image);
                getContext().onSuccess(image.toMap());
            }
        } catch (Exception e) {
            if (stopped) {
                LOGGER.log(Level.FINE, "After the step was stopped", e);
            } else {
                getContext().onFailure(e);
            }
        } finally {
            ACTIVE.remove(this);
        }
    }

    private BuiltImage build() throws Exception {
        FilePath workspace = getContext().get(FilePath.class);
        FilePath temp = WorkspaceList.tempDir(workspace);
        if (temp == null) {
            throw new AbortException("No temporary directory next to the workspace " + workspace);
        }
        FilePath file = workspace.child(step.getContext()).child(step.getDockerfile());
        if (!file.exists()) {
            throw new AbortException("No Dockerfile at " + file);
        }
        String text = file.readToString();
        FullDockerfile full = FullDockerfile.parse(text, step.getBuildArgs());
        BuiltImage image = full == null ? null : buildWithDocker(full, file);
        if (image == null) {
            image = buildWithoutDocker(text, workspace, temp);
        }
        TaskListener listener = getContext().get(TaskListener.class);
        listener.getLogger()
                .println("[Docker] Pushed " + image.getName() + " (" + image.getTotalSize() + ", "
                        + image.getUploadedLayers() + " of " + image.getLayers() + " layers were new)");
        listener.getLogger().println("[Docker] " + image.getRef());
        return image;
    }

    private BuiltImage buildWithoutDocker(String dockerfile, FilePath workspace, FilePath temp) throws Exception {
        FilePath root = getContext().get(Node.class).getRootPath();
        if (root == null) {
            throw new AbortException("The agent is not connected");
        }
        FilePath cache = root.child("caches/docker-build");
        TaskListener listener = getContext().get(TaskListener.class);
        BuildRequest request = createRequest(Dockerfile.parse(dockerfile, step.getBuildArgs()));
        return workspace.child(step.getContext()).act(new ImageBuild(request, temp, cache, listener));
    }

    private BuildRequest createRequest(Dockerfile dockerfile) throws Exception {
        Target target = target();
        ImageName base = ImageName.parse(dockerfile.from());
        return new BuildRequest(
                dockerfile,
                step.getBuildArgs(),
                base,
                loginForBase(base, target),
                target.image(),
                target.login(),
                target.tags(),
                Instant.ofEpochMilli(created));
    }

    /** @return {@code null} if the node has no Docker */
    private BuiltImage buildWithDocker(FullDockerfile dockerfile, FilePath file) throws Exception {
        FilePath workspace = getContext().get(FilePath.class);
        long start = System.nanoTime();
        try (DockerCli docker = new DockerCli(getContext())) {
            if (!docker.isAvailable()) {
                return null;
            }
            getContext()
                    .get(TaskListener.class)
                    .getLogger()
                    .println("[Docker] Building with the Docker of the node, because " + dockerfile.reason());
            Target target = target();
            Computer computer = getContext().get(Node.class).toComputer();
            docker.configure(computer == null ? null : computer.getEnvironment().get("HOME"));
            Map<String, RegistryLogin> logins = new HashMap<>();
            for (String name : dockerfile.images()) {
                ImageName image = ImageName.parse(name);
                logins.put(image.registry(), loginForBase(image, target));
            }
            logins.put(target.image().registry(), target.login());
            for (Map.Entry<String, RegistryLogin> login : logins.entrySet()) {
                if (login.getValue() != null) {
                    docker.login(login.getKey(), login.getValue());
                }
            }

            String repository = target.image().registry() + "/" + target.image().repository();
            List<String> names =
                    target.tags().stream().map(tag -> repository + ":" + tag).toList();
            docker.build(workspace.child(step.getContext()), file, step.getBuildArgs(), names);
            String digest = null;
            int newLayers = 0;
            for (String name : names) {
                DockerCli.Pushed pushed = docker.push(name);
                digest = pushed.digest();
                newLayers += pushed.newLayers();
            }
            ImageName base =
                    dockerfile.base().equals(FullDockerfile.SCRATCH) ? null : ImageName.parse(dockerfile.base());
            BuiltImage image = workspace.act(new PushedImage(
                    new ImageName(target.image().registry(), target.image().repository(), digest),
                    target.login(),
                    base,
                    base == null ? null : logins.get(base.registry()),
                    target.tags(),
                    newLayers,
                    created));
            image.setMillis((System.nanoTime() - start) / 1_000_000);
            return image;
        }
    }

    private record Target(ImageName image, RegistryLogin login, List<String> tags) {}

    private Target target() throws Exception {
        RegistrySettings settings = RegistrySettings.of(step.getRegistry(), step.getCredentialsId());
        List<String> tags = step.getTags().isEmpty()
                ? List.of(String.valueOf(getContext().get(Run.class).getNumber()))
                : step.getTags();
        ImageName image = ImageName.parse(settings.registry() + "/" + step.getImage());
        for (String tag : tags) {
            ImageName.requireTag(tag); // fail before anything is uploaded
        }
        RegistryLogin login = new RegistryCredentials(getContext())
                .find(image.registry(), settings.credentialsId())
                .orElse(null);
        return new Target(image, login, List.copyOf(tags));
    }

    private RegistryLogin loginForBase(ImageName base, Target target) throws Exception {
        if (base.registry().equals(target.image().registry()) && step.getBaseCredentialsId() == null) {
            return target.login();
        }
        String credentialsId = RegistrySettings.of(base.registry(), step.getBaseCredentialsId())
                .credentialsId();
        return new RegistryCredentials(getContext())
                .find(base.registry(), credentialsId)
                .orElse(null);
    }
}
