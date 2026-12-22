package com.walpro.autobuilder.testsupport;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

/** T4-MO: a candidate provider built into a real jar at test time, as one arrives in the capabilities folder. */
public final class ProviderJarFixture {
    private ProviderJarFixture() {}

    /**
     * Compiles a provider class {@code fixture.<simpleName>} against the test classpath and packs it, with its service
     * file and the source-revision manifest entry when one is given, into {@code folder/jarName}.
     *
     * @param namespace  the capability's namespace
     * @param name       the capability's name, version 1
     * @param written    what the provider writes to Ledger.txt
     * @param constructor statements run in the provider's constructor (to reach a host class, for instance)
     */
    public static Path build(Path folder, String jarName, String simpleName, String namespace, String name,
                             String written, String constructor, String sourceRevision) throws IOException {
        return build(folder, jarName, simpleName, namespace, name, "Ledger.txt", written, constructor, sourceRevision);
    }

    /** As above, writing {@code written} to {@code path}. */
    public static Path build(Path folder, String jarName, String simpleName, String namespace, String name, String path,
                             String written, String constructor, String sourceRevision) throws IOException {
        return build(folder, jarName, simpleName, namespace, name, "1", path, written, constructor, sourceRevision);
    }

    /** As above, of capability version {@code version}. */
    public static Path build(Path folder, String jarName, String simpleName, String namespace, String name, String version,
                             String path, String written, String constructor, String sourceRevision) throws IOException {
        Path work = Files.createTempDirectory("provider-jar");
        Path source = work.resolve("src/fixture/" + simpleName + ".java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
                package fixture;
                import com.walpro.autobuilder.capability.api.*;
                import com.walpro.autobuilder.kernel.domain.QualifiedName;
                import com.walpro.autobuilder.kernel.domain.capability.*;
                import java.util.*;
                public class %s implements CandidateCapability {
                    public %s() { %s }
                    public CapabilityDescriptor descriptor() {
                        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId(new QualifiedName("%s", "%s")),
                                new CapabilityVersion("%s")), "%s from a jar", Set.of(new CapabilityType("autobuilder", "evolution", 1)),
                                Set.of(), Set.of(CONTRACT), Set.of(CandidateWrite.ARTIFACT_WRITE),
                                Optional.of(VerificationProcedure.TASK_REPLAY));
                    }
                    public CapabilityResult<Answer> execute(Request input, ExecutionContext context) {
                        return new CapabilityResult.Success<>(new Changes(List.of(new Write("%s", "%s")), List.of(),
                                "update ledger", null), List.of(), Map.of());
                    }
                }
                """.formatted(simpleName, simpleName, constructor, namespace, name, version, name, path, written));
        Path classes = work.resolve("classes");
        Files.createDirectories(classes);
        int status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-classpath",
                System.getProperty("java.class.path"), "-d", classes.toString(), source.toString());
        if (status != 0) throw new IOException("The fixture provider did not compile");
        Files.createDirectories(folder);
        Path jar = folder.resolve(jarName);
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (sourceRevision != null) manifest.getMainAttributes().putValue("Autobuilder-Source-Revision", sourceRevision);
        try (var out = new JarOutputStream(Files.newOutputStream(jar), manifest); Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, out);
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry("META-INF/services/com.walpro.autobuilder.capability.api.CandidateCapability"));
            write(out, "fixture." + simpleName + "\n");
            out.closeEntry();
        }
        return jar;
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
    }
}
