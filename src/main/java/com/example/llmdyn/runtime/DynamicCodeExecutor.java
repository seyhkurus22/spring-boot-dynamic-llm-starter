package com.example.llmdyn.runtime;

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

    public DynamicCodeExecutor(GenericApplicationContext ctx) {
        this.applicationContext = ctx;
    }

    public String compileLoadAndRegister(String fullClassName, String sourceCode, Path baseOutputDir) throws Exception {
        Map<String, String> classFiles = extractClasses(sourceCode);

        if (classFiles.size() > 1) {
            return compileLoadAndRegisterMultiple(classFiles, baseOutputDir);
        }

        // Single class - original logic
        String id = UUID.randomUUID().toString();
        Path work = baseOutputDir.resolve(id);
        Files.createDirectories(work);

        String simpleName = fullClassName.substring(fullClassName.lastIndexOf('.') + 1);
        Path pkgPath = work.resolve(fullClassName.substring(0, fullClassName.lastIndexOf('.')).replace('.', '/'));
        Files.createDirectories(pkgPath);
        Path sourceFile = pkgPath.resolve(simpleName + ".java");
        Files.writeString(sourceFile, sourceCode);

        DynamicCompiler compiler = new DynamicCompiler();
        boolean ok = compiler.compile(work, sourceFile);
        if (!ok) return "COMPILATION_FAILED";

        DynamicClassLoader loader = new DynamicClassLoader(work, this.getClass().getClassLoader());
        classLoaders.put(fullClassName, loader);
        Class<?> clazz = loader.loadClass(fullClassName);
        new BeanRegistrar(applicationContext).registerBean(clazz);
        return "SUCCESS";
    }

    private String compileLoadAndRegisterMultiple(Map<String, String> classFiles, Path baseOutputDir) throws Exception {
        String id = UUID.randomUUID().toString();
        Path work = baseOutputDir.resolve(id);
        Files.createDirectories(work);

        List<Path> sourceFiles = new ArrayList<>();

        for (Map.Entry<String, String> entry : classFiles.entrySet()) {
            String fullClassName = entry.getKey();
            String classCode = entry.getValue();

            String packagePath;
            String simpleName;

            if (fullClassName.contains(".")) {
                packagePath = fullClassName.substring(0, fullClassName.lastIndexOf('.')).replace('.', '/');
                simpleName = fullClassName.substring(fullClassName.lastIndexOf('.') + 1);
            } else {
                packagePath = "";  // No package (default package)
                simpleName = fullClassName;
            }

            Path pkgPath = packagePath.isEmpty() ? work : work.resolve(packagePath);
            Files.createDirectories(pkgPath);
            Path sourceFile = pkgPath.resolve(simpleName + ".java");
            Files.writeString(sourceFile, classCode);
            sourceFiles.add(sourceFile);
        }

        DynamicCompiler compiler = new DynamicCompiler();
        boolean ok = compiler.compileMultiple(work, sourceFiles);
        if (!ok) return "COMPILATION_FAILED";

        DynamicClassLoader loader = new DynamicClassLoader(work, this.getClass().getClassLoader());
        BeanRegistrar registrar = new BeanRegistrar(applicationContext);

        for (String fullClassName : classFiles.keySet()) {
            classLoaders.put(fullClassName, loader);
            Class<?> clazz = loader.loadClass(fullClassName);
            registrar.registerBean(clazz);
        }

        return "SUCCESS";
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

    private int findMatchingBrace(String code, int start) {
        int count = 1;
        for (int i = start + 1; i < code.length(); i++) {
            if (code.charAt(i) == '{') count++;
            else if (code.charAt(i) == '}') count--;
            if (count == 0) return i;
        }
        return code.length() - 1;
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