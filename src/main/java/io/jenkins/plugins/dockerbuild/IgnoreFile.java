package io.jenkins.plugins.dockerbuild;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;

/** The {@code .dockerignore} of a build: the last rule that matches decides. */
class IgnoreFile {
    private record Rule(boolean ignore, List<PathMatcher> matchers) {
        /** A rule for a directory also applies to everything in it. */
        boolean matches(Path path) {
            for (Path current = path; current != null; current = current.getParent()) {
                Path candidate = current;
                if (matchers.stream().anyMatch(matcher -> matcher.matches(candidate))) {
                    return true;
                }
            }
            return false;
        }
    }

    private final List<Rule> rules = new ArrayList<>();

    static IgnoreFile read(Path context) throws IOException {
        IgnoreFile result = new IgnoreFile();
        Path file = context.resolve(".dockerignore");
        if (Files.exists(file)) {
            Files.readAllLines(file).forEach(result::add);
        }
        return result;
    }

    private void add(String line) {
        String pattern = line.strip();
        boolean ignore = !pattern.startsWith("!");
        pattern = (ignore ? pattern : pattern.substring(1).strip()).replaceAll("^(\\./|/)+|/+$", "");
        if (pattern.isEmpty() || pattern.startsWith("#")) {
            return;
        }
        List<PathMatcher> matchers = new ArrayList<>();
        matchers.add(matcher(pattern));
        if (pattern.startsWith("**/")) {
            matchers.add(matcher(pattern.substring(3))); // also at the top, unlike in Java
        }
        rules.add(new Rule(ignore, matchers));
    }

    private static PathMatcher matcher(String pattern) {
        return FileSystems.getDefault()
                .getPathMatcher("glob:" + pattern.replace("{", "\\{").replace("}", "\\}"));
    }

    /** @param path relative to the context */
    boolean ignores(Path path) {
        boolean ignored = false;
        for (Rule rule : rules) {
            if (rule.matches(path)) {
                ignored = rule.ignore();
            }
        }
        return ignored;
    }
}
