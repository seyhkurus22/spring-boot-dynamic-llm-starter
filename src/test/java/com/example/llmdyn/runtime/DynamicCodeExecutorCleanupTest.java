package com.example.llmdyn.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicCodeExecutorCleanupTest {

    @TempDir
    Path tempDir;

    @Test
    void clearBaseOutputDirectoryDeletesExistingContentsAndKeepsRoot() throws Exception {
        Path baseOutputDir = tempDir.resolve("generated-classes");
        Path nestedFile = baseOutputDir.resolve("run-1234").resolve("com/example/Test.java");
        Files.createDirectories(nestedFile.getParent());
        Files.writeString(nestedFile, "class Test {}");

        invokeClearBaseOutputDirectory(baseOutputDir);

        assertTrue(Files.exists(baseOutputDir));
        assertTrue(Files.isDirectory(baseOutputDir));
        assertFalse(Files.exists(nestedFile));
        try (var stream = Files.list(baseOutputDir)) {
            assertTrue(stream.findAny().isEmpty());
        }
    }

    @Test
    void clearBaseOutputDirectoryCreatesMissingDirectory() throws Exception {
        Path baseOutputDir = tempDir.resolve("generated-classes");

        invokeClearBaseOutputDirectory(baseOutputDir);

        assertTrue(Files.exists(baseOutputDir));
        assertTrue(Files.isDirectory(baseOutputDir));
    }

    @Test
    void clearBaseOutputDirectoryRejectsFilePath() throws Exception {
        Path baseOutputFile = tempDir.resolve("generated-classes");
        Files.writeString(baseOutputFile, "not a directory");

        assertThrows(IllegalStateException.class, () -> invokeClearBaseOutputDirectory(baseOutputFile));
    }

    private void invokeClearBaseOutputDirectory(Path baseOutputDir) throws Exception {
        DynamicCodeExecutor executor = new DynamicCodeExecutor(null);
        Method method = DynamicCodeExecutor.class.getDeclaredMethod("clearBaseOutputDirectory", Path.class);
        method.setAccessible(true);
        method.invoke(executor, baseOutputDir);
    }
}
