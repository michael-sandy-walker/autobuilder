package com.walpro.autobuilder.core.merge;

import com.walpro.autobuilder.core.build.PreservedMembers;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T1-GX: what a merged file lost of the file its merge was decided to start from -- the base side's declarations, which
 * a merge may add to but not drop or change.
 *
 * <p><b>The harm, from the field.</b> {@code data/gradient-flower-field-2}, 2026-11-21: a conflict over {@code app/pom.xml}
 * was decided "use the receiving project's pom.xml but add missing dependencies from the brought project". The merged
 * file written for it carried the brought project's {@code artifactId} and no start class -- identical to neither side
 * -- and was accepted; the jar could not start. Nothing compared the result with the side the decision named.
 *
 * <p><b>What counts as a declaration</b>, per kind of file, with no knowledge of any one build tool:
 * <ul>
 *   <li>Java source: the base's members, by signature ({@link PreservedMembers}, which keeps an adopted file's the same
 *       way) -- one the candidate changed or removed is lost.</li>
 *   <li>Any XML file: every leaf value the base declares exactly once, by its element path. A list (several elements on
 *       one path, as a build file's dependencies) is not one declaration, so what the other side brings can be added;
 *       a single value (the project's own coordinates, its one start class) must survive with the same text.</li>
 *   <li>Any other file: no opinion -- the result is empty.</li>
 * </ul>
 * A candidate that cannot be read is no opinion either: the build reports it.
 */
public final class BaseDeclarations {

    private BaseDeclarations() {
    }

    /** What of {@code base} the {@code candidate} for {@code path} dropped or changed; empty when nothing, or no opinion. */
    public static List<String> lost(String path, String base, String candidate) {
        if (base == null || candidate == null || base.equals(candidate) || path == null) return List.of();
        if (path.endsWith(".java")) return PreservedMembers.restore(base, candidate).restored();
        if (base.stripLeading().startsWith("<")) return xmlLost(base, candidate);
        return List.of();
    }

    static List<String> xmlLost(String base, String candidate) {
        Map<String, List<String>> before = leaves(base);
        Map<String, List<String>> after = leaves(candidate);
        if (before == null || after == null) return List.of();
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : before.entrySet()) {
            if (e.getValue().size() != 1) continue;               // a list, not one declaration
            String value = e.getValue().get(0);
            List<String> now = after.get(e.getKey());
            if (now == null) out.add(e.getKey() + " = " + value + " (removed)");
            else if (!now.contains(value)) out.add(e.getKey() + " = " + value + " (now " + String.join(", ", now) + ")");
        }
        return out;
    }

    /** Element path to the texts of the leaf elements on it, in document order; null when the text is not XML. */
    private static Map<String, List<String>> leaves(String xml) {
        Document doc;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
            f.setNamespaceAware(false);
            doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        walk(doc.getDocumentElement(), "/" + doc.getDocumentElement().getTagName(), out);
        return out;
    }

    private static void walk(Element el, String path, Map<String, List<String>> out) {
        NodeList kids = el.getChildNodes();
        boolean leaf = true;
        for (int i = 0; i < kids.getLength(); i++) {
            Node k = kids.item(i);
            if (k instanceof Element child) {
                leaf = false;
                walk(child, path + "/" + child.getTagName(), out);
            }
        }
        if (leaf) {
            String text = el.getTextContent() == null ? "" : el.getTextContent().strip();
            if (!text.isEmpty()) out.computeIfAbsent(path, k -> new ArrayList<>()).add(text);
        }
    }
}
