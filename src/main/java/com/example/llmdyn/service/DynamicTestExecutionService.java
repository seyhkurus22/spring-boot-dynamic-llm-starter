package com.example.llmdyn.service;

import com.example.llmdyn.runtime.DynamicCodeExecutor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Service;

import java.lang.reflect.Method;
import java.util.Objects;

@Service
public class DynamicTestExecutionService {

    private final DynamicCodeExecutor dynamicCodeExecutor;
    private final ConfigurableApplicationContext applicationContext;

    public DynamicTestExecutionService(DynamicCodeExecutor dynamicCodeExecutor,
                                       ConfigurableApplicationContext applicationContext) {
        this.dynamicCodeExecutor = dynamicCodeExecutor;
        this.applicationContext = applicationContext;
    }

    public TestResult executeTest(String fullClassName, String methodName, Object[] args, Object expectedResult) {
        ClassLoader originalClassLoader = Thread.currentThread().getContextClassLoader();

        try {
            ClassLoader dynamicClassLoader = dynamicCodeExecutor.getDynamicClassLoader();
            Class<?> clazz = Class.forName(fullClassName, true, dynamicClassLoader);

            Thread.currentThread().setContextClassLoader(dynamicClassLoader);

            Object instance;
            try {
                String beanName = getBeanName(fullClassName);
                instance = applicationContext.getBean(beanName);
            } catch (Exception e) {
                System.out.println("Failed to get bean from context, creating manually: " + e.getMessage());

                instance = clazz.getDeclaredConstructor().newInstance();

                DefaultListableBeanFactory beanFactory =
                        (DefaultListableBeanFactory) applicationContext.getBeanFactory();
                beanFactory.autowireBean(instance);
            }

            Method method = findMethod(clazz, methodName, args);
            Object actualResult = method.invoke(instance, args);

            boolean success = Objects.equals(expectedResult, actualResult);

            return new TestResult(success, actualResult, expectedResult, null);

        } catch (Exception e) {
            System.err.println("Test execution failed: " + e.getMessage());
            e.printStackTrace();
            return new TestResult(false, null, expectedResult, e.getMessage());
        } finally {
            Thread.currentThread().setContextClassLoader(originalClassLoader);
        }
    }

    private String getBeanName(String fullClassName) {
        String simpleName = fullClassName.substring(fullClassName.lastIndexOf('.') + 1);
        return Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
    }

    private Method findMethod(Class<?> clazz, String methodName, Object[] args) throws NoSuchMethodException {
        Class<?>[] argTypes = getParameterTypes(args);
        int paramCount = argTypes.length;

        // Try exact match first
        try {
            return clazz.getMethod(methodName, argTypes);
        } catch (NoSuchMethodException e) {
            // Find compatible method considering primitive/wrapper conversions
            for (Method method : clazz.getMethods()) {
                if (!method.getName().equals(methodName) || method.getParameterCount() != paramCount) {
                    continue;
                }

                Class<?>[] paramTypes = method.getParameterTypes();
                if (areParametersCompatible(paramTypes, argTypes)) {
                    return method;
                }
            }
            throw new NoSuchMethodException("No compatible method found: " + methodName);
        }
    }

    private boolean areParametersCompatible(Class<?>[] paramTypes, Class<?>[] argTypes) {
        if (paramTypes.length != argTypes.length) {
            return false;
        }

        for (int i = 0; i < paramTypes.length; i++) {
            if (!isCompatible(paramTypes[i], argTypes[i])) {
                return false;
            }
        }
        return true;
    }

    private boolean isCompatible(Class<?> paramType, Class<?> argType) {
        if (paramType.equals(argType)) {
            return true;
        }

        // Handle primitive/wrapper conversions
        if (paramType.isPrimitive()) {
            return getPrimitiveWrapper(paramType).equals(argType);
        }
        if (argType.isPrimitive()) {
            return getPrimitiveWrapper(argType).equals(paramType);
        }

        // Handle inheritance
        return paramType.isAssignableFrom(argType);
    }

    private Class<?> getPrimitiveWrapper(Class<?> primitiveType) {
        if (primitiveType == int.class) return Integer.class;
        if (primitiveType == long.class) return Long.class;
        if (primitiveType == double.class) return Double.class;
        if (primitiveType == float.class) return Float.class;
        if (primitiveType == boolean.class) return Boolean.class;
        if (primitiveType == byte.class) return Byte.class;
        if (primitiveType == short.class) return Short.class;
        if (primitiveType == char.class) return Character.class;
        return primitiveType;
    }

    private Class<?>[] getParameterTypes(Object[] args) {
        if (args == null || args.length == 0) {
            return new Class<?>[0];
        }

        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            if (args[i] == null) {
                types[i] = Object.class;
            } else {
                types[i] = args[i].getClass();
            }
        }
        return types;
    }

    public static class TestResult {
        private final boolean success;
        private final Object actualResult;
        private final Object expectedResult;
        private final String error;

        public TestResult(boolean success, Object actualResult, Object expectedResult, String error) {
            this.success = success;
            this.actualResult = actualResult;
            this.expectedResult = expectedResult;
            this.error = error;
        }

        public boolean isSuccess() {
            return success;
        }

        public Object getActualResult() {
            return actualResult;
        }

        public Object getExpectedResult() {
            return expectedResult;
        }

        public String getError() {
            return error;
        }
    }
}