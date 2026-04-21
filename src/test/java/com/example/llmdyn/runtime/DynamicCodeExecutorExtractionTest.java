package com.example.llmdyn.runtime;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicCodeExecutorExtractionTest {

    @SuppressWarnings("unchecked")
    @Test
    void extractClassesUsesAstForMultipleTopLevelTypes() throws Exception {
        String code = """
                package com.example.llmdyn.dynamic.utils;

                /** Utility class for array manipulations. */
                public class ArrayUtils {
                    public int findMax(int[] array) { return 0; }
                }

                class Helper {
                    void run() {}
                }
                """;

        DynamicCodeExecutor executor = new DynamicCodeExecutor(null);
        Method extractClasses = DynamicCodeExecutor.class.getDeclaredMethod("extractClasses", String.class);
        extractClasses.setAccessible(true);

        Map<String, String> classes = (Map<String, String>) extractClasses.invoke(executor, code);

        assertTrue(classes.containsKey("com.example.llmdyn.dynamic.utils.ArrayUtils"));
        assertTrue(classes.containsKey("com.example.llmdyn.dynamic.utils.Helper"));
        assertEquals(2, classes.size());
    }
}

