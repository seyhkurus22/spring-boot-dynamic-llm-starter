package com.example.llmdyn.service;

import com.example.llmdyn.model.FailureDetail;
import com.example.llmdyn.model.FailureLevel;
import jakarta.persistence.PersistenceException;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.UnsatisfiedDependencyException;
import org.springframework.dao.DataAccessException;
import org.springframework.orm.jpa.JpaSystemException;

import java.sql.SQLException;

public final class ErrorClassifier {

    private ErrorClassifier() {
    }

    public static FailureDetail classify(String stage, Throwable throwable, String message) {
        String safeMessage = message == null ? "" : message;
        FailureLevel level = classifyLevel(stage, throwable, safeMessage);
        String exceptionType = throwable == null ? null : throwable.getClass().getSimpleName();
        return new FailureDetail(level, stage, safeMessage, exceptionType);
    }

    public static FailureDetail functionalFailure(String stage, String message) {
        return new FailureDetail(FailureLevel.LEVEL_5_FUNCTIONAL_MERGED, stage, message, null);
    }

    private static FailureLevel classifyLevel(String stage, Throwable throwable, String message) {
        if ("compilation".equals(stage) || looksLikeCompilation(message)) {
            return FailureLevel.LEVEL_2_COMPILATION;
        }

        if (hasCause(throwable, BeanCreationException.class)
                || hasCause(throwable, UnsatisfiedDependencyException.class)
                || hasCause(throwable, NoSuchBeanDefinitionException.class)
                || looksLikeSpringContext(message)) {
            return FailureLevel.LEVEL_3_SPRING_CONTEXT_INIT;
        }

        if (hasCause(throwable, PersistenceException.class)
                || hasCause(throwable, DataAccessException.class)
                || hasCause(throwable, JpaSystemException.class)
                || hasCause(throwable, SQLException.class)
                || looksLikePersistence(message)) {
            return FailureLevel.LEVEL_4_PERSISTENCE_DATABASE;
        }

        if ("generation".equals(stage) || "extraction".equals(stage)) {
            return FailureLevel.LEVEL_1_GENERATION_EXTRACTION;
        }

        return FailureLevel.UNCLASSIFIED;
    }

    private static boolean looksLikeCompilation(String message) {
        String msg = message.toLowerCase();
        return msg.contains("compilation failed")
                || msg.contains("cannot find symbol")
                || msg.contains("package does not exist")
                || msg.contains("incompatible types");
    }

    private static boolean looksLikeSpringContext(String message) {
        String msg = message.toLowerCase();
        return msg.contains("beancreationexception")
                || msg.contains("unsatisfieddependencyexception")
                || msg.contains("beandefinitionstoreexception")
                || msg.contains("nosuchbeandefinitionexception");
    }

    private static boolean looksLikePersistence(String message) {
        String msg = message.toLowerCase();
        return msg.contains("persistenceexception")
                || msg.contains("dataintegrityviolationexception")
                || msg.contains("hibernate")
                || msg.contains("ddl")
                || msg.contains("constraint")
                || msg.contains("column")
                || msg.contains("relation");
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> target) {
        Throwable current = throwable;
        while (current != null) {
            if (target.isAssignableFrom(current.getClass())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}

