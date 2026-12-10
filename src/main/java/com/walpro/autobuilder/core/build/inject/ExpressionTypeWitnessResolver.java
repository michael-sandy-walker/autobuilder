package com.walpro.autobuilder.core.build.inject;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter;
import com.walpro.autobuilder.core.build.BuildErrorClassifier;
import com.walpro.autobuilder.core.build.BuildErrorClassifier.Classification;
import com.walpro.autobuilder.run.build.BuildErrorKind;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.analysis.structure.JavaSources;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.walpro.autobuilder.run.build.InjectorFixRecord;
/**
 * T2-FF: carries out the widening the code already chose. A generic call's type parameter is fixed by an earlier call
 * in a returned expression and contradicted by a later one ({@code x.map(f).orElse(other)}); the method's declared
 * return type has ALREADY been widened (it carries a wildcard) -- but a declared type cannot reach into the expression,
 * so the conflict stands. The repair states the declared type on the call that fixed the narrower one
 * ({@code x.<D>map(f).orElse(other)}), which is what the widening meant.
 *
 * <p><b>The field case.</b> Run 2026-11-22_16-06-49: the relayed hint said "widen the declared type or throw", the
 * model widened the method's declared type in five attempts running, and the error stood every time; the controllers
 * never compiled before the deadline.
 *
 * <p><b>What it does not do.</b> It never chooses between widening and throwing (T2-FF's recorded decision: a design
 * call about the artifact): a method whose declared type carries no wildcard is left to the model. It names no
 * library and no method: the call it marks is whichever one the returned expression's outermost call is made on. A
 * wrong guess fails the re-probe and is rolled back like every injector fix.
 */
@Slf4j
@Component
@Order(40)
public class ExpressionTypeWitnessResolver implements CompileFixResolver {

    private static final Pattern SITE = Pattern.compile(
            "(?m)^\\s*(?:\\[ERROR\\]\\s*)?(\\S+\\.java):(?:\\[(\\d+),\\d+\\]|(\\d+):\\s*error:)\\s*"
                    + "incompatible types: inference variable \\w+ has incompatible bounds");

    @Override
    public Optional<FixProposal> resolve(Classification classification, String missingToken, String stderr,
                                         CycleContextData context) {
        if (stderr == null || context == null || context.outputPath() == null) return Optional.empty();
        Path root = Path.of(context.outputPath());
        String plain = BuildErrorClassifier.ANSI_ESCAPE.matcher(stderr).replaceAll("");
        Map<String, List<Integer>> sites = new LinkedHashMap<>();
        Matcher m = SITE.matcher(plain);
        while (m.find()) {
            String rel = DeclaredAccessorResolver.relative(m.group(1), root);
            int line = Integer.parseInt(m.group(2) != null ? m.group(2) : m.group(3));
            List<Integer> lines = sites.computeIfAbsent(rel, k -> new ArrayList<>());
            if (!lines.contains(line)) lines.add(line);
        }
        Map<String, String> edited = new LinkedHashMap<>();
        List<String> summaries = new ArrayList<>();
        for (var e : sites.entrySet()) {
            String source = read(root.resolve(e.getKey()));
            if (source == null) continue;
            String witnessed = witnessed(source, e.getValue(), summaries);
            if (witnessed != null && !witnessed.equals(source)) edited.put(e.getKey(), witnessed);
        }
        if (edited.isEmpty()) return Optional.empty();
        List<FileMutation> mutations = new ArrayList<>();
        edited.forEach((path, content) -> mutations.add(new FileMutation(path, content)));
        String description = "Stated the method's already-widened declared type on the call that fixed a narrower one: "
                + String.join("; ", summaries);
        log.info("CompileFixInjector: expression-type-witness -- {}", description);
        return Optional.of(new FixProposal(mutations, new InjectorFixRecord("expression-type-witness",
                classification == null ? BuildErrorKind.UNKNOWN : classification.kind(), null, List.copyOf(edited.keySet()),
                description)));
    }

    /**
     * {@code source} with a type witness on the call each conflict site's returned expression is made on, where the
     * enclosing method's declared return type carries a wildcard; null when no site qualifies.
     */
    static String witnessed(String source, List<Integer> lines, List<String> summaries) {
        CompilationUnit unit = JavaSources.parser().parse(source).getResult().orElse(null);
        if (unit == null) return null;
        LexicalPreservingPrinter.setup(unit);
        boolean changed = false;
        for (int line : lines) {
            for (ReturnStmt ret : unit.findAll(ReturnStmt.class)) {
                if (!spans(ret, line) || ret.getExpression().isEmpty()) continue;
                MethodDeclaration method = ret.findAncestor(MethodDeclaration.class).orElse(null);
                if (method == null || !method.getType().asString().contains("?")) continue;
                if (!(ret.getExpression().get() instanceof MethodCallExpr outer)) continue;
                if (!(outer.getScope().orElse(null) instanceof MethodCallExpr fixing)) continue;
                if (fixing.getTypeArguments().isPresent()) continue;
                Type declared = method.getType().clone();
                fixing.setTypeArguments(new NodeList<>(declared));
                summaries.add(method.getNameAsString() + "(): ." + fixing.getNameAsString() + " given <"
                        + declared.asString() + ">");
                changed = true;
            }
        }
        return changed ? LexicalPreservingPrinter.print(unit) : null;
    }

    private static boolean spans(Node n, int line) {
        int from = n.getBegin().map(b -> b.line).orElse(-1);
        int to = n.getEnd().map(e -> e.line).orElse(-1);
        return from <= line && line <= to;
    }

    private static String read(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            return null;
        }
    }
}
