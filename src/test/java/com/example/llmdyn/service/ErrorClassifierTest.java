package com.example.llmdyn.service;

import com.example.llmdyn.model.ErrorCode;
import com.example.llmdyn.model.FailureDetail;
import com.example.llmdyn.model.FailureLevel;
import com.example.llmdyn.runtime.DynamicCompilationException;
import com.example.llmdyn.runtime.DynamicCompiler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ErrorClassifierTest {

    @Test
    void classifyGenerationApiError() {
        FailureDetail detail = ErrorClassifier.classify(
                "generation",
                new RuntimeException("OpenAI API error: invalid_api_key"),
                "OpenAI API error: invalid_api_key"
        );

        assertEquals(FailureLevel.LEVEL_1_GENERATION_EXTRACTION, detail.getLevel());
        assertEquals(ErrorCode.GEN_LLM_API_ERROR, detail.getErrorCode());
    }

    @Test
    void classifyCompilationCannotFindSymbolFromMessage() {
        FailureDetail detail = ErrorClassifier.classify(
                "compilation",
                null,
                "cannot find symbol"
        );

        assertEquals(FailureLevel.LEVEL_2_COMPILATION, detail.getLevel());
        assertEquals(ErrorCode.CMP_CANNOT_FIND_SYMBOL, detail.getErrorCode());
    }

    @Test
    void classifyCompilationFromDynamicCompilationException() {
        DynamicCompilationException ex = new DynamicCompilationException(
                "';' expected",
                List.of(new DynamicCompiler.CompilationDiagnostic("ERROR", "Sample.java", 12, 8, "';' expected"))
        );

        FailureDetail detail = ErrorClassifier.classify("generation", ex, ex.getMessage());

        assertEquals(FailureLevel.LEVEL_2_COMPILATION, detail.getLevel());
        assertEquals(ErrorCode.CMP_SYNTAX_ERROR, detail.getErrorCode());
    }

    @Test
    void classifySpringBeanCreation() {
        FailureDetail detail = ErrorClassifier.classify(
                "execution",
                new BeanCreationException("testBean", "failed"),
                "BeanCreationException"
        );

        assertEquals(FailureLevel.LEVEL_3_SPRING_CONTEXT_INIT, detail.getLevel());
        assertEquals(ErrorCode.CTX_BEAN_CREATION, detail.getErrorCode());
    }

    @Test
    void classifyPersistenceSqlException() {
        FailureDetail detail = ErrorClassifier.classify(
                "execution",
                new SQLException("constraint violation"),
                "constraint violation"
        );

        assertEquals(FailureLevel.LEVEL_4_PERSISTENCE_DATABASE, detail.getLevel());
        assertEquals(ErrorCode.DB_SQL_EXCEPTION, detail.getErrorCode());
    }

    @Test
    void classifyExecutionNoSuchMethod() {
        FailureDetail detail = ErrorClassifier.classify(
                "execution",
                new NoSuchMethodException("Method not found"),
                "Method not found"
        );

        assertEquals(FailureLevel.LEVEL_5_FUNCTIONAL_MERGED, detail.getLevel());
        assertEquals(ErrorCode.EXEC_NO_SUCH_METHOD, detail.getErrorCode());
    }

    @Test
    void classifyHibernateFloatingScaleAsPersistenceSchemaMismatch() {
        FailureDetail detail = ErrorClassifier.classify(
                "execution",
                new IllegalArgumentException("scale has no meaning for floating point numbers"),
                "Failed to recreate dynamic EntityManagerFactory: scale has no meaning for floating point numbers"
        );

        assertEquals(FailureLevel.LEVEL_4_PERSISTENCE_DATABASE, detail.getLevel());
        assertEquals(ErrorCode.DB_SCHEMA_MISMATCH, detail.getErrorCode());
    }

    @Test
    void classifyClosedEntityManagerFactoryAsPersistenceException() {
        FailureDetail detail = ErrorClassifier.classify(
                "execution",
                new IllegalStateException("EntityManagerFactory is closed"),
                "Request processing failed: java.lang.IllegalStateException: EntityManagerFactory is closed"
        );

        assertEquals(FailureLevel.LEVEL_4_PERSISTENCE_DATABASE, detail.getLevel());
        assertEquals(ErrorCode.DB_PERSISTENCE_EXCEPTION, detail.getErrorCode());
    }

    @Test
    void classifyClosedJdbcRollbackAsPersistenceException() {
        FailureDetail detail = ErrorClassifier.classify(
                "execution",
                new RuntimeException("Unable to rollback against JDBC Connection", new SQLException("Connection is closed")),
                "JpaSystemException: Unable to rollback against JDBC Connection; Connection is closed"
        );

        assertEquals(FailureLevel.LEVEL_4_PERSISTENCE_DATABASE, detail.getLevel());
        assertEquals(ErrorCode.DB_PERSISTENCE_EXCEPTION, detail.getErrorCode());
    }

    @Test
    void functionalFailureUsesAssertionMismatchCode() {
        FailureDetail detail = ErrorClassifier.functionalFailure("execution", "Assertion mismatch in method 'x'");

        assertEquals(FailureLevel.LEVEL_5_FUNCTIONAL_MERGED, detail.getLevel());
        assertEquals(ErrorCode.EXEC_ASSERTION_MISMATCH, detail.getErrorCode());
    }
}

