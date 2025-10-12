
package com.example.llmdyn.runtime;

import org.springframework.beans.factory.support.*;
import org.springframework.context.support.GenericApplicationContext;

public class BeanRegistrar {
    private final GenericApplicationContext context;

    public BeanRegistrar(GenericApplicationContext context) {
        this.context = context;
    }

    public void registerBean(Class<?> beanClass) {
        BeanDefinitionRegistry reg = (BeanDefinitionRegistry) context.getBeanFactory();
        GenericBeanDefinition def = new GenericBeanDefinition();
        def.setBeanClass(beanClass);
        def.setScope("singleton");
        reg.registerBeanDefinition(beanClass.getName(), def);
    }
}
