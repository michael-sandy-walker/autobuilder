package com.walpro.autobuilder.build;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What a project's own configuration says about how it is served: its context path, its port, its settings lines. One
 * reading of the rule, used by the cold read's report and by the boot gate and the evolution briefing, which ask for the
 * prefix every route is served under (T4-CQ; moved out of {@code ColdReadService} by T4-MN so the gate does not depend
 * on the cold read).
 */
public final class ServerConfiguration {

    /** The server settings found in the project's {@code application*} files. */
    public record Settings(String contextPath, String port, List<String> lines) {
    }

    private ServerConfiguration() {
    }

    /** The server settings in the given configuration files, keyed by file name. */
    public static Settings read(Map<String, String> files) {
        String contextPath = null, port = null;
        List<String> settings = new ArrayList<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            String name = e.getKey();
            if (!name.contains("application") || (!name.endsWith(".properties") && !name.endsWith(".yml"))) continue;
            for (String line : e.getValue().split("\\R")) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("#")) continue;
                settings.add(t);
                if (t.startsWith("server.servlet.context-path")) contextPath = valueAfter(t);
                if (t.startsWith("server.port")) port = valueAfter(t);
            }
        }
        return new Settings(contextPath, port, settings);
    }

    /**
     * The path prefix every route of the tree at {@code root} is served under, when its own configuration declares one;
     * empty when it declares none.
     *
     * <p>Found by the first adopted project: its routes were declared as {@code /basic/add} and answered at
     * {@code /calculator/basic/add}, and the boot gate, asking the declared path, reported a working route as a 404 and
     * raised a work item to "fix" it. The prefix is configuration, not code.
     */
    public static Optional<String> servedPrefix(Path root) {
        if (root == null) return Optional.empty();
        Path resources = root.resolve("src").resolve("main").resolve("resources");
        if (!Files.isDirectory(resources)) return Optional.empty();
        Map<String, String> config = new LinkedHashMap<>();
        try (var files = Files.list(resources)) {
            for (Path f : files.toList()) {
                if (Files.isRegularFile(f)) config.put(f.getFileName().toString(), Files.readString(f));
            }
        } catch (IOException | UncheckedIOException e) {
            return Optional.empty();
        }
        String path = read(config).contextPath();
        if (path == null) return Optional.empty();
        path = path.strip();
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (path.isEmpty()) return Optional.empty();
        return Optional.of(path.startsWith("/") ? path : "/" + path);
    }

    private static String valueAfter(String line) {
        int i = line.indexOf('=');
        if (i < 0) i = line.indexOf(':');
        return i < 0 ? null : line.substring(i + 1).strip();
    }
}
