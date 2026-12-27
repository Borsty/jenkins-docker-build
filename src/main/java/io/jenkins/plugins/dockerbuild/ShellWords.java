package io.jenkins.plugins.dockerbuild;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/** Splits an instruction into words like Docker does: quotes, backslashes and variables. */
class ShellWords {
    private final String text;
    private final UnaryOperator<String> variables;
    private int position;

    private ShellWords(String text, UnaryOperator<String> variables) {
        this.text = text;
        this.variables = variables;
    }

    /** @param variables returns the value of a variable, {@code null} if it is not set */
    static List<String> split(String text, UnaryOperator<String> variables) {
        ShellWords scanner = new ShellWords(text, variables);
        List<String> words = new ArrayList<>();
        while (scanner.skipSpaces()) {
            words.add(scanner.read(true));
        }
        return words;
    }

    /** Replaces variables and quotes, but keeps spaces. */
    static String expand(String text, UnaryOperator<String> variables) {
        return new ShellWords(text, variables).read(false);
    }

    private boolean skipSpaces() {
        while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
            position++;
        }
        return position < text.length();
    }

    private String read(boolean stopAtSpace) {
        StringBuilder word = new StringBuilder();
        boolean quoted = false;
        while (position < text.length()) {
            char c = text.charAt(position++);
            if (c == '\'' && !quoted) {
                word.append(readUntilSingleQuote());
            } else if (c == '"') {
                quoted = !quoted;
            } else if (c == '\\' && position < text.length()) {
                word.append(readEscaped(quoted));
            } else if (c == '$') {
                word.append(readVariable());
            } else if (stopAtSpace && !quoted && Character.isWhitespace(c)) {
                break;
            } else {
                word.append(c);
            }
        }
        return word.toString();
    }

    private String readUntilSingleQuote() {
        int end = text.indexOf('\'', position);
        String literal = text.substring(position, end < 0 ? text.length() : end);
        position = end < 0 ? text.length() : end + 1;
        return literal;
    }

    private String readEscaped(boolean quoted) {
        char c = text.charAt(position++);
        boolean special = !quoted || c == '"' || c == '$' || c == '\\';
        return special ? String.valueOf(c) : "\\" + c;
    }

    private String readVariable() {
        if (position < text.length() && text.charAt(position) == '{') {
            int end = text.indexOf('}', position);
            if (end > 0) {
                String expression = text.substring(position + 1, end);
                position = end + 1;
                return evaluate(expression);
            }
        }
        int start = position;
        while (position < text.length() && isNamePart(text.charAt(position))) {
            position++;
        }
        return position == start ? "$" : valueOf(text.substring(start, position));
    }

    /** {@code NAME}, {@code NAME:-default} or {@code NAME:+replacement}. */
    private String evaluate(String expression) {
        int operator = expression.indexOf(':');
        if (operator < 0 || operator + 1 == expression.length()) {
            return valueOf(expression);
        }
        String value = valueOf(expression.substring(0, operator));
        String word = expand(expression.substring(operator + 2), variables);
        return switch (expression.charAt(operator + 1)) {
            case '-' -> value.isEmpty() ? word : value;
            case '+' -> value.isEmpty() ? "" : word;
            default -> throw new IllegalArgumentException("Cannot evaluate ${" + expression + "}");
        };
    }

    private String valueOf(String name) {
        String value = variables.apply(name);
        return value == null ? "" : value;
    }

    private static boolean isNamePart(char c) {
        return c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
    }
}
