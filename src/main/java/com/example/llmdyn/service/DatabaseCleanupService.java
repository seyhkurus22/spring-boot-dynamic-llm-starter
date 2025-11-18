package com.example.llmdyn.service;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DatabaseCleanupService {

    private final EntityManager entityManager;

    public DatabaseCleanupService(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Transactional(transactionManager = "transactionManager", propagation = Propagation.REQUIRES_NEW)
    public void clearAllTables() {
        try {
            entityManager.createNativeQuery("TRUNCATE TABLE book RESTART IDENTITY CASCADE").executeUpdate();
            entityManager.flush();
            entityManager.clear();
            System.out.println("Database cleared successfully");
        } catch (Exception e) {
            System.err.println("Warning: Could not clear database: " + e.getMessage());
        }
    }
}