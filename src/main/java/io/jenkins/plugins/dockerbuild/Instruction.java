package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import hudson.AbortException;
import java.io.Serializable;
import java.util.List;
import java.util.function.UnaryOperator;

/** One instruction of a Dockerfile, such as {@code COPY target/app.jar /app/}. */
@SuppressWarnings("lgtm[jenkins/plaintext-storage]") // the "key" is in "keyword"
record Instruction(int line, String keyword, String arguments) implements Serializable {
    AbortException error(String message) {
        return new AbortException("Dockerfile line " + line + ": " + message);
    }

    /** The words of {@code ["a", "b"]} or {@code a b}. */
    List<String> words(UnaryOperator<String> variables) throws AbortException {
        try {
            List<String> json = parseJson();
            return json == null
                    ? ShellWords.split(arguments, variables)
                    : json.stream()
                            .map(word -> ShellWords.expand(word, variables))
                            .toList();
        } catch (IllegalArgumentException e) {
            throw error(e.getMessage());
        }
    }

    /** The command of {@code CMD} and {@code ENTRYPOINT}. A command that is not a JSON list runs in a shell. */
    List<String> command() {
        List<String> json = parseJson();
        return json == null ? List.of("/bin/sh", "-c", arguments) : json;
    }

    private List<String> parseJson() {
        if (!arguments.startsWith("[")) {
            return null;
        }
        try {
            return List.of(new ObjectMapper().readValue(arguments, String[].class));
        } catch (JsonProcessingException e) {
            return null; // Docker takes it as plain text, too
        }
    }

    @Override
    public String toString() {
        return keyword + " " + arguments;
    }
}
