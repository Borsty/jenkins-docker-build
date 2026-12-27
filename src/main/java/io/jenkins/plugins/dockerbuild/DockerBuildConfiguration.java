package io.jenkins.plugins.dockerbuild;

import hudson.Extension;
import hudson.ExtensionList;
import java.util.ArrayList;
import java.util.List;
import jenkins.model.GlobalConfiguration;
import net.sf.json.JSONObject;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.StaplerRequest2;

/** The registries in <i>Manage Jenkins » System</i>. */
@Extension
@Symbol("dockerBuild")
public class DockerBuildConfiguration extends GlobalConfiguration {
    private List<DockerRegistry> registries = new ArrayList<>();

    public DockerBuildConfiguration() {
        load();
    }

    public static DockerBuildConfiguration get() {
        return ExtensionList.lookupSingleton(DockerBuildConfiguration.class);
    }

    public List<DockerRegistry> getRegistries() {
        return registries;
    }

    /** The first one is the default. */
    @DataBoundSetter
    public void setRegistries(List<DockerRegistry> registries) {
        this.registries = registries == null ? new ArrayList<>() : new ArrayList<>(registries);
        save();
    }

    /** The form leaves out an empty list. */
    @Override
    public boolean configure(StaplerRequest2 request, JSONObject json) {
        setRegistries(request.bindJSONToList(DockerRegistry.class, json.opt("registries")));
        return true;
    }
}
