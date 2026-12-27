package io.jenkins.plugins.dockerbuild;

import hudson.Extension;
import hudson.ExtensionList;
import hudson.Util;
import hudson.util.ListBoxModel;
import jenkins.model.GlobalConfiguration;
import jenkins.model.Jenkins;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.interceptor.RequirePOST;

/** Defaults for all steps in <i>Manage Jenkins » System</i>. */
@Extension
@Symbol("dockerBuild")
public class DockerBuildConfiguration extends GlobalConfiguration {
    private String registry;
    private String credentialsId;

    public DockerBuildConfiguration() {
        load();
    }

    public static DockerBuildConfiguration get() {
        return ExtensionList.lookupSingleton(DockerBuildConfiguration.class);
    }

    public String getRegistry() {
        return registry;
    }

    /** Host of the registry, such as {@code 123456789012.dkr.ecr.eu-central-1.amazonaws.com}. */
    @DataBoundSetter
    public void setRegistry(String registry) {
        this.registry = Util.fixEmptyAndTrim(registry);
        save();
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
        save();
    }

    @RequirePOST
    public ListBoxModel doFillCredentialsIdItems() {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        return CredentialChoices.list(null, credentialsId);
    }
}
