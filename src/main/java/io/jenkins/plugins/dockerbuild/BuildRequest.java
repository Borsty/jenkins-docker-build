package io.jenkins.plugins.dockerbuild;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Everything the agent has to know. The same request always gives the same image. */
record BuildRequest(
        Dockerfile dockerfile,
        Map<String, String> buildArguments,
        ImageName base,
        RegistryLogin baseLogin,
        ImageName target,
        RegistryLogin targetLogin,
        List<String> tags,
        Instant created)
        implements Serializable {}
