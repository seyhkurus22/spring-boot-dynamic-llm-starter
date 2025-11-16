package com.example.llmdyn.runtime;

import jakarta.persistence.Entity;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactoryBean;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class BeanRegistrar {
    private final GenericApplicationContext applicationContext;
    private static final List<Class<?>> registeredEntities = new ArrayList<>();
    private final Set<Class<?>> registeredClasses = new HashSet<>();

    public BeanRegistrar(GenericApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    public void registerBean(Class<?> clazz, String beanName) {
        if (clazz.isAnnotationPresent(Entity.class)) {
            System.out.println("Registering entity: " + clazz.getName());
            addEntityToManagerFactory(clazz);
            registeredClasses.add(clazz);
        } else if (JpaRepository.class.isAssignableFrom(clazz)) {
            System.out.println("Registering repository: " + clazz.getName());
            registerJpaRepository(clazz, beanName);
            registeredClasses.add(clazz);
        } else if (clazz.isAnnotationPresent(Service.class)) {
            System.out.println("Registering service: " + clazz.getName());
            registerService(clazz, beanName);
            registeredClasses.add(clazz);
        } else if (clazz.isAnnotationPresent(RestController.class) || clazz.isAnnotationPresent(Controller.class)) {
            System.out.println("Registering controller: " + clazz.getName());
            registerController(clazz, beanName);
            registeredClasses.add(clazz);
        } else {
            System.out.println("Registering generic bean: " + clazz.getName());
            registerGenericBean(clazz, beanName);
            registeredClasses.add(clazz);
        }
    }

    private void addEntityToManagerFactory(Class<?> entityClass) {
        if (!registeredEntities.contains(entityClass)) {
            registeredEntities.add(entityClass);
        }
    }

    public void recreateEntityManagerFactory() {
        System.out.println("Recreating EntityManagerFactory with " + registeredEntities.size() + " entities");

        try {
            // Get the DynamicClassLoader and set it as context classloader
            ClassLoader dynamicClassLoader = registeredEntities.isEmpty() ?
                    this.getClass().getClassLoader() :
                    registeredEntities.get(0).getClassLoader();

            Thread.currentThread().setContextClassLoader(dynamicClassLoader);

            DefaultListableBeanFactory beanFactory =
                    (DefaultListableBeanFactory) applicationContext.getBeanFactory();

            // Close existing EntityManagerFactory
            if (beanFactory.containsBean("dynamicEntityManagerFactory")) {
                EntityManagerFactory existingEmf = applicationContext.getBean("dynamicEntityManagerFactory", EntityManagerFactory.class);
                if (existingEmf != null && existingEmf.isOpen()) {
                    existingEmf.close();
                }
                beanFactory.destroySingleton("dynamicEntityManagerFactory");
                if (beanFactory.containsBeanDefinition("dynamicEntityManagerFactory")) {
                    beanFactory.removeBeanDefinition("dynamicEntityManagerFactory");
                }
            }

            // Use Hibernate's programmatic configuration
            org.hibernate.cfg.Configuration configuration = new org.hibernate.cfg.Configuration();

            // Add all registered entities
            for (Class<?> entityClass : registeredEntities) {
                configuration.addAnnotatedClass(entityClass);
            }

            // Set properties from environment
            org.springframework.core.env.Environment env = applicationContext.getEnvironment();
            configuration.setProperty("hibernate.hbm2ddl.auto",
                    env.getProperty("spring.jpa.hibernate.ddl-auto", "update"));

            String dialect = env.getProperty("spring.jpa.properties.hibernate.dialect");
            if (dialect != null) {
                configuration.setProperty("hibernate.dialect", dialect);
            }

            // Get DataSource
            javax.sql.DataSource dataSource = applicationContext.getBean(javax.sql.DataSource.class);

            // Build ServiceRegistry with custom ClassLoader
            org.hibernate.boot.registry.StandardServiceRegistryBuilder registryBuilder =
                    new org.hibernate.boot.registry.StandardServiceRegistryBuilder(
                            new org.hibernate.boot.registry.BootstrapServiceRegistryBuilder()
                                    .applyClassLoader(dynamicClassLoader)
                                    .build()
                    )
                            .applySettings(configuration.getProperties())
                            .applySetting("hibernate.connection.datasource", dataSource);

            org.hibernate.service.ServiceRegistry serviceRegistry = registryBuilder.build();

            // Build SessionFactory
            org.hibernate.SessionFactory sessionFactory = configuration.buildSessionFactory(serviceRegistry);

            // Unwrap to EntityManagerFactory
            EntityManagerFactory emf = sessionFactory.unwrap(EntityManagerFactory.class);

            // Register as singleton and mark as primary
            beanFactory.registerSingleton("dynamicEntityManagerFactory", emf);

            // Mark the bean definition as primary if it exists, or create one
            if (beanFactory.containsBeanDefinition("dynamicEntityManagerFactory")) {
                beanFactory.getBeanDefinition("dynamicEntityManagerFactory").setPrimary(true);
            } else {
                // Create a bean definition for the singleton to make it primary
                org.springframework.beans.factory.support.RootBeanDefinition beanDef =
                        new org.springframework.beans.factory.support.RootBeanDefinition(EntityManagerFactory.class);
                beanDef.setPrimary(true);
                beanFactory.registerBeanDefinition("dynamicEntityManagerFactory", beanDef);
                beanFactory.registerSingleton("dynamicEntityManagerFactory", emf);
            }

            System.out.println("Dynamic EntityManagerFactory recreated with " + registeredEntities.size() + " entities");

        } catch (Exception e) {
            System.err.println("Failed to recreate dynamic EntityManagerFactory: " + e.getMessage());
            e.printStackTrace();
            throw new RuntimeException("Failed to recreate dynamic EntityManagerFactory", e);
        }
    }
    private void registerJpaRepository(Class<?> repositoryInterface, String beanName) {
        System.out.println("Registering JPA repository: " + beanName);

        ClassLoader originalClassLoader = Thread.currentThread().getContextClassLoader();

        try {
            DefaultListableBeanFactory beanFactory =
                    (DefaultListableBeanFactory) applicationContext.getBeanFactory();

            if (beanFactory.containsBeanDefinition(beanName)) {
                beanFactory.removeBeanDefinition(beanName);
            }
            if (beanFactory.containsSingleton(beanName)) {
                beanFactory.destroySingleton(beanName);
            }

            // Set the thread's context classloader to the dynamic classloader
            ClassLoader dynamicClassLoader = repositoryInterface.getClassLoader();
            Thread.currentThread().setContextClassLoader(dynamicClassLoader);

            // Create bean definition
            BeanDefinitionBuilder builder = BeanDefinitionBuilder
                    .genericBeanDefinition(JpaRepositoryFactoryBean.class);

            // Add constructor argument for repository interface
            builder.addConstructorArgValue(repositoryInterface);

            // Enable autowiring by type - this will inject the @Primary EntityManagerFactory
            builder.setAutowireMode(AbstractBeanDefinition.AUTOWIRE_BY_TYPE);

            builder.setLazyInit(false);

            AbstractBeanDefinition beanDefinition = builder.getBeanDefinition();

            // Set the bean classloader to the dynamic classloader
            beanDefinition.setBeanClassName(JpaRepositoryFactoryBean.class.getName());

            beanFactory.registerBeanDefinition(beanName, beanDefinition);

            // Set classloader before creating the bean
            beanFactory.setBeanClassLoader(dynamicClassLoader);

            // Initialize the bean with the dynamic classloader as context
            Object repository = applicationContext.getBean(beanName);

            System.out.println("Repository registered successfully: " + beanName + " - " + repository.getClass().getName());

        } catch (Exception e) {
            System.err.println("Failed to register repository: " + e.getMessage());
            e.printStackTrace();
            throw new RuntimeException("Failed to register repository: " + beanName, e);
        } finally {
            // Restore original classloader
            Thread.currentThread().setContextClassLoader(originalClassLoader);
        }
    }


    private void registerService(Class<?> serviceClass, String beanName) {
        System.out.println("Registering service: " + beanName);
        registerGenericBean(serviceClass, beanName);
    }

    private void registerController(Class<?> controllerClass, String beanName) {
        System.out.println("Registering controller: " + beanName);
        registerGenericBean(controllerClass, beanName);
    }

    private void registerGenericBean(Class<?> beanClass, String beanName) {
        System.out.println("Registering generic bean: " + beanName);

        ClassLoader originalClassLoader = Thread.currentThread().getContextClassLoader();
        ClassLoader originalBeanClassLoader = null;

        try {
            DefaultListableBeanFactory beanFactory =
                    (DefaultListableBeanFactory) applicationContext.getBeanFactory();

            if (beanFactory.containsBeanDefinition(beanName)) {
                beanFactory.removeBeanDefinition(beanName);
            }
            if (beanFactory.containsSingleton(beanName)) {
                beanFactory.destroySingleton(beanName);
            }

            // Get the classloader of the bean class (could be dynamic)
            ClassLoader beanClassLoader = beanClass.getClassLoader();

            // Only change classloaders if using a custom (dynamic) classloader
            if (beanClassLoader != null && !beanClassLoader.equals(this.getClass().getClassLoader())) {
                // Store original bean factory classloader
                originalBeanClassLoader = beanFactory.getBeanClassLoader();

                // Set context classloader
                Thread.currentThread().setContextClassLoader(beanClassLoader);

                // Set bean factory classloader for CGLIB proxy generation
                beanFactory.setBeanClassLoader(beanClassLoader);
            }

            BeanDefinitionBuilder builder = BeanDefinitionBuilder
                    .genericBeanDefinition(beanClass)
                    .setAutowireMode(AbstractBeanDefinition.AUTOWIRE_CONSTRUCTOR);

            beanFactory.registerBeanDefinition(beanName, builder.getBeanDefinition());
            applicationContext.getBean(beanName);

            System.out.println("Bean registered successfully: " + beanName);
        } catch (Exception e) {
            System.err.println("Failed to register bean: " + e.getMessage());
            e.printStackTrace();
            throw new RuntimeException("Failed to register bean: " + beanName, e);
        } finally {
            // Restore original classloaders
            Thread.currentThread().setContextClassLoader(originalClassLoader);

            if (originalBeanClassLoader != null) {
                DefaultListableBeanFactory beanFactory =
                        (DefaultListableBeanFactory) applicationContext.getBeanFactory();
                beanFactory.setBeanClassLoader(originalBeanClassLoader);
            }
        }
    }
}