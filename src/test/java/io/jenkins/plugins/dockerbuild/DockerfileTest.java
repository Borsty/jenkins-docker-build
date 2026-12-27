package io.jenkins.plugins.dockerbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hudson.AbortException;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
                "Dockerfile line 2: RUN needs Docker, which this node does not have. Without it, only these work: ARG",
                "FROM a\nRUN x");
        assertError("Dockerfile line 2: Builds with several stages need Docker", "FROM a\nFROM b");
        assertError("Dockerfile line 1: The first instruction has to be FROM", "COPY a b");
        assertError("The Dockerfile has no FROM", "# nothing");
        assertError("Dockerfile line 1: Expected FROM <image>", "FROM --platform=linux/arm64 a");
    }

    private static FullDockerfile full(String text) throws Exception {
        return FullDockerfile.parse(text, Map.of("version", "7"));
    }

    @Test
    void simpleFilesNeedNoDocker() throws Exception {
        assertNull(full("ARG version\nFROM a:$version AS b\nCOPY --chown=1:1 --chmod=755 --link a b\nENV a=1\nCMD x"));
        assertNull(full("# nothing"));
    }

    @Test
    void findsWhatNeedsDocker() throws Exception {
        assertEquals("line 2 has RUN", full("FROM a\nRUN x\nADD y z").reason());
        assertEquals(
                "line 2 has COPY --chown=app",
                full("FROM a\nCOPY --chown=app a b").reason());
        assertEquals(
                "line 2 has COPY <<EOF",
                full("FROM a\nCOPY <<EOF /x\nhello\nEOF").reason());
        assertEquals("line 1 has FROM scratch", full("FROM scratch\nCOPY a b").reason());

        FullDockerfile stages = full("ARG version=1\nFROM --platform=linux/amd64 r.io/maven:$version AS build\n"
                + "RUN mvn package\nFROM r.io/java AS run\nFROM run\nCOPY --from=build /a /b");
        assertEquals("line 2 has FROM --platform=linux/amd64 r.io/maven:$version AS build", stages.reason());
        assertEquals(Set.of("r.io/maven:7", "r.io/java"), stages.images());
        assertEquals("r.io/java", stages.base());
    }

    private static void assertError(String expected, String text) {
        String message = assertThrows(AbortException.class, () -> parse(text)).getMessage();
        assertEquals(expected, message.substring(0, Math.min(expected.length(), message.length())));
    }
}
