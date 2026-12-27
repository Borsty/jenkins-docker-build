package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;

/** Registry and credentials of a step, with the global configuration as default. */
record RegistrySettings(String registry, String credentialsId) {
    static RegistrySettings of(String registry, String credentialsId) throws AbortException {
        DockerBuildConfiguration defaults = DockerBuildConfiguration.get();
        String host = registry == null ? defaults.getRegistry() : registry;
        if (host == null) {
            throw new AbortException("No registry: set it in the step or in Manage Jenkins » System");
        }
        boolean useDefault = credentialsId == null && host.equals(defaults.getRegistry());
        return new RegistrySettings(host, useDefault ? defaults.getCredentialsId() : credentialsId);
    }
}
