package com.example.llmdyn.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;

import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class DynamicTestExecutionService {

    private final ApplicationContext applicationContext;
    private final ObjectMapper objectMapper;

    public DynamicTestExecutionService(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
        this.objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public TestResult executeTest(String beanName, String methodName, Object[] args, Object expectedResult) throws Exception {
        System.out.println("Looking for bean: " + beanName);
        Object bean = applicationContext.getBean(beanName);
        System.out.println("Found bean: " + bean.getClass().getName());

        Class<?> clazz = bean.getClass();
        Method method = findMethod(clazz, methodName, args);
        Object[] convertedArgs = convertArguments(method.getParameterTypes(), args);
        Object actualResult = method.invoke(bean, convertedArgs);

        // Unwrap Optional if present (CRITICAL for JPA methods like findById)
        if (actualResult instanceof Optional) {
            Optional<?> opt = (Optional<?>) actualResult;
            actualResult = opt.orElse(null);
        }

        boolean success = compareResults(actualResult, expectedResult);
        return new TestResult(actualResult, expectedResult, success);
    }

    private boolean compareResults(Object actual, Object expected) {
        if (expected == null) {
            return actual == null;
        }
        if (actual == null) {
            return false;
        }

        // Handle primitives and wrapper types FIRST (before Map conversion)
        if (isPrimitive(actual) && isPrimitive(expected)) {
            return comparePrimitives(actual, expected);
        }

        // Handle List comparison
        if (expected instanceof List && actual instanceof List) {
            return compareLists((List<?>) expected, (List<?>) actual);
        }

        // Convert both to maps for consistent comparison (only for complex objects)
        Map<String, Object> actualMap = objectMapper.convertValue(actual, Map.class);
        Map<String, Object> expectedMap = objectMapper.convertValue(expected, Map.class);

        System.out.println("=== Comparing Results ===");
        System.out.println("Expected Map: " + expectedMap);
        System.out.println("Actual Map: " + actualMap);

        return compareMapFields(expectedMap, actualMap);
    }

    private boolean isPrimitive(Object obj) {
        return obj instanceof String ||
                obj instanceof Number ||
                obj instanceof Boolean ||
                obj instanceof Character;
    }

    private boolean comparePrimitives(Object actual, Object expected) {
        // Handle numeric comparisons
        if (actual instanceof Number && expected instanceof Number) {
            return compareNumbers((Number) expected, (Number) actual);
        }

        // Handle string comparisons
        if (actual instanceof String || expected instanceof String) {
            return String.valueOf(actual).equals(String.valueOf(expected));
        }

        return actual.equals(expected);
    }

    private boolean compareLists(List<?> expected, List<?> actual) {
        if (expected.size() != actual.size()) {
            System.out.println("List size mismatch: expected=" + expected.size() + ", actual=" + actual.size());
            return false;
        }

        for (int i = 0; i < expected.size(); i++) {
            Object expectedItem = expected.get(i);
            Object actualItem = actual.get(i);

            // Convert both to maps for comparison
            if (expectedItem instanceof Map) {
                Map<String, Object> expectedMap = (Map<String, Object>) expectedItem;
                Map<String, Object> actualMap = objectMapper.convertValue(actualItem, Map.class);

                if (!compareMapFields(expectedMap, actualMap)) {
                    System.out.println("List item " + i + " comparison failed");
                    return false;
                }
            } else if (!Objects.equals(expectedItem, actualItem)) {
                System.out.println("List item " + i + " direct comparison failed");
                return false;
            }
        }
        return true;
    }

    private boolean compareMapFields(Map<String, Object> expected, Map<String, Object> actual) {
        System.out.println("Comparing map fields:");
        System.out.println("  Expected keys: " + expected.keySet());
        System.out.println("  Actual keys: " + actual.keySet());

        for (Map.Entry<String, Object> entry : expected.entrySet()) {
            String key = entry.getKey();

            if (!actual.containsKey(key)) {
                System.out.println("  ❌ Missing key in actual: " + key);
                return false;
            }

            Object actualValue = actual.get(key);
            Object expectedValue = entry.getValue();

            System.out.println("  Comparing key '" + key + "':");
            System.out.println("    Expected: " + expectedValue + " (type: " +
                    (expectedValue != null ? expectedValue.getClass().getSimpleName() : "null") + ")");
            System.out.println("    Actual: " + actualValue + " (type: " +
                    (actualValue != null ? actualValue.getClass().getSimpleName() : "null") + ")");

            // Handle numeric comparisons
            if (isNumeric(actualValue) && isNumeric(expectedValue)) {
                boolean match = compareNumbers((Number) expectedValue, (Number) actualValue);
                System.out.println("    Number comparison: " + (match ? "✓ PASS" : "❌ FAIL"));
                if (!match) {
                    return false;
                }
            }
            // Handle nested maps
            else if (expectedValue instanceof Map && actualValue instanceof Map) {
                if (!compareMapFields((Map<String, Object>) expectedValue, (Map<String, Object>) actualValue)) {
                    System.out.println("    ❌ Nested map comparison failed");
                    return false;
                }
            }
            // Direct comparison
            else {
                boolean match = Objects.equals(actualValue, expectedValue);
                System.out.println("    Direct comparison: " + (match ? "✓ PASS" : "❌ FAIL"));
                if (!match) {
                    return false;
                }
            }
        }

        System.out.println("  ✓ All fields matched");
        return true;
    }

    private boolean isNumeric(Object value) {
        return value instanceof Number;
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

            if (argType == LinkedHashMap.class || argType == HashMap.class) {
                if (!paramTypes[i].isPrimitive() && !isWrapperType(paramTypes[i])) {
                    continue;
                }
            }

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
        if (!Number.class.isAssignableFrom(sourceType) && !isNumericPrimitive(sourceType)) {
            return false;
        }

        if (!Number.class.isAssignableFrom(targetType) &&
                !isNumericPrimitive(targetType) &&
                targetType != java.math.BigDecimal.class) {
            return false;
        }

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