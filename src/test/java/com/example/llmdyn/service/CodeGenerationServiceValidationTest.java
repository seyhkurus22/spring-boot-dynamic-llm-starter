package com.example.llmdyn.service;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeGenerationServiceValidationTest {

    private final CodeGenerationService service = new CodeGenerationService(null, null, null);

    @Test
    void rejectFloatingPointPrecisionScaleMapping() {
        String source = """
                package com.example.llmdyn.model;
                
                import jakarta.persistence.*;
                
                @Entity
                class Product {
                    @Column(precision = 10, scale = 2)
                    private Double price;
                }
                """;

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> invokeValidate(source));
        assertTrue(ex.getMessage().contains("invalid JPA numeric mapping"));
    }

    @Test
    void allowBigDecimalPrecisionScaleMapping() {
        String source = """
                package com.example.llmdyn.model;
                
                import jakarta.persistence.*;
                import java.math.BigDecimal;
                
                @Entity
                class Product {
                    @Column(precision = 10, scale = 2)
                    private BigDecimal price;
                }
                """;

        assertDoesNotThrow(() -> invokeValidate(source));
    }

    private void invokeValidate(String sourceCode) throws Exception {
        Method method = CodeGenerationService.class.getDeclaredMethod("validateExtractedJavaSource", String.class);
        method.setAccessible(true);
        try {
            method.invoke(service, sourceCode);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof Exception e) {
                throw e;
            }
            throw ex;
        }
    }
}

