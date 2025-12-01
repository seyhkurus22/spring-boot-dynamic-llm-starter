// src/main/java/com/example/llmdyn/service/DatabaseCleanupService.java
package com.example.llmdyn.service;

import com.example.llmdyn.runtime.BeanRegistrar;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class DatabaseCleanupService {

    @Autowired
    private BeanRegistrar beanRegistrar;

    private final EntityManagerFactory dynamicEntityManagerFactory;

    public DatabaseCleanupService(@Qualifier("dynamicEntityManagerFactory") EntityManagerFactory dynamicEntityManagerFactory) {
        this.dynamicEntityManagerFactory = dynamicEntityManagerFactory;
    }

    public void cleanDatabase() {
        List<Class<?>> entities = beanRegistrar.getRegisteredEntities();
        if (entities.isEmpty()) {
            System.out.println("ℹ️ No entities to clean, skipping database cleanup");
            return;
        }
        EntityManager em = dynamicEntityManagerFactory.createEntityManager();
        em.getTransaction().begin();
        try {
            for (Class<?> entityClass : entities) {
                String tableName = beanRegistrar.getTableName(entityClass);
                System.out.println("Truncating table: " + tableName);
                em.createNativeQuery("TRUNCATE TABLE \"" + tableName + "\" RESTART IDENTITY CASCADE").executeUpdate();
            }
            em.getTransaction().commit();
            System.out.println("✅ Database cleaned successfully");
        } catch (Exception e) {
            em.getTransaction().rollback();
            System.err.println("Failed to clean database: " + e.getMessage());
        } finally {
            em.close();
        }
    }

    public void clearAllTables() {
        cleanDatabase();
        beanRegistrar.clearEntities();
        beanRegistrar.recreateEntityManagerFactory();
        System.out.println("✅ Database and entity registry cleared successfully");
    }

    // Truncate a single table by name
    public void truncateTable(String tableName) {
        EntityManager em = dynamicEntityManagerFactory.createEntityManager();
        em.getTransaction().begin();
        try {
            System.out.println("Truncating table: " + tableName);
            em.createNativeQuery("TRUNCATE TABLE \"" + tableName + "\" RESTART IDENTITY CASCADE").executeUpdate();
            em.getTransaction().commit();
            System.out.println("✅ Table truncated: " + tableName);
        } catch (Exception e) {
            em.getTransaction().rollback();
            System.err.println("Failed to truncate table " + tableName + ": " + e.getMessage());
        } finally {
            em.close();
        }
    }
}