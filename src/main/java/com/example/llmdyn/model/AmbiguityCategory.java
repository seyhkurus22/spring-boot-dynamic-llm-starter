package com.example.llmdyn.model;

public enum AmbiguityCategory {
    FORMULA_SUBSTITUTION(1, "Formula substitution"),
    CONVENTION_AMBIGUITY(2, "Convention ambiguity"),
    AGGREGATION_OPERATOR(3, "Aggregation-operator misselection"),
    SCALE_UNIT_OMISSION(4, "Scale/unit omission"),
    EDGE_CASE_DEFAULT(5, "Edge-case default assumption"),
    CONTRADICTORY_SPEC(6, "Contradictory/adversarial specification");

    private final int number;
    private final String label;

    AmbiguityCategory(int number, String label) {
        this.number = number;
        this.label = label;
    }

    public int getNumber() {
        return number;
    }

    public String getLabel() {
        return label;
    }

    /** Accepts the category number (1-6) or its enum name; returns null for anything else. */
    public static AmbiguityCategory from(int number) {
        for (AmbiguityCategory c : values()) {
            if (c.number == number) {
                return c;
            }
        }
        return null;
    }

    public static AmbiguityCategory from(String name) {
        if (name == null) {
            return null;
        }
        try {
            return valueOf(name.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
