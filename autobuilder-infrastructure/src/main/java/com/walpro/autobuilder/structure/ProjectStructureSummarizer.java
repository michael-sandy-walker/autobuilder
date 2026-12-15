package com.walpro.autobuilder.structure;

import java.io.IOException;

public interface ProjectStructureSummarizer {
    String summarizeProjectStructure(String rootDirectory) throws IOException;
}
