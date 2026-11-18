package experiment;

import compression.Algorithms;
import java.nio.file.Path;
import java.util.*;

/** Strict command-line parsing: misspelled experiment parameters must not be ignored. */
final class Options {
    private final Map<String, String> values = new LinkedHashMap<>();
    final String command;
    private static final Set<String> COMMON = Set.of("input", "output", "files", "algorithms", "threads",
            "warmups", "repetitions", "chunk-bytes", "seed", "timeout-ms", "max-bytes");

    Options(String[] args) {
        command = args.length == 0 ? "help" : args[0];
        if (!Set.of("help", "--help", "receive", "run", "local", "smoke").contains(command))
            throw new IllegalArgumentException("Unknown command: " + command);
        Set<String> allowed = new HashSet<>();
        if (command.equals("receive")) allowed.addAll(Set.of("bind", "port", "timeout-ms"));
        else if (Set.of("run", "local", "smoke").contains(command)) {
            allowed.addAll(COMMON);
            if (command.equals("run")) allowed.addAll(Set.of("host", "port", "network-label",
                    "bandwidth-mbps", "latency-ms", "loss-percent"));
        }
        for (int i = 1; i < args.length; i += 2) {
            if (!args[i].startsWith("--") || i + 1 >= args.length)
                throw new IllegalArgumentException("Expected --option value, got: " + args[i]);
            String key = args[i].substring(2);
            if (!allowed.contains(key)) throw new IllegalArgumentException("Unknown option for " + command + ": --" + key);
            if (values.putIfAbsent(key, args[i + 1]) != null)
                throw new IllegalArgumentException("Duplicate option: --" + key);
        }
    }

    String get(String key, String fallback) { return values.getOrDefault(key, fallback); }
    Path path(String key, String fallback) { return Path.of(get(key, fallback)).toAbsolutePath().normalize(); }
    int integer(String key, int fallback, int min, int max) {
        try {
            int value = Integer.parseInt(get(key, Integer.toString(fallback)));
            if (value < min || value > max) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + key + " must be an integer in [" + min + ", " + max + "]");
        }
    }
    long seed() {
        try { return Long.parseLong(get("seed", "42")); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("--seed must be a signed 64-bit integer"); }
    }
    double number(String key, double max) {
        try {
            double value = Double.parseDouble(get(key, "0"));
            if (!Double.isFinite(value) || value < 0 || value > max) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + key + " must be a finite number in [0, " + max + "]");
        }
    }
    List<String> list(String key, String fallback) {
        List<String> result = Arrays.stream(get(key, fallback).split(",", -1)).map(String::trim).toList();
        if (result.stream().anyMatch(String::isEmpty) || new HashSet<>(result).size() != result.size())
            throw new IllegalArgumentException("--" + key + " must be a nonempty list without duplicates");
        return result;
    }
    List<String> algorithms() {
        List<String> result = list("algorithms", String.join(",", Algorithms.ids()));
        for (String id : result) if (!Algorithms.ids().contains(id))
            throw new IllegalArgumentException("Unknown algorithm: " + id + "; choose " + Algorithms.ids());
        return result;
    }
    List<Integer> threads() {
        try {
            List<Integer> result = list("threads", command.equals("smoke") ? "1,2" : "1,2,4")
                    .stream().map(Integer::parseInt).toList();
            if (result.stream().anyMatch(n -> n < 1 || n > 64) || new HashSet<>(result).size() != result.size())
                throw new NumberFormatException();
            return result;
        } catch (NumberFormatException e) { throw new IllegalArgumentException("--threads must list distinct integers in [1, 64]"); }
    }
}
