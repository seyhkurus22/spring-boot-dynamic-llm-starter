package com.example.llmdyn.runtime;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicCodeExecutorPrimaryClassTest {

    @SuppressWarnings("unchecked")
    @Test
    void normalizePrimaryClassKeepsClassesWhenRequestedMainClassExists() throws Exception {
        DynamicCodeExecutor executor = new DynamicCodeExecutor(null);
        Method method = DynamicCodeExecutor.class.getDeclaredMethod(
                "normalizePrimaryClass",
                String.class,
                String.class,
                Map.class
        );
        method.setAccessible(true);

        Map<String, String> extracted = new LinkedHashMap<>();
        extracted.put("com.example.llmdyn.dynamic.utils.MathUtils", "public class MathUtils {}\n");

        Map<String, String> normalized = (Map<String, String>) method.invoke(
                executor,
                "com.example.llmdyn.dynamic.utils.MathUtils",
                "package com.example.llmdyn.dynamic.utils; public class MathUtils {}",
                extracted
        );

        assertEquals(1, normalized.size());
        assertEquals("public class MathUtils {}\n", normalized.get("com.example.llmdyn.dynamic.utils.MathUtils"));
    }

    @Test
    void normalizePrimaryClassFailsWhenRequestedMainClassIsMissing() throws Exception {
        DynamicCodeExecutor executor = new DynamicCodeExecutor(null);
        Method method = DynamicCodeExecutor.class.getDeclaredMethod(
                "normalizePrimaryClass",
                String.class,
                String.class,
                Map.class
        );
        method.setAccessible(true);

        Map<String, String> extracted = new LinkedHashMap<>();
        extracted.put("com.example.llmdyn.dynamic.model.Customer", "public class Customer {}\n");

        InvocationTargetException ex = assertThrows(InvocationTargetException.class, () -> method.invoke(
                executor,
                "com.example.llmdyn.dynamic.service.CustomerService",
                "package com.example.llmdyn.dynamic.model; public class Customer {}",
                extracted
        ));

        Throwable cause = ex.getCause();
        assertEquals(DynamicCompilationException.class, cause.getClass());
        assertTrue(cause.getMessage().contains("CustomerService"));
    }
}

