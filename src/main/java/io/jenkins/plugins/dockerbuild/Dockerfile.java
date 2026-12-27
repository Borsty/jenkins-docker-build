package io.jenkins.plugins.dockerbuild;

import hudson.AbortException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A Dockerfile that only adds files and settings to its base image.
 *
 * @param from the base image
 * @param globalArguments values of {@code ARG} before {@code FROM}
 * @param instructions everything after {@code FROM}
 */
record Dockerfile(String from, Map<String, String> globalArguments, List<Instruction> instructions)
        implements Serializable {
    private static final Set<String> SUPPORTED = Set.of(
            "ARG", "CMD", "COPY", "ENTRYPOINT", "ENV", "EXPOSE", "LABEL", "STOPSIGNAL", "USER", "VOLUME", "WORKDIR");

    static boolean isSupported(String keyword) {
        return SUPPORTED.contains(keyword);
    }

    static Dockerfile parse(String text, Map<String, String> buildArguments) throws AbortException {
        String from = null;
        Map<String, String> arguments = new HashMap<>();
        List<Instruction> instructions = new ArrayList<>();
        for (Instruction instruction : split(text)) {
            if (instruction.keyword().equals("FROM")) {
                if (from != null) {
                    throw instruction.error("Builds with several stages need Docker");
                }
                from = parseFrom(instruction, arguments);
            } else if (!SUPPORTED.contains(instruction.keyword())) {
                throw instruction.error(instruction.keyword()
                        + " needs Docker, which this node does not have. Without it, only these work: "
                        + String.join(", ", SUPPORTED.stream().sorted().toList()));
            } else if (from != null) {
                instructions.add(instruction);
            } else if (instruction.keyword().equals("ARG")) {
                declareArguments(instruction, arguments, buildArguments, Map.of());
            } else {
                throw instruction.error("The first instruction has to be FROM");
            }
        }
        if (from == null) {
            throw new AbortException("The Dockerfile has no FROM");
        }
        return new Dockerfile(from, arguments, instructions);
    }

    /** Adds the variables of {@code ARG NAME} and {@code ARG NAME=default}. */
    static void declareArguments(
            Instruction instruction,
            Map<String, String> declared,
            Map<String, String> buildArguments,
            Map<String, String> inherited)
            throws AbortException {
        for (String word : instruction.words(declared::get)) {
            int equals = word.indexOf('=');
            String name = equals < 0 ? word : word.substring(0, equals);
            String defaultValue = equals < 0 ? inherited.get(name) : word.substring(equals + 1);
            String value = buildArguments.getOrDefault(name, defaultValue);
            if (value != null) {
                declared.put(name, value);
            }
        }
    }

    private static String parseFrom(Instruction instruction, Map<String, String> arguments) throws AbortException {
        List<String> words = instruction.words(arguments::get);
        boolean named = words.size() == 3 && words.get(1).equalsIgnoreCase("as");
        if (words.isEmpty() || words.get(0).startsWith("--") || words.size() > 1 && !named) {
            throw instruction.error("Expected FROM <image>");
        }
        return words.get(0);
    }

    /** Joins lines that end with a backslash and drops comments. */
    static List<Instruction> split(String text) {
        List<Instruction> instructions = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int start = 0;
        String[] lines = text.replace("﻿", "").split("\r?\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].stripTrailing();
            if (line.isEmpty() || line.stripLeading().startsWith("#")) {
                continue;
            }
            if (current.isEmpty()) {
                start = i + 1;
            }
            boolean continued = line.endsWith("\\");
            current.append(continued ? line.substring(0, line.length() - 1) : line);
            if (!continued) {
                instructions.add(toInstruction(start, current.toString()));
                current.setLength(0);
            }
        }
        if (!current.isEmpty()) {
            instructions.add(toInstruction(start, current.toString()));
        }
        return instructions;
    }

    private static Instruction toInstruction(int line, String text) {
        String[] parts = text.strip().split("\\s+", 2);
        return new Instruction(line, parts[0].toUpperCase(Locale.ROOT), parts.length < 2 ? "" : parts[1].strip());
    }
}
