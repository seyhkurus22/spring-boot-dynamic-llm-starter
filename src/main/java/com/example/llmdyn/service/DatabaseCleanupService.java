package com.example.llmdyn.service;

import com.example.llmdyn.runtime.BeanRegistrar;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class DatabaseCleanupService {

    @Autowired
    private BeanRegistrar beanRegistrar;

    private final EntityManagerFactory dynamicEntityManagerFactory;

    public DatabaseCleanupService(@Qualifier("dynamicEntityManagerFactory") EntityManagerFactory dynamicEntityManagerFactory) {
        this.dynamicEntityManagerFactory = dynamicEntityManagerFactory;
    }

    public void clearAllTables() {
        // Skip cleanup if EMF is already closed (will be recreated for next test)
        if (!dynamicEntityManagerFactory.isOpen()) {
            System.out.println("⚠️  EntityManagerFactory is closed, clearing entity registry only");
            beanRegistrar.clearEntities();
            return;
        }

        EntityManager em = null;
        try {
            em = dynamicEntityManagerFactory.createEntityManager();
            em.getTransaction().begin();

            String[] tables = {"book", "user", "product"};
            for (String table : tables) {
                try {
                    em.createNativeQuery("TRUNCATE TABLE " + table + " RESTART IDENTITY CASCADE").executeUpdate();
                } catch (Exception e) {
                    // Table might not exist, continue
                }
            }

            em.getTransaction().commit();
            System.out.println("✅ Database cleared successfully");
        } catch (Exception e) {
            if (em != null && em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            System.err.println("⚠️  Failed to clear database: " + e.getMessage());
        } finally {
            if (em != null && em.isOpen()) {
                em.close();
            }
        }

        // Clear entity registry for next test
        beanRegistrar.clearEntities();
    }
}