package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/** {@code COPY}: finds the files and where they go in the image. */
class CopyInstruction {
    /** @param target absolute path in the image */
    record Entry(Path source, String target) {}

    private static final String CHOWN = "--chown=";
    private static final String CHMOD = "--chmod=";

    private final Instruction instruction;
    private final String workingDirectory;
    private final List<String> sources;
    private final String destination;
    private Integer mode;
    private int user;
    private int group;
    private boolean intoDirectory;

    CopyInstruction(Instruction instruction, UnaryOperator<String> variables, String workingDirectory)
            throws AbortException {
        this.instruction = instruction;
        this.workingDirectory = workingDirectory;
        String arguments = instruction.arguments();
        while (arguments.startsWith("--")) {
            String[] parts = arguments.split("\\s+", 2);
            readOption(ShellWords.expand(parts[0], variables));
            arguments = parts.length < 2 ? "" : parts[1];
        }
        List<String> words = new Instruction(instruction.line(), "COPY", arguments).words(variables);
        if (words.size() < 2) {
            throw instruction.error("COPY needs a source and a destination");
        }
        sources = words.subList(0, words.size() - 1);
        destination = words.get(words.size() - 1);
    }

    private void readOption(String option) throws AbortException {
        try {
            if (option.startsWith(CHOWN)) {
                String[] owner = option.substring(CHOWN.length()).split(":", 2);
                user = Integer.parseInt(owner[0]);
                group = Integer.parseInt(owner[owner.length - 1]);
            } else if (option.startsWith(CHMOD)) {
                mode = Integer.parseInt(option.substring(CHMOD.length()), 8);
            } else if (!option.equals("--link")) {
                throw instruction.error("COPY with " + option + " needs Docker");
            }
        } catch (NumberFormatException e) {
            throw instruction.error(option + " needs Docker. Without it, only numbers work, such as --chown=1000:1000");
        }
    }

    /** What Docker decides by looking into the image. */
    interface Directories {
        boolean contains(String path) throws IOException;
    }

    /** Mode of all files, {@code null} to keep that of each file. */
    Integer getMode() {
        return mode;
    }

    int getUser() {
        return user;
    }

    int getGroup() {
        return group;
    }

    List<Entry> findFiles(Path context, Directories existing) throws IOException {
        intoDirectory = isDirectory(existing);
        Path root = context.toRealPath();
        IgnoreFile ignore = IgnoreFile.read(root);
        List<Path> found = new ArrayList<>();
        for (String source : sources) {
            found.addAll(find(root, ignore, source));
        }
        if (found.size() > 1 && !intoDirectory) {
            throw instruction.error("The destination of several files has to end with /");
        }
        List<Entry> entries = new ArrayList<>();
        for (Path source : found) {
            addEntries(root, ignore, source, entries);
        }
        if (entries.isEmpty()) {
            throw instruction.error("Nothing to copy from " + String.join(" ", sources));
        }
        return entries;
    }

    private List<Path> find(Path root, IgnoreFile ignore, String source) throws IOException {
        String relative = source.replaceAll("^(\\./|/)+", ""); // sources always start at the context
        Path path = isPattern(relative) ? root : root.resolve(relative).normalize();
        if (!path.startsWith(root)) {
            throw instruction.error(source + " is outside of the build context");
        }
        List<Path> found = isPattern(relative) ? glob(root, relative) : List.of(path);
        List<Path> existing = found.stream()
                .filter(Files::exists)
                .filter(file -> file.equals(root) || Files.isDirectory(file) || !ignore.ignores(root.relativize(file)))
                .toList();
        if (existing.isEmpty()) {
            boolean ignored = found.stream().anyMatch(Files::exists);
            throw instruction.error(
                    source + (ignored ? " is excluded by .dockerignore" : " does not exist in " + root));
        }
        for (Path file : existing) {
            if (!file.toRealPath().startsWith(root)) {
                throw instruction.error(source + " links to a file outside of the build context");
            }
        }
        return existing;
    }

    private static boolean isPattern(String source) {
        return source.contains("*") || source.contains("?") || source.contains("[");
    }

    private static List<Path> glob(Path root, String pattern) throws IOException {
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        int depth = Path.of(pattern.replaceAll("[*?]", "x")).getNameCount();
        try (Stream<Path> files = Files.walk(root, pattern.contains("**") ? Integer.MAX_VALUE : depth)) {
            return files.filter(file -> !file.equals(root) && matcher.matches(root.relativize(file)))
                    .sorted()
                    .toList();
        }
    }

    /** Of a directory, Docker copies the content and not the directory itself. */
    private void addEntries(Path root, IgnoreFile ignore, Path source, List<Entry> entries) throws IOException {
        if (!Files.isDirectory(source)) {
            entries.add(new Entry(
                    source.toRealPath(), intoDirectory ? join(source.toFile().getName()) : join("")));
            return;
        }
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.sorted().toList()) {
                if (!file.equals(source) && !ignore.ignores(root.relativize(file))) {
                    entries.add(new Entry(
                            file, join(source.relativize(file).toString().replace('\\', '/'))));
                }
            }
        }
    }

    private boolean isDirectory(Directories existing) throws IOException {
        return destination.endsWith("/")
                || destination.equals(".")
                || destination.endsWith("/.")
                || existing.contains(ImageConfig.resolve(workingDirectory, destination));
    }

    private String join(String name) {
        return ImageConfig.resolve(ImageConfig.resolve(workingDirectory, destination), name);
    }
}
