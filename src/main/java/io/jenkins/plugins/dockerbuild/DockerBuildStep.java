package io.jenkins.plugins.dockerbuild;

import hudson.EnvVars;
import hudson.Extension;
import hudson.FilePath;
import hudson.Launcher;
import hudson.Util;
import hudson.model.Item;
import hudson.model.Node;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.util.ListBoxModel;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.Step;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.interceptor.RequirePOST;

/** {@code dockerBuild}: builds an image from a simple Dockerfile and pushes it. */
public class DockerBuildStep extends Step implements Serializable {
    private static final long serialVersionUID = 1L;
    static final String DEFAULT_DOCKERFILE = "Dockerfile";
    static final String DEFAULT_CONTEXT = ".";

    private final String image;
    private ArrayList<String> tags = new ArrayList<>();
    private String dockerfile = DEFAULT_DOCKERFILE;
    private String context = DEFAULT_CONTEXT;
    private LinkedHashMap<String, String> buildArgs = new LinkedHashMap<>();
    private String registry;
    private String credentialsId;
    private String baseCredentialsId;

    @DataBoundConstructor
    public DockerBuildStep(String image) {
        this.image = image;
    }

    /** Name of the image, without the registry and without a tag. */
    public String getImage() {
        return image;
    }

    public List<String> getTags() {
        return tags;
    }

    /** Default: the number of the build. */
    @DataBoundSetter
    public void setTags(List<String> tags) {
        this.tags = tags == null ? new ArrayList<>() : new ArrayList<>(tags);
    }

    public String getDockerfile() {
        return dockerfile;
    }

    @DataBoundSetter
    public void setDockerfile(String dockerfile) {
        this.dockerfile = Util.fixNull(Util.fixEmptyAndTrim(dockerfile), DEFAULT_DOCKERFILE);
    }

    public String getContext() {
        return context;
    }

    /** Directory that {@code COPY} starts from. */
    @DataBoundSetter
    public void setContext(String context) {
        this.context = Util.fixNull(Util.fixEmptyAndTrim(context), DEFAULT_CONTEXT);
    }

    public Map<String, String> getBuildArgs() {
        return buildArgs;
    }

    @DataBoundSetter
    public void setBuildArgs(Map<String, ?> buildArgs) {
        this.buildArgs = new LinkedHashMap<>();
        if (buildArgs != null) {
            buildArgs.forEach((name, value) -> {
                if (value != null) {
                    this.buildArgs.put(name, value.toString());
                }
            });
        }
    }

    public String getRegistry() {
        return registry;
    }

    /** Name or host; default is the first one in the global configuration. */
    @DataBoundSetter
    public void setRegistry(String registry) {
        this.registry = Util.fixEmptyAndTrim(registry);
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    /** AWS credentials for Amazon ECR, or user and password. */
    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
    }

    public String getBaseCredentialsId() {
        return baseCredentialsId;
    }

    /** Only if the base image is in a registry that needs a login and is not in the global configuration. */
    @DataBoundSetter
    public void setBaseCredentialsId(String baseCredentialsId) {
        this.baseCredentialsId = Util.fixEmptyAndTrim(baseCredentialsId);
    }

    @Override
    public StepExecution start(StepContext context) {
        return new DockerBuildExecution(this, context);
    }

    @Extension
    public static class DescriptorImpl extends StepDescriptor {
        @Override
        public String getFunctionName() {
            return "dockerBuild";
        }

        @Override
        public String getDisplayName() {
            return "Docker: build and push an image";
        }

        /** Shown next to the step name, for example in the Pipeline Graph View. */
        @Override
        public String argumentsToString(Map<String, Object> arguments) {
            Object image = arguments.get("image");
            return image == null ? null : image.toString();
        }

        @Override
        public Set<? extends Class<?>> getRequiredContext() {
            return Set.of(
                    Run.class,
                    TaskListener.class,
                    FilePath.class,
                    EnvVars.class,
                    Node.class,
                    FlowNode.class,
                    Launcher.class);
        }

        @RequirePOST
        public ListBoxModel doFillCredentialsIdItems(@AncestorInPath Item item, @QueryParameter String credentialsId) {
            return CredentialChoices.list(item, credentialsId);
        }

        @RequirePOST
        public ListBoxModel doFillBaseCredentialsIdItems(
                @AncestorInPath Item item, @QueryParameter String baseCredentialsId) {
            return CredentialChoices.list(item, baseCredentialsId);
        }
    }
}
