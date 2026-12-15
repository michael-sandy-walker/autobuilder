package com.walpro.autobuilder.port;

import java.nio.file.Path;
import java.util.Set;

/** T4-MI: what a project's sources define, read from the tree named -- never from a tree assumed. */
public interface ProjectSymbols {

    /** The simple names of the types the sources under {@code root} declare. */
    Set<String> definedSymbolsIn(Path root);
}
