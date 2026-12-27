package io.jenkins.plugins.dockerbuild;

import hudson.model.Run;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import jenkins.model.RunAction2;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/** The <i>Docker images</i> page of a build. */
@Restricted(NoExternalUse.class)
public class DockerBuildAction implements RunAction2 {
    private final List<BuiltImage> images = new CopyOnWriteArrayList<>();
    private transient Run<?, ?> run;

    /** Adds an image; steps of parallel branches share one action. */
    static void add(Run<?, ?> run, BuiltImage image) {
        synchronized (run) {
            DockerBuildAction action = run.getAction(DockerBuildAction.class);
            if (action == null) {
                action = new DockerBuildAction();
                action.images.add(image);
                run.addAction(action);
            } else {
                action.images.add(image);
            }
        }
    }

    public List<BuiltImage> getImages() {
        return images;
    }

    public Run<?, ?> getRun() {
        return run;
    }

    @Override
    public void onAttached(Run<?, ?> r) {
        run = r;
    }

    @Override
    public void onLoad(Run<?, ?> r) {
        run = r;
    }

    @Override
    public String getIconFileName() {
        return "symbol-docker-build-layers plugin-docker-build";
    }

    @Override
    public String getDisplayName() {
        return "Docker images";
    }

    @Override
    public String getUrlName() {
        return "docker-images";
    }
}
