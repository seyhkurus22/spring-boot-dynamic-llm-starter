package com.example.llmdyn.model;

public class FailureDetail {
    private final FailureLevel level;
    private final String stage;
    private final String message;
    private final String exceptionType;

    public FailureDetail(FailureLevel level, String stage, String message, String exceptionType) {
        this.level = level;
        this.stage = stage;
        this.message = message;
        this.exceptionType = exceptionType;
    }

    public FailureLevel getLevel() {
        return level;
    }

    public String getCategory() {
        return level.getLabel();
    }

    public String getStage() {
        return stage;
    }

    public String getMessage() {
        return message;
    }

    public String getExceptionType() {
        return exceptionType;
    }
}

