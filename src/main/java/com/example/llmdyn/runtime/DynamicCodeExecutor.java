// Java
package com.example.llmdyn.runtime;

import jakarta.persistence.Entity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.context.support.GenericApplicationContext;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.*;

@Service
public class DynamicCodeExecutor {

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
        Map<String, String> classFiles = extractClasses(sourceCode);
        return compileLoadAndRegisterMultiple(classFiles, baseOutputDir);
    }

    private String compileLoadAndRegisterMultiple(Map<String, String> classFiles, Path baseOutputDir) throws Exception {
        String id = UUID.randomUUID().toString();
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

    private String generateBeanName(Class<?> clazz) {
        String simpleName = clazz.getSimpleName();
        return Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
    }

    private Map<String, String> extractClasses(String sourceCode) {
        Map<String, String> classes = new LinkedHashMap<>();

        // Split by package declarations (each package = one class file)
        String[] parts = sourceCode.split("(?=package\\s+[\\w.]+;)");

        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;

            // Extract package name
            Pattern pkgPattern = Pattern.compile("package\\s+([\\w.]+);");
            Matcher pkgMatcher = pkgPattern.matcher(trimmed);
            String packageName = "";
            if (pkgMatcher.find()) {
                packageName = pkgMatcher.group(1);
            }

            // Extract class name
            Pattern classPattern = Pattern.compile("public\\s+(class|interface|enum)\\s+(\\w+)");
            Matcher classMatcher = classPattern.matcher(trimmed);
            if (classMatcher.find()) {
                String className = classMatcher.group(2);
                String fullClassName = packageName.isEmpty() ? className : packageName + "." + className;
                classes.put(fullClassName, trimmed);
            }
        }

        // Fallback: if no package declarations found, treat as single class
        if (classes.isEmpty()) {
            Pattern classPattern = Pattern.compile("public\\s+(class|interface|enum)\\s+(\\w+)");
            Matcher matcher = classPattern.matcher(sourceCode);
            if (matcher.find()) {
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