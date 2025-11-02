package com.example.llmdyn.service;

import com.example.llmdyn.runtime.DynamicCodeExecutor;
import org.springframework.stereotype.Service;

@Service
public class DynamicTestExecutionService {

    private final DynamicCodeExecutor dynamicCodeExecutor;

    public DynamicTestExecutionService(DynamicCodeExecutor dynamicCodeExecutor) {
        this.dynamicCodeExecutor = dynamicCodeExecutor;
    }

    public TestResult executeTest(String fullClassName, String methodName, Object[] args, Object expectedResult) throws Exception {
        Object actualResult = dynamicCodeExecutor.executeMethod(fullClassName, methodName, args);
        boolean success = expectedResult != null && expectedResult.equals(actualResult);

        return new TestResult(success, actualResult, expectedResult);
    }

    public static class TestResult {
        private final boolean success;
        private final Object actualResult;
        private final Object expectedResult;

        public TestResult(boolean success, Object actualResult, Object expectedResult) {
            this.success = success;
            this.actualResult = actualResult;
            this.expectedResult = expectedResult;
        }

        public boolean isSuccess() { return success; }
        public Object getActualResult() { return actualResult; }
        public Object getExpectedResult() { return expectedResult; }
    }
}