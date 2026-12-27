package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;
import hudson.Extension;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.interceptor.RequirePOST;

/** A registry in the global configuration. */
public class DockerRegistry extends AbstractDescribableImpl<DockerRegistry> {
    private final String host;
    private String name;
    private String credentialsId;

    /** @param host such as {@code 123456789012.dkr.ecr.eu-central-1.amazonaws.com} */
    @DataBoundConstructor
    public DockerRegistry(String host) {
        this.host = Util.fixNull(host).trim();
    }

    public String getHost() {
        return host;
    }

    public String getName() {
        return name;
    }

    /** Short name for pipelines. */
    @DataBoundSetter
    public void setName(String name) {
        this.name = Util.fixEmptyAndTrim(name);
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
    }

    String label() {
        return name == null ? host : name;
    }

    /** Whether images of this host are here; Docker Hub has several names. */
    boolean isAt(String otherHost) throws AbortException {
        return canonical(host).equals(canonical(otherHost));
    }

    private static String canonical(String host) throws AbortException {
        return ImageName.parse(host + "/image").registry();
    }

    /** Without this, {@code prod/shop} would be an image in Docker Hub. */
    static boolean isHost(String text) {
        return text.matches("localhost|[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+|[A-Za-z0-9.-]+:\\d+");
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<DockerRegistry> {
        @Override
        public String getDisplayName() {
            return "Docker registry";
        }

        @RequirePOST
        public FormValidation doCheckHost(@QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            return isHost(Util.fixNull(value).trim())
                    ? FormValidation.ok()
                    : FormValidation.error("Only the host, without https:// and without a path");
        }

        @RequirePOST
        public ListBoxModel doFillCredentialsIdItems(@QueryParameter String credentialsId) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            return CredentialChoices.list(null, credentialsId);
        }
    }
}
