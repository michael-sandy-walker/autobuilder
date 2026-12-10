package com.walpro.autobuilder.analysis.diff.builder;

import com.walpro.autobuilder.structure.JavaStructureParser;
import com.walpro.autobuilder.structure.model.ParsedElement;

import com.walpro.autobuilder.run.analysis.StructuralDiffNode;
public class StructuralJavaDiffBuilder {

    public static StructuralDiffNode diffJavaFile(
            String relPath,
            String oldContent,
            String newContent
    ) {
        // Parse old and new as ParsedElement trees
        ParsedElement oldRoot = oldContent != null ? JavaStructureParser.parse(relPath, oldContent) : null;
        ParsedElement newRoot = newContent != null ? JavaStructureParser.parse(relPath, newContent) : null;

        return StructuralDiffBuilder.diff(oldRoot, newRoot);
    }
}
