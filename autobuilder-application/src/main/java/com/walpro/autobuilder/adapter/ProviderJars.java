package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.settings.CapabilityExecutionProperties;
import com.walpro.autobuilder.util.HashingUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * T4-MO: candidate providers that arrive as jars in the capabilities folder. Each jar is loaded in a class loader of
 * its own, which sees the JDK and the capability contract ({@code capability.api}, {@code kernel.domain}) and nothing
 * else of Autobuilder; the providers in it are found through {@link ServiceLoader}. This keeps a provider from
 * reaching into the host's classes -- it is not a security sandbox: a provider's code runs in the host's JVM.
 */
@Slf4j
@Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the providers loaded from the capabilities folder: read from the jars there, not part of a project's state")
public class ProviderJars {

    /** The manifest attribute a jar the loop built names its source revision in. */
    public static final String SOURCE_REVISION = "Autobuilder-Source-Revision";

    /** What a provider's class loader may take from the host: the JDK and the capability contract. */
    private static final List<String> SHARED = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.",
            "com.walpro.autobuilder.capability.api.", "com.walpro.autobuilder.kernel.domain.");

    /** One provider out of a jar, with the jar it came from. */
    public record Loaded(CandidateCapability provider, String jar, String digest, Optional<String> sourceRevision) {}

    private final Path directory;
    private final Map<String, List<Loaded>> byJarDigest = new LinkedHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public ProviderJars(CapabilityExecutionProperties config) {
        this(Path.of(config.getDirectory()));
    }

    ProviderJars(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    /** No folder: the host's own providers only. */
    public static ProviderJars none() {
        return new ProviderJars(Path.of("/nonexistent-capabilities"));
    }

    public Path directory() {
        return directory;
    }

    /** The jar files in the folder, by name. */
    public List<String> available() throws IOException {
        if (!Files.isDirectory(directory)) return List.of();
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(path -> path.getFileName().toString().endsWith(".jar") && Files.isRegularFile(path))
                    .map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    /**
     * The providers in the folder's jar {@code name}, loaded once per jar content. Fails when the name leaves the
     * folder, the jar is unreadable, or it holds no candidate provider.
     */
    public synchronized List<Loaded> load(String name) throws IOException {
        Path jar = directory.resolve(name).normalize();
        if (!jar.getParent().equals(directory) || !name.endsWith(".jar") || !Files.isRegularFile(jar)) {
            throw new IOException("No jar named " + name + " in " + directory);
        }
        String digest = HashingUtils.hashBytesSha256(Files.readAllBytes(jar));
        var known = byJarDigest.get(digest);
        if (known != null) return known;
        Optional<String> revision;
        try (var file = new JarFile(jar.toFile())) {
            var manifest = file.getManifest();
            revision = Optional.ofNullable(manifest == null ? null : manifest.getMainAttributes().getValue(SOURCE_REVISION));
        }
        var loader = new URLClassLoader("capability-jar:" + name, new URL[]{jar.toUri().toURL()},
                new SharedOnly(ProviderJars.class.getClassLoader()));
        var loaded = new ArrayList<Loaded>();
        try {
            for (var provider : ServiceLoader.load(CandidateCapability.class, loader)) {
                loaded.add(new Loaded(provider, name, digest, revision));
            }
        } catch (ServiceConfigurationError | LinkageError e) {
            throw new IOException("The jar " + name + " could not be loaded: " + e.getMessage(), e);
        }
        if (loaded.isEmpty()) throw new IOException("The jar " + name + " holds no candidate provider");
        byJarDigest.put(digest, List.copyOf(loaded));
        return byJarDigest.get(digest);
    }

    /** Every provider loaded so far, in the order the jars were loaded. */
    public synchronized List<Loaded> loaded() {
        return byJarDigest.values().stream().flatMap(List::stream).toList();
    }

    /** The jar a provider was loaded from; empty for one of the host's own. */
    public synchronized Optional<Loaded> of(CandidateCapability provider) {
        return loaded().stream().filter(entry -> entry.provider() == provider).findFirst();
    }

    /** The loaded provider of {@code reference}; empty when none was loaded. */
    public synchronized Optional<Loaded> of(CapabilityReference reference) {
        return loaded().stream().filter(entry -> entry.provider().descriptor().reference().equals(reference)).findFirst();
    }

    /** At startup, so a provider registered in an earlier JVM is selectable again. */
    @jakarta.annotation.PostConstruct
    void start() {
        loadAll();
    }

    /** Loads every jar in the folder; one that cannot be loaded is reported and skipped. */
    public void loadAll() {
        try {
            for (var name : available()) {
                try {
                    load(name);
                } catch (IOException | RuntimeException e) {
                    log.warn("T4-MO: the capability jar {} was not loaded: {}", name, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("T4-MO: the capabilities folder {} could not be read: {}", directory, e.getMessage());
        }
    }

    /** A parent that hands out only the shared packages, and no resources of the host's. */
    private static final class SharedOnly extends ClassLoader {
        private final ClassLoader host;

        SharedOnly(ClassLoader host) {
            super(null);
            this.host = host;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            for (String prefix : SHARED) {
                if (name.startsWith(prefix)) return host.loadClass(name);
            }
            throw new ClassNotFoundException(name + " is not part of the capability contract");
        }

        @Override
        public URL getResource(String name) {
            return null;
        }

        @Override
        public Enumeration<URL> getResources(String name) {
            return Collections.emptyEnumeration();
        }
    }
}
