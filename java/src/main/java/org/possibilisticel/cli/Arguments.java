package org.possibilisticel.cli;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Every option takes a value except --overwrite */
public final class Arguments {
    private final Map<String, String> values;

    private Arguments(Map<String, String> values) {
        this.values = values;
    }

    public static Arguments parse(String[] args) {
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            if (!token.startsWith("--")) {
                throw new IllegalArgumentException("Expected an option beginning with --, got: " + token);
            }
            String key = token.substring(2);
            if (key.isBlank()) {
                throw new IllegalArgumentException("Empty option name");
            }

            String value = "true";
            if (!key.equals("overwrite")) {
                if (++i == args.length || args[i].startsWith("--") || args[i].isBlank()) {
                    throw new IllegalArgumentException("Missing value for " + token);
                }
                value = args[i];
            }
            if (values.put(key, value) != null) {
                throw new IllegalArgumentException("Option supplied more than once: " + token);
            }
        }
        return new Arguments(values);
    }

    public void allowOnly(String... names) {
        Set<String> unknown = new LinkedHashSet<>(values.keySet());
        unknown.removeAll(List.of(names));
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown option(s): " + String.join(", ", unknown));
        }
    }

    public String require(String key) {
        String value = values.get(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing required option --" + key);
        }
        return value;
    }

    public String get(String key, String defaultValue) {
        return values.getOrDefault(key, defaultValue);
    }

    public double getDouble(String key, double defaultValue) {
        return values.containsKey(key) ? Double.parseDouble(values.get(key)) : defaultValue;
    }

    public Path requirePath(String key) {
        return Path.of(require(key));
    }

    public boolean overwrite() {
        return values.containsKey("overwrite");
    }

    public List<String> getCsv(String key, String defaultValue) {
        return Arrays.stream(get(key, defaultValue).split(","))
                .map(String::trim).filter(value -> !value.isEmpty()).toList();
    }
}
