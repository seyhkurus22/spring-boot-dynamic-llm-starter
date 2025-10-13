package com.example.llmdyn.service;

import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Collectors;

@Service
public class ProjectContextService {

    public String getProjectContext() {
        StringBuilder context = new StringBuilder();

        // Add project structure
        context.append("Project Structure:\n");
        context.append(getProjectStructure());

        // Add existing source files
        context.append("\nExisting Source Files:\n");
        context.append(getSourceFiles());

        // Add dependencies from pom.xml
        context.append("\nProject Dependencies:\n");
        context.append(getPomDependencies());

        return context.toString();
    }

    private String getProjectStructure() {
        // Basic project structure info
        return "- Spring Boot application\n- Package: com.example.llmdyn\n- Main class: LlMDynApplication\n";
    }

    private String getSourceFiles() {
        StringBuilder files = new StringBuilder();
        try {
            Path srcPath = Paths.get("src/main/java/com/example/llmdyn");
            if (Files.exists(srcPath)) {
                Files.walk(srcPath)
                        .filter(path -> path.toString().endsWith(".java"))
                        .forEach(path -> {
                            try {
                                files.append("File: ").append(path.getFileName()).append("\n");
                                files.append(Files.readString(path)).append("\n\n");
                            } catch (IOException e) {
                                // Log error
                            }
                        });
            }
        } catch (IOException e) {
            files.append("Error reading source files\n");
        }
        return files.toString();
    }

    private String getPomDependencies() {
        try {
            Path pomPath = Paths.get("pom.xml");
            if (Files.exists(pomPath)) {
                return Files.readString(pomPath);
            }
        } catch (IOException e) {
            // Log error
        }
        return "Could not read pom.xml";
    }
}