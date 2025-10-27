package com.example.llmdyn.runtime;

import org.springframework.stereotype.Service;
import org.springframework.context.support.GenericApplicationContext;

import java.nio.file.*;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class DynamicCodeExecutor {

    private final GenericApplicationContext applicationContext;
    private final Map<String, DynamicClassLoader> classLoaders = new ConcurrentHashMap<>();

    public DynamicCodeExecutor(GenericApplicationContext ctx) {
        this.applicationContext = ctx;
    }

    public String compileLoadAndRegister(String fullClassName, String sourceCode, Path baseOutputDir) throws Exception {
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