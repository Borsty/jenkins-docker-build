package io.jenkins.plugins.dockerbuild;

import com.cloudbees.jenkins.plugins.awscredentials.AmazonWebServicesCredentials;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import hudson.AbortException;
import hudson.EnvVars;
import hudson.model.Node;
import hudson.model.Run;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ecr.EcrClient;

/** Finds the login for a registry. For Amazon ECR it asks AWS for a token that is valid for 12 hours. */
class RegistryCredentials {
    private static final String ACCESS_KEY = "AWS_ACCESS_KEY_ID";
    private static final String SECRET_KEY = "AWS_SECRET_ACCESS_KEY";
    private static final String SESSION_TOKEN = "AWS_SESSION_TOKEN";

    private final Run<?, ?> run;
    private final EnvVars environment;
    private final boolean onController;

    RegistryCredentials(StepContext context) throws Exception {
        run = context.get(Run.class);
        environment = context.get(EnvVars.class);
        onController = context.get(Node.class) instanceof Jenkins;
    }

    /**
     * Finds the login.
     *
     * @param credentialsId {@code null} for the AWS access of the build, or none for other registries
     */
    Optional<RegistryLogin> find(String host, String credentialsId) throws AbortException {
        Optional<EcrHost> ecr = EcrHost.parse(host);
        if (credentialsId == null) {
            return ecr.isEmpty() ? Optional.empty() : Optional.of(askEcr(ecr.get(), awsAccessOfTheBuild()));
        }
        StandardCredentials credentials =
                CredentialsProvider.findCredentialById(credentialsId, StandardCredentials.class, run);
        if (credentials == null) {
            throw new AbortException("No credentials with the ID " + credentialsId);
        }
        CredentialsProvider.track(run, credentials);
        if (credentials instanceof StandardUsernamePasswordCredentials login) {
            return Optional.of(
                    new RegistryLogin(login.getUsername(), login.getPassword().getPlainText()));
        }
        if (credentials instanceof AmazonWebServicesCredentials aws && ecr.isPresent()) {
            return Optional.of(askEcr(ecr.get(), aws));
        }
        throw new AbortException("The credentials " + credentialsId + " do not fit the registry " + host);
    }

    /** Never the access of the controller for a build on an agent: that build could not use it otherwise. */
    private AwsCredentialsProvider awsAccessOfTheBuild() throws AbortException {
        String key = environment.get(ACCESS_KEY);
        String secret = environment.get(SECRET_KEY);
        if (key != null && secret != null) {
            String token = environment.get(SESSION_TOKEN);
            return StaticCredentialsProvider.create(
                    token == null
                            ? AwsBasicCredentials.create(key, secret)
                            : AwsSessionCredentials.create(key, secret, token));
        }
        if (onController) {
            return DefaultCredentialsProvider.builder().build();
        }
        throw new AbortException(
                "No access to AWS: set credentialsId, or " + ACCESS_KEY + " and " + SECRET_KEY + " in the environment");
    }

    private static RegistryLogin askEcr(EcrHost host, AwsCredentialsProvider access) throws AbortException {
        try (EcrClient client = EcrClient.builder()
                .region(Region.of(host.region()))
                .credentialsProvider(access)
                .build()) {
            String token =
                    client.getAuthorizationToken().authorizationData().get(0).authorizationToken();
            String[] login = new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8).split(":", 2);
            return new RegistryLogin(login[0], login[1]);
        } catch (SdkException e) {
            throw new AbortException("Cannot log in to Amazon ECR in " + host.region() + ": " + e.getMessage());
        }
    }
}
