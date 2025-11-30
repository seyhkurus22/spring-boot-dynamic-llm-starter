package com.example.llmdyn.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class DatabaseCleanupService {

    private final EntityManagerFactory dynamicEntityManagerFactory;

    public DatabaseCleanupService(@Qualifier("dynamicEntityManagerFactory") EntityManagerFactory dynamicEntityManagerFactory) {
        this.dynamicEntityManagerFactory = dynamicEntityManagerFactory;
    }

    public void clearAllTables() {
        // Check if EntityManagerFactory is open
        if (!dynamicEntityManagerFactory.isOpen()) {
            System.out.println("⚠️  EntityManagerFactory is closed, skipping database cleanup");
            return;
        }

        EntityManager em = null;
        try {
            em = dynamicEntityManagerFactory.createEntityManager();
            em.getTransaction().begin();
            em.createNativeQuery("TRUNCATE TABLE book RESTART IDENTITY CASCADE").executeUpdate();
            em.getTransaction().commit();
            System.out.println("✅ Database cleared successfully");
        } catch (Exception e) {
            if (em != null && em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            System.err.println("⚠️  Failed to clear database: " + e.getMessage());
            // Don't throw - allow test to continue
        } finally {
            if (em != null && em.isOpen()) {
                em.close();
            }
        }
    }
}