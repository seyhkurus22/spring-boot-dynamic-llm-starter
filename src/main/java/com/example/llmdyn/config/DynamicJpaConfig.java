package com.example.llmdyn.config;

import com.example.llmdyn.runtime.DelegatingEntityManagerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@Configuration
@EnableJpaRepositories(
        basePackages = "com.example.llmdyn.dynamic",
        entityManagerFactoryRef = "dynamicEntityManagerFactory",
        transactionManagerRef = "transactionManager"
)
public class DynamicJpaConfig {

    // Permanent-identity bean: BeanRegistrar.recreateEntityManagerFactory() swaps what this
    // delegates to (a freshly-built raw Hibernate SessionFactory) once per YAML test-case
    // file, but never replaces the bean itself. See DelegatingEntityManagerFactory's javadoc
    // for why replacing the bean identity instead would silently break — Spring's
    // @Transactional name-based lookup and repositories' @PersistenceContext injection both
    // capture a reference once and keep it for the life of the application.
    @Bean(name = "dynamicEntityManagerFactory")
    @Primary
    public DelegatingEntityManagerFactory dynamicEntityManagerFactory() {
        return new DelegatingEntityManagerFactory();
    }
}
