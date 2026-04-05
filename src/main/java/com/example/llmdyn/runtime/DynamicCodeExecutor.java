// Java
package com.example.llmdyn.runtime;

import jakarta.persistence.Entity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.context.support.GenericApplicationContext;

import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.*;

@Service
public class DynamicCodeExecutor {

    private static final DateTimeFormatter RUN_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final GenericApplicationContext applicationContext;
    private final Map<String, DynamicClassLoader> classLoaders = new ConcurrentHashMap<>();
    private final BeanRegistrar beanRegistrar;

    private DynamicClassLoader currentClassLoader;

    public ClassLoader getDynamicClassLoader() {
        return this.currentClassLoader;
    }

    // Use the shared, Spring-managed BeanRegistrar
    public DynamicCodeExecutor(GenericApplicationContext ctx, BeanRegistrar beanRegistrar) {
        this.applicationContext = ctx;
        this.beanRegistrar = beanRegistrar;
    }

    public String compileLoadAndRegister(String fullClassName, String sourceCode, Path baseOutputDir) throws Exception {
        return compileLoadAndRegister(fullClassName, sourceCode, baseOutputDir, null);
    }

    public String compileLoadAndRegister(String fullClassName,
                                         String sourceCode,
                                         Path baseOutputDir,
                                         String runLabel) throws Exception {
        Map<String, String> classFiles = extractClasses(sourceCode);
        classFiles = normalizePrimaryClass(fullClassName, sourceCode, classFiles);
        if (classFiles.isEmpty()) {
            String preview = sourceCode.trim();
            if (preview.length() > 300) {
                preview = preview.substring(0, 300) + "...";
            }
            throw new DynamicCompilationException(
                    "No compilable class extracted from generated output. Preview: " + preview,
                    List.of(new DynamicCompiler.CompilationDiagnostic(
                            "ERROR",
                            null,
                            -1,
                            -1,
                            "No class/interface/enum declaration found in generated code."
                    ))
            );
        }
        return compileLoadAndRegisterMultiple(classFiles, baseOutputDir, runLabel);
    }

    private Map<String, String> normalizePrimaryClass(String requestedFullClassName,
                                                      String sourceCode,
                                                      Map<String, String> extractedClasses) {
        if (requestedFullClassName == null || requestedFullClassName.isBlank() || extractedClasses.isEmpty()) {
            return extractedClasses;
        }

        if (extractedClasses.containsKey(requestedFullClassName)) {
            return extractedClasses;
        }

        // When a single class is generated, trust the requested class name to avoid comment-driven misidentification.
        if (extractedClasses.size() == 1) {
            return new LinkedHashMap<>(Map.of(requestedFullClassName, sourceCode));
        }

        return extractedClasses;
    }

    private String compileLoadAndRegisterMultiple(Map<String, String> classFiles,
                                                  Path baseOutputDir,
                                                  String runLabel) throws Exception {
        String id = buildRunFolderName(runLabel);
        Path work = baseOutputDir.resolve(id);
        Files.createDirectories(work);

        List<Path> sourceFiles = new ArrayList<>();

        // Write all source files
        for (Map.Entry<String, String> entry : classFiles.entrySet()) {
            String fullClassName = entry.getKey();
            String classCode = entry.getValue();

            String packagePath;
            String simpleName;

            if (fullClassName.contains(".")) {
                packagePath = fullClassName.substring(0, fullClassName.lastIndexOf('.')).replace('.', '/');
                simpleName = fullClassName.substring(fullClassName.lastIndexOf('.') + 1);
            } else {
                packagePath = "";
                simpleName = fullClassName;
            }

            Path pkgPath = packagePath.isEmpty() ? work : work.resolve(packagePath);
            Files.createDirectories(pkgPath);
            Path sourceFile = pkgPath.resolve(simpleName + ".java");
            Files.writeString(sourceFile, classCode);
            sourceFiles.add(sourceFile);
        }

        // Compile all classes
        DynamicCompiler compiler = new DynamicCompiler();
        DynamicCompiler.CompilationResult compilationResult = compiler.compileMultiple(work, sourceFiles);
        if (!compilationResult.isSuccess()) {
            throw new DynamicCompilationException(
                    compilationResult.getPrimaryMessage(),
                    compilationResult.getDiagnostics()
            );
        }

        // Load all classes
        DynamicClassLoader loader = new DynamicClassLoader(work, this.getClass().getClassLoader());
        this.currentClassLoader = loader;
        Map<String, Class<?>> loadedClasses = new LinkedHashMap<>();

        for (String fullClassName : classFiles.keySet()) {
            classLoaders.put(fullClassName, loader);
            Class<?> clazz = loader.loadClass(fullClassName);
            loadedClasses.put(fullClassName, clazz);
        }

        // Separate entities, repositories, and other beans
        List<Map.Entry<String, Class<?>>> entities = new ArrayList<>();
        List<Map.Entry<String, Class<?>>> repositories = new ArrayList<>();
        List<Map.Entry<String, Class<?>>> others = new ArrayList<>();

        for (Map.Entry<String, Class<?>> entry : loadedClasses.entrySet()) {
            Class<?> clazz = entry.getValue();
            if (clazz.isAnnotationPresent(Entity.class)) {
                entities.add(entry);
            } else if (JpaRepository.class.isAssignableFrom(clazz)) {
                repositories.add(entry);
            } else {
                others.add(entry);
            }
        }

        // Step 1: Register all entities first
        for (Map.Entry<String, Class<?>> entry : entities) {
            String beanName = generateBeanName(entry.getValue());
            beanRegistrar.registerBean(entry.getValue(), beanName);
        }

        // Step 2: Recreate EntityManagerFactory with all entities
        if (!entities.isEmpty()) {
            beanRegistrar.recreateEntityManagerFactory();
        }

        // Step 3: Register repositories
        for (Map.Entry<String, Class<?>> entry : repositories) {
            String beanName = generateBeanName(entry.getValue());
            beanRegistrar.registerBean(entry.getValue(), beanName);
        }

        // Step 4: Register other beans (services, controllers, etc.) or track non-beans
        for (Map.Entry<String, Class<?>> entry : others) {
            String beanName = generateBeanName(entry.getValue());
            beanRegistrar.registerBean(entry.getValue(), beanName);
        }

        return "SUCCESS";
    }

