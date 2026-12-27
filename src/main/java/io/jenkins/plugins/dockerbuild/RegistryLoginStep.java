package io.jenkins.plugins.dockerbuild;

import hudson.EnvVars;
import hudson.Extension;
import hudson.Util;
import hudson.console.ConsoleLogFilter;
import hudson.console.LineTransformationOutputStream;
import hudson.model.Item;
import hudson.model.Node;
import hudson.model.Run;
import hudson.util.ListBoxModel;
import hudson.util.Secret;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.jenkinsci.plugins.workflow.steps.BodyExecutionCallback;
import org.jenkinsci.plugins.workflow.steps.BodyInvoker;
import org.jenkinsci.plugins.workflow.steps.EnvironmentExpander;
import org.jenkinsci.plugins.workflow.steps.GeneralNonBlockingStepExecution;
import org.jenkinsci.plugins.workflow.steps.Step;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.interceptor.RequirePOST;

/** {@code registryLogin}: gives other tools the login for a registry in environment variables. */
public class RegistryLoginStep extends Step implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final String HOST = "REGISTRY_HOST";
    private static final String PASSWORD = "REGISTRY_PASSWORD";
    /** The Snyk plugin has no step parameter for the login, so its CLI has to find it in the environment. */
    private static final String SNYK_PASSWORD = "SNYK_REGISTRY_PASSWORD";

    private String registry;
    private String credentialsId;

    @DataBoundConstructor
    public RegistryLoginStep() {
        // everything is optional
    }

    public String getRegistry() {
        return registry;
    }

    @DataBoundSetter
    public void setRegistry(String registry) {
        this.registry = Util.fixEmptyAndTrim(registry);
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
    }

    @Override
    public StepExecution start(StepContext context) {
        return new Execution(this, context);
    }

    private static class Execution extends GeneralNonBlockingStepExecution {
        private static final long serialVersionUID = 1L;

        private final RegistryLoginStep step;

        Execution(RegistryLoginStep step, StepContext context) {
            super(context);
            this.step = step;
        }

        @Override
        public boolean start() {
            run(this::startBody);
            return false;
        }

        private void startBody() throws Exception {
            RegistrySettings settings = RegistrySettings.of(step.registry, step.credentialsId);
            RegistryLogin login = new RegistryCredentials(getContext())
                    .find(settings.registry(), settings.credentialsId())
                    .orElse(null);
            BodyInvoker body = getContext().newBodyInvoker().withCallback(BodyExecutionCallback.wrap(getContext()));
            if (login == null) {
                body.withContext(EnvironmentExpander.merge(
                        getContext().get(EnvironmentExpander.class),
                        EnvironmentExpander.constant(Map.of(HOST, settings.registry()))));
            } else {
                Secret password = Secret.fromString(login.password());
                body.withContexts(
                        EnvironmentExpander.merge(
                                getContext().get(EnvironmentExpander.class),
                                new Login(settings.registry(), login.user(), password)),
                        BodyInvoker.mergeConsoleLogFilters(
                                getContext().get(ConsoleLogFilter.class), new Mask(password)));
            }
            body.start();
        }
    }

    /** Keeps the password encrypted in the saved state of the build. */
    private static class Login extends EnvironmentExpander {
        private static final long serialVersionUID = 1L;

        private final String host;
        private final String user;
        private final Secret password;

        Login(String host, String user, Secret password) {
            this.host = host;
            this.user = user;
            this.password = password;
        }

        @Override
        public void expand(EnvVars env) {
            env.put(HOST, host);
            env.put("REGISTRY_USERNAME", user);
            env.put(PASSWORD, password.getPlainText());
            env.put("SNYK_REGISTRY_USERNAME", user);
            env.put(SNYK_PASSWORD, password.getPlainText());
        }

        @Override
        public Set<String> getSensitiveVariables() {
            return Set.of(PASSWORD, SNYK_PASSWORD);
        }
    }

    private static class Mask extends ConsoleLogFilter implements Serializable {
        private static final long serialVersionUID = 1L;

        private final Secret password;

        Mask(Secret password) {
            this.password = password;
        }

        @Override
        public OutputStream decorateLogger(Run build, OutputStream logger) {
            String secret = password.getPlainText();
            return new LineTransformationOutputStream.Delegating(logger) {
                @Override
                protected void eol(byte[] bytes, int length) throws IOException {
                    String line = new String(bytes, 0, length, StandardCharsets.UTF_8);
                    out.write(line.replace(secret, "****").getBytes(StandardCharsets.UTF_8));
                }
            };
        }
    }

    @Extension
    public static class DescriptorImpl extends StepDescriptor {
        @Override
        public String getFunctionName() {
            return "registryLogin";
        }

        @Override
        public String getDisplayName() {
            return "Docker: log other tools in to the registry";
        }

        @Override
        public boolean takesImplicitBlockArgument() {
            return true;
        }

        @Override
        public Set<? extends Class<?>> getRequiredContext() {
            return Set.of(Run.class, EnvVars.class, Node.class);
        }

        @RequirePOST
        public ListBoxModel doFillCredentialsIdItems(@AncestorInPath Item item, @QueryParameter String credentialsId) {
            return CredentialChoices.list(item, credentialsId);
        }
    }
}
