package io.jenkins.plugins.dockerbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hudson.AbortException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DockerfileTest {
    private static Dockerfile parse(String text) throws AbortException {
        return Dockerfile.parse(text, Map.of("version", "7"));
    }

    @Test
    void readsLowerCaseCommentsAndContinuedLines() throws Exception {
        Dockerfile dockerfile = parse("""
                # comment
                ARG version=1
                from registry/master:$version AS base
                Copy a.jar \\
                  # comment
                  /app/
                """);
        assertEquals("registry/master:7", dockerfile.from());
        assertEquals(List.of(new Instruction(4, "COPY", "a.jar   /app/")), dockerfile.instructions());
    }

    @Test
    void namesWhatNeedsDocker() {
        assertError(
                "Dockerfile line 2: RUN needs Docker. Without it, only these work: ARG, CMD, COPY", "FROM a\nRUN x");
        assertError("Dockerfile line 2: Builds with several stages need Docker", "FROM a\nFROM b");
        assertError("Dockerfile line 1: The first instruction has to be FROM", "COPY a b");
        assertError("The Dockerfile has no FROM", "# nothing");
        assertError("Dockerfile line 1: Expected FROM <image>", "FROM --platform=linux/arm64 a");
    }

    private static void assertError(String expected, String text) {
        String message = assertThrows(AbortException.class, () -> parse(text)).getMessage();
        assertEquals(expected, message.substring(0, Math.min(expected.length(), message.length())));
    }
}