    private String buildRunFolderName(String runLabel) {
        String ts = LocalDateTime.now().format(RUN_TS);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String normalized = normalizeLabel(runLabel);
        return normalized.isBlank() ? "run-" + ts + "-" + suffix : normalized + "-" + ts + "-" + suffix;
    }

    private String normalizeLabel(String runLabel) {
        if (runLabel == null || runLabel.isBlank()) {
            return "";
        }
        String normalized = runLabel.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-");
        normalized = normalized.replaceAll("-+", "-").replaceAll("^-|-$", "");
        return normalized.length() > 40 ? normalized.substring(0, 40) : normalized;
    }

    private String generateBeanName(Class<?> clazz) {
        String simpleName = clazz.getSimpleName();
        return Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
    }

    private Map<String, String> extractClasses(String sourceCode) {
        Map<String, String> classes = new LinkedHashMap<>();
        if (sourceCode == null || sourceCode.isBlank()) {
            return classes;
        }

        // Ignore comment text so words like "class for" in Javadoc are not parsed as a type declaration.
        String sanitizedSource = sourceCode
                .replaceAll("(?s)/\\*.*?\\*/", " ")
                .replaceAll("(?m)//.*$", " ");

        // Split by package declarations (each package = one class file)
        String[] parts = sanitizedSource.split("(?=package\\s+[\\w.]+;)");
        String[] originalParts = sourceCode.split("(?=package\\s+[\\w.]+;)");

        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            String original = i < originalParts.length ? originalParts[i].trim() : sourceCode;

            // Extract package name
            Pattern pkgPattern = Pattern.compile("package\\s+([\\w.]+);");
            Matcher pkgMatcher = pkgPattern.matcher(trimmed);
            String packageName = "";
            if (pkgMatcher.find()) {
                packageName = pkgMatcher.group(1);
            }

            // Prefer public top-level types, then fallback to package-private declarations.
            Pattern classPattern = Pattern.compile("\\bpublic\\s+(class|interface|enum)\\s+(\\w+)");
            Matcher classMatcher = classPattern.matcher(trimmed);
            boolean found = classMatcher.find();
            if (!found) {
                classPattern = Pattern.compile("\\b(class|interface|enum)\\s+(\\w+)");
                classMatcher = classPattern.matcher(trimmed);
                found = classMatcher.find();
            }
            if (found) {
                String className = classMatcher.group(2);
                String fullClassName = packageName.isEmpty() ? className : packageName + "." + className;
                classes.put(fullClassName, original);
            }
        }

        // Fallback: if no package declarations found, treat as single class
        if (classes.isEmpty()) {
            Pattern classPattern = Pattern.compile("\\bpublic\\s+(class|interface|enum)\\s+(\\w+)");
            Matcher matcher = classPattern.matcher(sanitizedSource);
            boolean found = matcher.find();
            if (!found) {
                classPattern = Pattern.compile("\\b(class|interface|enum)\\s+(\\w+)");
                matcher = classPattern.matcher(sanitizedSource);
                found = matcher.find();
            }
            if (found) {
                String className = matcher.group(2);
                classes.put(className, sourceCode);
            }
        }

        return classes;
    }

    public Object executeMethod(String fullClassName, String methodName, Object[] args) throws Exception {
        DynamicClassLoader loader = classLoaders.get(fullClassName);
        if (loader == null) {
            throw new IllegalStateException("Class not compiled yet: " + fullClassName);
        }

        Class<?> clazz = loader.loadClass(fullClassName);
        Object instance = clazz.getDeclaredConstructor().newInstance();

        java.lang.reflect.Method method = null;
        for (java.lang.reflect.Method m : clazz.getMethods()) {
            if (m.getName().equals(methodName) && m.getParameterCount() == args.length) {
                method = m;
                break;
            }
        }

        if (method == null) {
            throw new NoSuchMethodException("Method not found: " + methodName);
        }

        return method.invoke(instance, args);
    }
}