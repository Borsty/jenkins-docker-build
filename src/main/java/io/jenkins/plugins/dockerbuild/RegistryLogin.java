package io.jenkins.plugins.dockerbuild;

import java.io.Serializable;

/** User and password for one registry. Goes to the agent, is never saved. */
@SuppressWarnings("lgtm[jenkins/plaintext-storage]")
record RegistryLogin(String user, String password) implements Serializable {
    @Override
    public String toString() {
        return user;
    }
}
