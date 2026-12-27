package io.jenkins.plugins.dockerbuild;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A private registry in Amazon ECR, such as {@code 123456789012.dkr.ecr.eu-central-1.amazonaws.com}. */
record EcrHost(String account, String region) {
    private static final Pattern HOST =
            Pattern.compile("(\\d{12})\\.dkr[.-]ecr(?:-fips)?\\.([a-z0-9-]+)\\.(?:amazonaws\\.com(?:\\.cn)?|on\\.aws)");

    static Optional<EcrHost> parse(String host) {
        Matcher matcher = HOST.matcher(host);
        return matcher.matches() ? Optional.of(new EcrHost(matcher.group(1), matcher.group(2))) : Optional.empty();
    }

    /** The page of a repository in the AWS console. */
    String consoleUrl(String repository) {
        return "https://" + region + ".console.aws.amazon.com/ecr/repositories/private/" + account + "/" + repository
                + "?region=" + region;
    }
}
