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

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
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
            recreateEntityManagerFactory(clazz);
            registeredClasses.add(clazz);
        } else if (JpaRepository.class.isAssignableFrom(clazz)) {
            System.out.println("Registering repository: " + clazz.getName());

            // Extract entity class from repository
            Class<?> entityClass = extractEntityClass(clazz);

            // Ensure entity is registered first
            if (entityClass != null && entityClass.isAnnotationPresent(Entity.class)) {
                if (!registeredEntities.contains(entityClass)) {
                    recreateEntityManagerFactory(entityClass);
                }
            }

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

    private Class<?> extractEntityClass(Class<?> repositoryClass) {
        for (Type genericInterface : repositoryClass.getGenericInterfaces()) {
            if (genericInterface instanceof ParameterizedType) {
                ParameterizedType parameterizedType = (ParameterizedType) genericInterface;
                Type[] typeArguments = parameterizedType.getActualTypeArguments();
                if (typeArguments.length > 0 && typeArguments[0] instanceof Class) {
                    return (Class<?>) typeArguments[0];
                }
            }
        }
        return null;
    }

    private void registerJpaRepository(Class<?> repositoryInterface, String beanName) {
        System.out.println("Registering JPA repository: " + beanName);

        try {
            DefaultListableBeanFactory beanFactory =
                    (DefaultListableBeanFactory) applicationContext.getBeanFactory();

            // Remove existing bean if it exists
            if (beanFactory.containsBeanDefinition(beanName)) {
                beanFactory.removeBeanDefinition(beanName);
            }
            if (beanFactory.containsSingleton(beanName)) {
                beanFactory.destroySingleton(beanName);
            }

            BeanDefinitionBuilder builder = BeanDefinitionBuilder
                    .genericBeanDefinition(JpaRepositoryFactoryBean.class)
                    .addConstructorArgValue(repositoryInterface)
                    .addPropertyReference("entityManagerFactory", "dynamicEntityManagerFactory")
                    .setAutowireMode(AbstractBeanDefinition.AUTOWIRE_BY_TYPE);

            beanFactory.registerBeanDefinition(beanName, builder.getBeanDefinition());
            applicationContext.getBean(beanName);

            System.out.println("Repository registered successfully: " + beanName);
        } catch (Exception e) {
            System.err.println("Failed to register repository: " + e.getMessage());
            e.printStackTrace();
            throw new RuntimeException("Failed to register repository: " + beanName, e);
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

        try {
            DefaultListableBeanFactory beanFactory =
                    (DefaultListableBeanFactory) applicationContext.getBeanFactory();

            // Remove existing bean if it exists
            if (beanFactory.containsBeanDefinition(beanName)) {
                beanFactory.removeBeanDefinition(beanName);
            }
            if (beanFactory.containsSingleton(beanName)) {
                beanFactory.destroySingleton(beanName);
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
        }
    }

    private void recreateEntityManagerFactory(Class<?> entityClass) {
        System.out.println("Adding entity to dynamic EntityManagerFactory: " + entityClass.getName());

        try {
            DefaultListableBeanFactory beanFactory =
                    (DefaultListableBeanFactory) applicationContext.getBeanFactory();

            // Add to tracked entities if not already present
            if (!registeredEntities.contains(entityClass)) {
                registeredEntities.add(entityClass);
            }

            // Close existing EntityManagerFactory
            if (beanFactory.containsBean("dynamicEntityManagerFactory")) {
                EntityManagerFactory existingEmf = applicationContext.getBean("dynamicEntityManagerFactory", EntityManagerFactory.class);
                if (existingEmf != null) {
                    existingEmf.close();
                }

                // Destroy and remove the old bean
                beanFactory.destroySingleton("dynamicEntityManagerFactory");
                beanFactory.removeBeanDefinition("dynamicEntityManagerFactory");
            }

            // Create new EntityManagerFactory with all entities
            LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();

            emf.setDataSource(applicationContext.getBean(javax.sql.DataSource.class));
            emf.setJpaVendorAdapter(applicationContext.getBean(org.springframework.orm.jpa.JpaVendorAdapter.class));
            emf.setPersistenceUnitName("dynamic");
            emf.setPackagesToScan();

            // Convert entity classes to class names
            String[] entityClassNames = registeredEntities.stream()
                    .map(Class::getName)
                    .toArray(String[]::new);

            org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes managedTypes =
                    org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes.of(entityClassNames);
            emf.setManagedTypes(managedTypes);

            // Read JPA properties from environment
            org.springframework.core.env.Environment env = applicationContext.getEnvironment();
            java.util.Map<String, Object> properties = new java.util.HashMap<>();
            properties.put("hibernate.hbm2ddl.auto", env.getProperty("spring.jpa.hibernate.ddl-auto", "update"));

            String dialect = env.getProperty("spring.jpa.properties.hibernate.dialect");
            if (dialect != null) {
                properties.put("hibernate.dialect", dialect);
            }

            emf.setJpaPropertyMap(properties);

            // Important: call afterPropertiesSet to initialize the factory
            emf.afterPropertiesSet();

            // Register as singleton
            beanFactory.registerSingleton("dynamicEntityManagerFactory", emf.getObject());

            System.out.println("Dynamic EntityManagerFactory recreated with " + registeredEntities.size() + " entities");

        } catch (Exception e) {
            System.err.println("Failed to recreate dynamic EntityManagerFactory: " + e.getMessage());
            e.printStackTrace();
            throw new RuntimeException("Failed to recreate dynamic EntityManagerFactory", e);
        }
    }
}