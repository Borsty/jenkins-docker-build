package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A Dockerfile that only Docker can build.
 *
 * @param reason the first instruction that needs Docker
 * @param images all images it starts from
 * @param base what the last stage is based on, {@code scratch} if nothing
 */
record FullDockerfile(String reason, Set<String> images, String base) {
    static final String SCRATCH = "scratch";

    /** @return {@code null} if the file only copies files and changes settings */
    static FullDockerfile parse(String text, Map<String, String> buildArguments) throws AbortException {
        String reason = null;
        Set<String> images = new LinkedHashSet<>();
        Map<String, String> stages = new HashMap<>();
        Map<String, String> arguments = new HashMap<>();
        String base = null;
        for (Instruction instruction : Dockerfile.split(text)) {
            if (reason == null) {
                reason = why(instruction, base != null);
            }
            if (instruction.keyword().equals("FROM")) {
                List<String> words = instruction.words(arguments::get).stream()
                        .filter(word -> !word.startsWith("--"))
                        .toList();
                if (words.isEmpty()) {
                    throw instruction.error("Expected FROM <image>");
                }
                base = stages.getOrDefault(words.get(0), words.get(0));
                if (!base.equals(SCRATCH)) {
                    images.add(base);
                }
                if (words.size() == 3) {
                    stages.put(words.get(2), base);
                }
            } else if (instruction.keyword().equals("ARG") && base == null) {
                Dockerfile.declareArguments(instruction, arguments, buildArguments, Map.of());
            }
        }
        return reason == null || base == null ? null : new FullDockerfile(reason, images, base);
    }

    private static String why(Instruction instruction, boolean hasBase) {
        String start = "line " + instruction.line() + " has ";
        String arguments = instruction.arguments();
        return switch (instruction.keyword()) {
            case "FROM" -> {
                if (hasBase) {
                    yield start + "another stage";
                }
                yield arguments.startsWith("--") || arguments.equals(SCRATCH) || arguments.startsWith(SCRATCH + " ")
                        ? start + "FROM " + arguments
                        : null;
            }
            case "COPY" -> {
                for (String word : arguments.split("\\s+")) {
                    boolean number = word.matches("--ch(own|mod)=([0-9:]+|.*\\$.*)") || word.equals("--link");
                    if (word.startsWith("--") && !number || word.startsWith("<<")) {
                        yield start + "COPY " + word;
                    }
                }
                yield null;
            }
            default -> Dockerfile.isSupported(instruction.keyword()) ? null : start + instruction.keyword();
        };
    }
}
