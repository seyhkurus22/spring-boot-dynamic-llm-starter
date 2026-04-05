package com.example.llmdyn.runtime;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicCodeExecutorPrimaryClassTest {

    @SuppressWarnings("unchecked")
    @Test
    void normalizePrimaryClassUsesRequestedNameWhenSingleExtractedClassMismatches() throws Exception {
        DynamicCodeExecutor executor = new DynamicCodeExecutor(null, null);
        Method method = DynamicCodeExecutor.class.getDeclaredMethod(
                "normalizePrimaryClass",
                String.class,
                String.class,
                Map.class
        );
        method.setAccessible(true);

        Map<String, String> extracted = new LinkedHashMap<>();
        extracted.put("com.example.llmdyn.dynamic.utils.providing", "public class MathUtils {}\n");

        Map<String, String> normalized = (Map<String, String>) method.invoke(
                executor,
                "com.example.llmdyn.dynamic.utils.MathUtils",
                "package com.example.llmdyn.dynamic.utils; public class MathUtils {}",
                extracted
        );

        assertEquals(1, normalized.size());
        assertTrue(normalized.containsKey("com.example.llmdyn.dynamic.utils.MathUtils"));
    }
}

