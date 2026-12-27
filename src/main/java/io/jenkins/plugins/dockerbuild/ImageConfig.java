package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.AbortException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The configuration of the base image, changed by the instructions of a Dockerfile. Anything else stays as it is. */
class ImageConfig {
    private static final String ENV = "Env";

    private final ObjectNode image;
    private final ObjectNode container;
    private final Instant created;
    private final Map<String, String> arguments = new HashMap<>();
    private final Map<String, String> environment = new HashMap<>();
    private boolean commandSet;

    ImageConfig(ObjectNode image, Instant created) throws AbortException {
        this.image = image;
        this.created = created;
        container = image.withObjectProperty("config");
        if (container.path("OnBuild").size() > 0) {
            throw new AbortException("The base image has ONBUILD instructions, they need Docker");
        }
        container.path(ENV).forEach(variable -> {
            String[] parts = variable.asText().split("=", 2);
            environment.put(parts[0], parts.length < 2 ? "" : parts[1]);
        });
        image.put("created", created.toString());
    }

    ObjectNode toJson() {
        return image;
    }

    /** The value in {@code ENV}, else in {@code ARG}. */
    String variable(String name) {
        return environment.getOrDefault(name, arguments.get(name));
    }

    String workingDirectory() {
        String directory = container.path("WorkingDir").asText("");
        return directory.isEmpty() ? "/" : directory;
    }

    void apply(Instruction instruction, Dockerfile dockerfile, Map<String, String> buildArguments)
            throws AbortException {
        switch (instruction.keyword()) {
            case "ARG" ->
                Dockerfile.declareArguments(instruction, arguments, buildArguments, dockerfile.globalArguments());
            case "ENV" -> pairs(instruction).forEach(this::setEnvironment);
            case "LABEL" -> pairs(instruction).forEach(container.withObjectProperty("Labels")::put);
            case "EXPOSE" ->
                instruction
                        .words(this::variable)
                        .forEach(port -> container
                                .withObjectProperty("ExposedPorts")
                                .putObject(port.contains("/") ? port : port + "/tcp"));
            case "VOLUME" ->
                instruction
                        .words(this::variable)
                        .forEach(volume ->
                                container.withObjectProperty("Volumes").putObject(volume));
            case "WORKDIR" -> container.put("WorkingDir", resolve(workingDirectory(), single(instruction)));
            case "USER" -> container.put("User", single(instruction));
            case "STOPSIGNAL" -> container.put("StopSignal", single(instruction));
            case "CMD" -> {
                setCommand("Cmd", instruction);
                commandSet = true;
            }
            case "ENTRYPOINT" -> {
                setCommand("Entrypoint", instruction);
                if (!commandSet) {
                    container.remove("Cmd"); // that of the base image belongs to its own entry point
                }
            }
            default -> throw instruction.error("Unexpected " + instruction.keyword());
        }
        addHistory(instruction, true);
    }

    void addLayer(Instruction instruction, String uncompressedDigest) {
        ObjectNode rootFileSystem = image.withObjectProperty("rootfs");
        rootFileSystem.withArrayProperty("diff_ids").add(uncompressedDigest);
        addHistory(instruction, false);
    }

    private void addHistory(Instruction instruction, boolean empty) {
        ObjectNode entry = image.withArrayProperty("history").addObject();
        entry.put("created", created.toString());
        entry.put("created_by", instruction.toString());
        entry.put("comment", "Jenkins docker-build");
        if (empty) {
            entry.put("empty_layer", true);
        }
    }

    private void setEnvironment(String name, String value) {
        environment.put(name, value);
        ArrayNode variables = container.withArrayProperty(ENV);
        String variable = name + "=" + value;
        for (int i = 0; i < variables.size(); i++) {
            if (variables.get(i).asText().startsWith(name + "=")) {
                variables.set(i, variable);
                return;
            }
        }
        variables.add(variable);
    }

    private void setCommand(String property, Instruction instruction) {
        ArrayNode command = container.putArray(property);
        instruction.command().forEach(command::add);
    }

    /** {@code a=1 b=2} or the old form {@code a 1}. */
    private Map<String, String> pairs(Instruction instruction) throws AbortException {
        String[] parts = instruction.arguments().split("\\s+", 2);
        if (!parts[0].contains("=")) {
            if (parts.length < 2) {
                throw instruction.error("Expected " + instruction.keyword() + " name=value");
            }
            return Map.of(parts[0], ShellWords.expand(parts[1], this::variable));
        }
        Map<String, String> pairs = new LinkedHashMap<>();
        for (String word : instruction.words(this::variable)) {
            int equals = word.indexOf('=');
            if (equals < 1) {
                throw instruction.error("Expected name=value instead of " + word);
            }
            pairs.put(word.substring(0, equals), word.substring(equals + 1));
        }
        return pairs;
    }

    private String single(Instruction instruction) throws AbortException {
        List<String> words = instruction.words(this::variable);
        if (words.size() != 1) {
            throw instruction.error(instruction.keyword() + " needs exactly one value");
        }
        return words.get(0);
    }

    /** Resolves a path in the image, on any operating system of the agent. */
    static String resolve(String directory, String path) {
        String joined = path.startsWith("/") ? path : directory + "/" + path;
        ArrayDeque<String> parts = new ArrayDeque<>();
        for (String part : joined.split("/+")) {
            if (part.equals("..")) {
                parts.pollLast();
            } else if (!part.isEmpty() && !part.equals(".")) {
                parts.add(part);
            }
        }
        return "/" + String.join("/", parts);
    }

    /** When the base image was built, {@code null} if it does not say. */
    static Instant readCreated(JsonNode image) {
        try {
            return Instant.parse(image.path("created").asText());
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
