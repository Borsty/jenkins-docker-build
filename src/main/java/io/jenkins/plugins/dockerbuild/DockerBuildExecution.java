package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;
import hudson.FilePath;
import hudson.init.Terminator;
import hudson.model.Node;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.slaves.WorkspaceList;
import hudson.util.DaemonThreadFactory;
import hudson.util.NamingThreadFactory;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
        FilePath root = getContext().get(Node.class).getRootPath();
        if (root == null) {
            throw new AbortException("The agent is not connected");
        }
        FilePath cache = root.child("caches/docker-build");
        TaskListener listener = getContext().get(TaskListener.class);
        BuildRequest request = createRequest(workspace);
        BuiltImage image = workspace.child(step.getContext()).act(new ImageBuild(request, temp, cache, listener));
        listener.getLogger()
                .println("[Docker] Pushed " + image.getName() + " (" + image.getTotalSize() + ", "
                        + image.getUploadedLayers() + " of " + image.getLayers() + " layers were new)");
        listener.getLogger().println("[Docker] " + image.getRef());
        return image;
    }

    private BuildRequest createRequest(FilePath workspace) throws Exception {
        FilePath file = workspace.child(step.getContext()).child(step.getDockerfile());
        if (!file.exists()) {
            throw new AbortException("No Dockerfile at " + file);
        }
        Dockerfile dockerfile = Dockerfile.parse(file.readToString(), step.getBuildArgs());
        RegistrySettings settings = RegistrySettings.of(step.getRegistry(), step.getCredentialsId());
        List<String> tags = step.getTags().isEmpty()
                ? List.of(String.valueOf(getContext().get(Run.class).getNumber()))
                : step.getTags();
        ImageName target = ImageName.parse(settings.registry() + "/" + step.getImage());
        for (String tag : tags) {
            ImageName.requireTag(tag); // fail before anything is uploaded
        }
        RegistryCredentials credentials = new RegistryCredentials(getContext());
        RegistryLogin login =
                credentials.find(target.registry(), settings.credentialsId()).orElse(null);
        ImageName base = ImageName.parse(dockerfile.from());
        return new BuildRequest(
                dockerfile,
                step.getBuildArgs(),
                base,
                base.registry().equals(target.registry()) && step.getBaseCredentialsId() == null
                        ? login
                        : credentials
                                .find(
                                        base.registry(),
                                        RegistrySettings.of(base.registry(), step.getBaseCredentialsId())
                                                .credentialsId())
                                .orElse(null),
                target,
                login,
                List.copyOf(tags),
                Instant.ofEpochMilli(created));
    }
}
