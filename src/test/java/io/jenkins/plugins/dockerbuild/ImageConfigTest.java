package io.jenkins.plugins.dockerbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.AbortException;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ImageConfigTest {
    private static final String BASE = """
            {"architecture": "amd64", "config": {"Env": ["PATH=/bin", "JAVA_OPTS=-Xmx1g"], "Cmd": ["old"],
             "Healthcheck": {"Test": ["CMD", "check"]}, "WorkingDir": "/app", "Labels": {"team": "base"}}}""";

    private static JsonNode apply(String base, String instructions) throws Exception {
        Dockerfile dockerfile = Dockerfile.parse("ARG top=9\nFROM x\n" + instructions, Map.of("given", "5"));
        ImageConfig config = new ImageConfig((ObjectNode) new ObjectMapper().readTree(base), Instant.EPOCH);
        for (Instruction instruction : dockerfile.instructions()) {
            config.apply(instruction, dockerfile, Map.of("given", "5"));
        }
        return config.toJson().path("config");
    }

    @Test
    void changesOnlyWhatTheDockerfileSays() throws Exception {
        JsonNode config = apply(BASE, """
                ARG given=1
                ARG top
                ENV JAVA_OPTS="$JAVA_OPTS -Dx=$given" TOP=$top
                ENV OLD two words
                WORKDIR sub
                USER 1000
                EXPOSE 8080 53/udp
                LABEL version="1 2"
                STOPSIGNAL SIGINT
                VOLUME ["/data"]
                """);
        assertEquals(
                "[\"PATH=/bin\",\"JAVA_OPTS=-Xmx1g -Dx=5\",\"TOP=9\",\"OLD=two words\"]",
                config.path("Env").toString());
        assertEquals("/app/sub", config.path("WorkingDir").asText());
        assertEquals("1000", config.path("User").asText());
        assertEquals(
                "{\"8080/tcp\":{},\"53/udp\":{}}", config.path("ExposedPorts").toString());
        assertEquals(
                "{\"team\":\"base\",\"version\":\"1 2\"}", config.path("Labels").toString());
        assertEquals("SIGINT", config.path("StopSignal").asText());
        assertEquals("{\"/data\":{}}", config.path("Volumes").toString());
        assertEquals("[\"old\"]", config.path("Cmd").toString());
        assertFalse(config.path("Healthcheck").isMissingNode());
    }

    @Test
    void entryPointResetsTheCommandOfTheBaseImage() throws Exception {
        assertFalse(apply(BASE, "ENTRYPOINT [\"java\", \"-jar\", \"$x\"]").has("Cmd"));
        assertEquals(
                "[\"a\"]",
                apply(BASE, "CMD [\"a\"]\nENTRYPOINT [\"b\"]").path("Cmd").toString());
        assertEquals(
                "[\"/bin/sh\",\"-c\",\"java $JAVA_OPTS\"]",
                apply(BASE, "ENTRYPOINT java $JAVA_OPTS").path("Entrypoint").toString());
    }

    @Test
    void onBuildNeedsDocker() {
        assertThrows(AbortException.class, () -> apply("{\"config\": {\"OnBuild\": [\"RUN x\"]}}", ""));
    }
}
