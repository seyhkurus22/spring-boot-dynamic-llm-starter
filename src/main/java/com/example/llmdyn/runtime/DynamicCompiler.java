
package com.example.llmdyn.runtime;

import javax.tools.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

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

    public boolean compileMultiple(Path baseDir, List<Path> sourceFiles) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null);

        List<String> sourcePaths = sourceFiles.stream()
                .map(Path::toString)
                .collect(Collectors.toList());

        Iterable<? extends JavaFileObject> compilationUnits = fileManager.getJavaFileObjectsFromStrings(sourcePaths);

        List<String> options = Arrays.asList(
                "-d", baseDir.toString(),
                "-cp", System.getProperty("java.class.path")
        );

        JavaCompiler.CompilationTask task = compiler.getTask(null, fileManager, diagnostics, options, null, compilationUnits);
        boolean success = task.call();

        if (!success) {
            for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                System.err.println(d);
            }
        }

        fileManager.close();
        return success;
    }
}
