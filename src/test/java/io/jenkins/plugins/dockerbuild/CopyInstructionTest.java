package io.jenkins.plugins.dockerbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hudson.AbortException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CopyInstructionTest {
    @TempDir
    private Path context;

    @BeforeEach
    void files() throws IOException {
        for (String name : new String[] {"target/app.jar", "target/lib/a.jar", "conf/x.yml", "secret.txt"}) {
            Path file = context.resolve(name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, name);
        }
    }

    private String copy(String arguments) throws IOException {
        return new CopyInstruction(new Instruction(2, "COPY", arguments), Map.of("d", "/opt")::get, "/work")
                .findFiles(context, Set.of("/work", "/existing")::contains).stream()
                        .map(entry -> context.relativize(entry.source()) + ">" + entry.target())
                        .collect(Collectors.joining(" "));
    }

    private String error(String arguments) {
        return assertThrows(AbortException.class, () -> copy(arguments)).getMessage();
    }

    @Test
    void destinations() throws Exception {
        assertEquals("target/app.jar>/app/app.jar", copy("/target/app.jar /app/"));
        assertEquals("target/app.jar>/app.jar", copy("target/app.jar /app.jar"));
        assertEquals("target/app.jar>/work/app.jar", copy("./target/app.jar ."));
        assertEquals("target/app.jar>/work/x.jar", copy("target/*.jar x.jar"));
        assertEquals("target/app.jar>/work/app.jar", copy("target/app.jar /work"));
        assertEquals("target/app.jar>/existing/app.jar", copy("target/app.jar /existing"));
        assertEquals("target/app.jar>/opt/app.jar", copy("[\"target/app.jar\", \"$d/\"]"));
        assertEquals("target/app.jar>/t/app.jar target/lib>/t/lib target/lib/a.jar>/t/lib/a.jar", copy("target /t"));
        assertEquals("conf/x.yml>/c/x.yml secret.txt>/c/secret.txt", copy("conf/x.yml secret.txt /c/"));
    }

    @Test
    void dockerIgnore() throws Exception {
        Files.writeString(context.resolve(".dockerignore"), "*\n!target/app.jar\n!conf\n**/x.yml\n");
        assertEquals("target/app.jar>/a/target/app.jar conf>/a/conf", sorted(copy(". /a/")));
        assertEquals("Dockerfile line 2: secret.txt is excluded by .dockerignore", error("secret.txt /"));
    }

    private static String sorted(String entries) {
        return java.util.Arrays.stream(entries.split(" "))
                .sorted(java.util.Comparator.reverseOrder())
                .collect(Collectors.joining(" "));
    }

    @Test
    void problemsAreNamed() throws Exception {
        assertEquals("Dockerfile line 2: COPY needs a source and a destination", error("/target/app.jar"));
        assertEquals("Dockerfile line 2: ../x is outside of the build context", error("../x /"));
        assertEquals("Dockerfile line 2: The destination of several files has to end with /", error("conf target /x"));
        assertEquals("Dockerfile line 2: COPY with --from=build needs Docker", error("--from=build a b"));
        assertEquals(
                "Dockerfile line 2: --chown=app needs Docker. Without it, only numbers work, such as --chown=1000:1000",
                error("--chown=app a b"));
        Files.createSymbolicLink(context.resolve("link"), Path.of("/etc/hostname"));
        assertEquals("Dockerfile line 2: link links to a file outside of the build context", error("link /"));
    }
}
