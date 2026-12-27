package io.jenkins.plugins.dockerbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ShellWordsTest {
    private static final Map<String, String> VARIABLES = Map.of("dir", "/app dir", "v", "1");

    private static List<String> split(String text) {
        return ShellWords.split(text, VARIABLES::get);
    }

    @Test
    void quotesAndEscapes() {
        assertEquals(List.of("a b", "c d", "e f", "$v"), split("\"a b\" 'c d' e\\ f \\$v"));
        assertEquals(List.of("C:\\x"), split("\"C:\\x\""));
        assertEquals(List.of("$v"), split("'$v'"));
    }

    @Test
    void variables() {
        assertEquals(List.of("/app dir/x", "1.jar"), split("$dir/x ${v}.jar"));
        assertEquals(List.of("2", "1", "yes", ""), split("${none:-2} ${v:-2} ${v:+yes} ${none:+no}"));
    }
}
