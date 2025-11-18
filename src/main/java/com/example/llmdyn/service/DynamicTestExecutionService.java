package com.example.llmdyn.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;

import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class DynamicTestExecutionService {

    private final ApplicationContext applicationContext;

    public DynamicTestExecutionService(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    public TestResult executeTest(String beanName, String methodName, Object[] args, Object expectedResult) throws Exception {
        System.out.println("Looking for bean: " + beanName);
        Object bean = applicationContext.getBean(beanName);
        System.out.println("Found bean: " + bean.getClass().getName());

        Class<?> clazz = bean.getClass();
        Method method = findMethod(clazz, methodName, args);
        Object[] convertedArgs = convertArguments(method.getParameterTypes(), args);
        Object actualResult = method.invoke(bean, convertedArgs);

        boolean success = compareResults(actualResult, expectedResult);        return new TestResult(actualResult, expectedResult, success);
    }

    private boolean compareResults(Object actual, Object expected) {
        if (expected == null) {
            return actual == null;
        }
        if (actual == null) {
            return false;
        }

        // Convert to Maps for flexible comparison
        ObjectMapper mapper = new ObjectMapper();
        Map<String, Object> actualMap = mapper.convertValue(actual, Map.class);
        Map<String, Object> expectedMap = mapper.convertValue(expected, Map.class);

        // Check if all expected keys exist in actual and match
        for (Map.Entry<String, Object> entry : expectedMap.entrySet()) {
            if (!actualMap.containsKey(entry.getKey())) {
                return false;
            }
            Object actualValue = actualMap.get(entry.getKey());
            Object expectedValue = entry.getValue();

            if (!Objects.equals(actualValue, expectedValue)) {
                return false;
            }
        }

        return true;
    }

    private boolean compareLists(List<?> expected, List<?> actual) {
        if (expected.size() != actual.size()) {
            return false;
        }

        for (int i = 0; i < expected.size(); i++) {
            Object expectedItem = expected.get(i);
            Object actualItem = actual.get(i);

            if (expectedItem instanceof Map && actualItem != null && !(actualItem instanceof Map)) {
                if (!compareMapToObject((Map<?, ?>) expectedItem, actualItem)) {
                    return false;
                }
            } else if (!Objects.equals(expectedItem, actualItem)) {
                return false;
            }
        }
        return true;
    }

    private boolean compareMapToObject(Map<?, ?> expected, Object actual) {
        for (Map.Entry<?, ?> entry : expected.entrySet()) {
            String fieldName = entry.getKey().toString();
            Object expectedValue = entry.getValue();

            try {
                java.lang.reflect.Field field = actual.getClass().getDeclaredField(fieldName);
                field.setAccessible(true);
                Object actualValue = field.get(actual);

                if (expectedValue instanceof Map && actualValue != null) {
                    if (!compareMapToObject((Map<?, ?>) expectedValue, actualValue)) {
                        return false;
                    }
                } else if (expectedValue instanceof Number && actualValue instanceof Number) {
                    if (!compareNumbers((Number) expectedValue, (Number) actualValue)) {
                        return false;
                    }
                } else if (!Objects.equals(expectedValue, actualValue)) {
                    return false;
                }
            } catch (NoSuchFieldException e) {
                System.err.println("Field not found for comparison: " + fieldName);
                return false;
            } catch (IllegalAccessException e) {
                System.err.println("Cannot access field: " + fieldName);
                return false;
            }
        }
        return true;
    }

    private boolean compareNumbers(Number expected, Number actual) {
        if (expected instanceof java.math.BigDecimal || actual instanceof java.math.BigDecimal) {
            java.math.BigDecimal exp = expected instanceof java.math.BigDecimal
                    ? (java.math.BigDecimal) expected
                    : new java.math.BigDecimal(expected.toString());
            java.math.BigDecimal act = actual instanceof java.math.BigDecimal
                    ? (java.math.BigDecimal) actual
                    : new java.math.BigDecimal(actual.toString());
            return exp.compareTo(act) == 0;
        }

        double exp = expected.doubleValue();
        double act = actual.doubleValue();
        return Math.abs(exp - act) < 0.0001;
    }

    private Method findMethod(Class<?> clazz, String methodName, Object[] args) throws NoSuchMethodException {
        int paramCount = args == null ? 0 : args.length;

        Method[] candidates = Arrays.stream(clazz.getMethods())
                .filter(m -> m.getName().equals(methodName))
                .toArray(Method[]::new);

        if (candidates.length == 0) {
            throw new NoSuchMethodException("No method found with name: " + methodName);
        }

        System.out.println("Found " + candidates.length + " method(s) named " + methodName + ":");
        for (Method m : candidates) {
            System.out.println("  - " + m.getName() + "(" +
                    Arrays.stream(m.getParameterTypes())
                            .map(Class::getSimpleName)
                            .collect(Collectors.joining(", ")) + ")");
        }

        for (Method method : candidates) {
            Class<?>[] paramTypes = method.getParameterTypes();

            if (paramTypes.length != paramCount) {
                continue;
            }

            if (paramCount == 0) {
                return method;
            }

            if (areParametersCompatible(paramTypes, args)) {
                System.out.println("Selected method: " + method);
                return method;
            }
        }

        throw new NoSuchMethodException("No compatible method found: " + methodName +
                " with " + paramCount + " parameter(s). Provided args: " + Arrays.toString(args));
    }

    private boolean areParametersCompatible(Class<?>[] paramTypes, Object[] args) {
        if (paramTypes.length != args.length) {
            return false;
        }

        for (int i = 0; i < paramTypes.length; i++) {
            if (args[i] == null) {
                if (paramTypes[i].isPrimitive()) {
                    return false;
                }
                continue;
            }

            Class<?> argType = args[i].getClass();

            // Allow Maps to match any non-primitive object type (for object conversion)
            if (argType == LinkedHashMap.class || argType == HashMap.class) {
                if (!paramTypes[i].isPrimitive() && !isWrapperType(paramTypes[i])) {
                    continue;
                }
            }

            // Allow numeric conversions (Integer -> Long, Double -> BigDecimal, etc.)
            if (isNumericConversionPossible(paramTypes[i], argType)) {
                continue;
            }

            if (!isCompatible(paramTypes[i], argType)) {
                return false;
            }
        }
        return true;
    }

    private boolean isNumericConversionPossible(Class<?> targetType, Class<?> sourceType) {
        // Check if source is a numeric type
        if (!Number.class.isAssignableFrom(sourceType) && !isNumericPrimitive(sourceType)) {
            return false;
        }

        // Check if target is a numeric type
        if (!Number.class.isAssignableFrom(targetType) &&
                !isNumericPrimitive(targetType) &&
                targetType != java.math.BigDecimal.class) {
            return false;
        }

        // Allow any numeric type to convert to any other numeric type
        return true;
    }

    private boolean isNumericPrimitive(Class<?> type) {
        return type == int.class || type == long.class ||
                type == double.class || type == float.class ||
                type == short.class || type == byte.class;
    }

    private boolean isWrapperType(Class<?> clazz) {
        return clazz == Integer.class || clazz == Long.class ||
                clazz == Double.class || clazz == Float.class ||
                clazz == Boolean.class || clazz == Byte.class ||
                clazz == Short.class || clazz == Character.class ||
                clazz == String.class;
    }

    private boolean isCompatible(Class<?> paramType, Class<?> argType) {
        if (paramType.equals(argType)) {
            return true;
        }

        if (paramType.isPrimitive()) {
            return getPrimitiveWrapper(paramType).equals(argType);
        }
        if (argType.isPrimitive()) {
            return getPrimitiveWrapper(argType).equals(paramType);
        }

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

    private Object[] convertArguments(Class<?>[] paramTypes, Object[] args) {
        if (args == null || args.length == 0) {
            return args;
        }

        Object[] converted = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Map && !paramTypes[i].isAssignableFrom(Map.class)) {
                converted[i] = convertMapToObject((Map<?, ?>) args[i], paramTypes[i]);
            } else {
                // Apply convertValue to ALL arguments, not just Maps
                converted[i] = convertValue(args[i], paramTypes[i]);
            }
        }
        return converted;
    }

    private Object convertMapToObject(Map<?, ?> map, Class<?> targetType) {
        try {
            Object instance = targetType.getDeclaredConstructor().newInstance();

            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String fieldName = entry.getKey().toString();
                Object value = entry.getValue();

                try {
                    java.lang.reflect.Field field = targetType.getDeclaredField(fieldName);
                    field.setAccessible(true);

                    Object convertedValue = convertValue(value, field.getType());
                    field.set(instance, convertedValue);
                } catch (NoSuchFieldException e) {
                    String setterName = "set" + Character.toUpperCase(fieldName.charAt(0)) +
                            fieldName.substring(1);
                    try {
                        Method setter = findSetterMethod(targetType, setterName, value);
                        Object convertedValue = convertValue(value, setter.getParameterTypes()[0]);
                        setter.invoke(instance, convertedValue);
                    } catch (Exception ignored) {
                        System.out.println("Could not set field: " + fieldName);
                    }
                }
            }
            return instance;
        } catch (Exception e) {
            System.err.println("Failed to convert map to " + targetType.getName() + ": " + e.getMessage());
            return map;
        }
    }

    private Method findSetterMethod(Class<?> clazz, String setterName, Object value) throws NoSuchMethodException {
        for (Method method : clazz.getMethods()) {
            if (method.getName().equals(setterName) && method.getParameterCount() == 1) {
                return method;
            }
        }
        throw new NoSuchMethodException("Setter not found: " + setterName);
    }

    private Object convertValue(Object value, Class<?> targetType) {
        if (value == null || targetType.isInstance(value)) {
            return value;
        }

        // Auto-convert Integer to Long (common YAML parsing issue)
        if ((targetType == Long.class || targetType == long.class) && value instanceof Integer) {
            return ((Integer) value).longValue();
        }

        if (targetType == Long.class || targetType == long.class) {
            return ((Number) value).longValue();
        }
        if (targetType == Integer.class || targetType == int.class) {
            return ((Number) value).intValue();
        }
        if (targetType == Double.class || targetType == double.class) {
            return ((Number) value).doubleValue();
        }
        if (targetType == Float.class || targetType == float.class) {
            return ((Number) value).floatValue();
        }

        if (targetType == java.math.BigDecimal.class) {
            if (value instanceof Number) {
                return new java.math.BigDecimal(value.toString());
            }
            if (value instanceof String) {
                return new java.math.BigDecimal((String) value);
            }
        }

        if (targetType == LocalDate.class && value instanceof String) {
            return LocalDate.parse((String) value);
        }

        return value;
    }

    public static class TestResult {
        private final Object actualResult;
        private final Object expectedResult;
        private final boolean success;

        public TestResult(Object actualResult, Object expectedResult, boolean success) {
            this.actualResult = actualResult;
            this.expectedResult = expectedResult;
            this.success = success;
        }

        public Object getActualResult() {
            return actualResult;
        }

        public Object getExpectedResult() {
            return expectedResult;
        }

        public boolean isSuccess() {
            return success;
        }
    }
}