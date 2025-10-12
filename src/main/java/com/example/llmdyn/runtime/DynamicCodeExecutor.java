
package com.example.llmdyn.runtime;

import org.springframework.stereotype.Service;
import org.springframework.context.support.GenericApplicationContext;

import java.nio.file.*;
import java.util.UUID;

@Service
public class DynamicCodeExecutor {

    private final GenericApplicationContext applicationContext;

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
        Class<?> clazz = loader.loadClass(fullClassName);
        new BeanRegistrar(applicationContext).registerBean(clazz);
        return "SUCCESS";
    }
}
