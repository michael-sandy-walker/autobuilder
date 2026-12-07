package com.walpro.autobuilder.analysis.heuristic;

import java.util.Collection;

/**
 * T2-FR: a deleted file the same change writes again under another path, with the same file name, was MOVED. The
 * deletion heuristics read only the deleted path, so a package move scored as losing the file (the entry point in run
 * 2026-12-07_16-51-43, {@code Book.java} in run 2026-12-08_00-23-10). The same reading
 * {@code PackageConsolidationService} applies: writing the new path and deleting the old one is a move.
 */
final class Moves {
    private Moves() {}

    static boolean isMoved(String deletedPath, Collection<String> writtenPaths) {
        if (deletedPath == null || writtenPaths == null) return false;
        String name = fileName(deletedPath);
        if (name.isEmpty()) return false;
        for (String written : writtenPaths) {
            if (written != null && !written.equals(deletedPath) && fileName(written).equals(name)) return true;
        }
        return false;
    }

    private static String fileName(String path) {
        String p = path.replace('\\', '/');
        return p.substring(p.lastIndexOf('/') + 1);
    }
}
