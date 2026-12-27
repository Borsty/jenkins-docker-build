package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/** Registry and credentials of a step, completed with the global configuration. */
record RegistrySettings(String registry, String credentialsId) {
    /**
     * Finds the registry of a step.
     *
     * @param registry name or host, {@code null} for the first one in the global configuration
     */
    static RegistrySettings of(String registry, String credentialsId) throws AbortException {
        Optional<DockerRegistry> configured = registry == null ? first() : find(registry);
        if (configured.isEmpty() && (registry == null || !DockerRegistry.isHost(registry))) {
            throw new AbortException(
                    registry == null
                            ? "No registry: set it in the step or in Manage Jenkins » System"
                            : "No registry with the name " + registry + ", there is: " + labels());
        }
        return new RegistrySettings(
                configured.map(DockerRegistry::getHost).orElse(registry),
                credentialsId == null
                        ? configured.map(DockerRegistry::getCredentialsId).orElse(null)
                        : credentialsId);
    }

    private static List<DockerRegistry> all() {
        return DockerBuildConfiguration.get().getRegistries();
    }

    private static Optional<DockerRegistry> first() {
        return all().stream().findFirst();
    }

    private static Optional<DockerRegistry> find(String nameOrHost) throws AbortException {
        for (DockerRegistry registry : all()) {
            if (nameOrHost.equals(registry.getName())) {
                return Optional.of(registry);
            }
        }
        if (DockerRegistry.isHost(nameOrHost)) {
            for (DockerRegistry registry : all()) {
                if (registry.isAt(nameOrHost)) {
                    return Optional.of(registry);
                }
            }
        }
        return Optional.empty();
    }

    private static String labels() {
        return all().isEmpty()
                ? "none"
                : all().stream().map(DockerRegistry::label).collect(Collectors.joining(", "));
    }
}
