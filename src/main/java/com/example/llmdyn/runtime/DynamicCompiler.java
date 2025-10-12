
package com.example.llmdyn.runtime;

import javax.tools.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;

public class DynamicCompiler {
    public boolean compile(Path outputDir, Path sourceFile) throws IOException {
        Files.createDirectories(outputDir);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("No system Java compiler available.");
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(null, null, null)) {
            Iterable<? extends JavaFileObject> cu = fm.getJavaFileObjectsFromFiles(List.of(sourceFile.toFile()));
            return compiler.getTask(null, fm, null, List.of("-d", outputDir.toString()), null, cu).call();
        }
    }
}
