package com.datamine.dialect.transform;

import java.util.List;

/**
 * The transform catalogue. The UI renders its forms from {@link #params()}; {@link Transforms} implements them.
 */
public enum TransformType {

    // ---- Text
    TRIM(
            "Trim spaces",
            "Text",
            "Remove leading and/or trailing whitespace",
            null,
            Param.select("side", "Side", "BOTH", "BOTH", "LEFT", "RIGHT")),
    UPPERCASE("UPPER CASE", "Text", "Convert text to upper case", null),
    LOWERCASE("lower case", "Text", "Convert text to lower case", null),
    CAPITALIZE("Capitalize Words", "Text", "Upper-case the first letter of every word, lower-case the rest", null),
    REPLACE(
            "Find & replace",
            "Text",
            "Replace text, optionally with a regular expression",
            null,
            Param.text("find", "Find", true, null),
            Param.text("replace", "Replace with", false, ""),
            Param.bool("regex", "Regular expression", "false")),
    SUBSTRING(
            "Substring",
            "Text",
            "Keep part of the text (positions start at 1)",
            null,
            Param.number("start", "Start position", true, "1"),
            Param.number("length", "Length", false, null)),
    TRUNCATE(
            "Truncate", "Text", "Cut text to a maximum length", null, Param.number("length", "Max length", true, null)),
    PAD(
            "Pad",
            "Text",
            "Pad text to a fixed length, e.g. 42 → 00042",
            null,
            Param.number("length", "Length", true, null),
            Param.text("padChar", "Pad character", false, "0"),
            Param.select("side", "Side", "LEFT", "LEFT", "RIGHT")),

    // ---- Null handling
    EMPTY_TO_NULL("Empty → NULL", "Null handling", "Turn empty or blank text into NULL", null),
    NULL_IF(
            "NULL if equals",
            "Null handling",
            "Turn a specific value into NULL (e.g. 'N/A')",
            null,
            Param.text("value", "Value", true, null)),
    DEFAULT_IF_NULL(
            "Default if NULL",
            "Null handling",
            "Replace NULL with a value",
            null,
            Param.text("value", "Default value", true, null)),

    // ---- Values
    CONSTANT(
            "Constant", "Values", "Write the same value in every row", null, Param.text("value", "Value", false, null)),
    MAP_VALUES(
            "Map values",
            "Values",
            "Translate codes, e.g. A → Active, I → Inactive",
            null,
            new Param("mapping", "Mapping", "mapping", true, null, null),
            Param.text("defaultValue", "Value when not mapped (empty = keep original)", false, null)),

    // ---- Privacy
    MASK(
            "Mask characters",
            "Privacy",
            "Hide all but the first/last characters, e.g. ****1234",
            null,
            Param.number("keepFirst", "Keep first", false, "0"),
            Param.number("keepLast", "Keep last", false, "4"),
            Param.text("maskChar", "Mask character", false, "*")),
    HASH(
            "Hash (SHA-256)",
            "Privacy",
            "One-way SHA-256 hash (hex), optional salt",
            "VARCHAR(64)",
            Param.text("salt", "Salt", false, null)),

    // ---- Numbers
    ROUND(
            "Round",
            "Numbers",
            "Round to a number of decimal places (half up)",
            null,
            Param.number("scale", "Decimal places", true, "2")),
    MATH(
            "Arithmetic",
            "Numbers",
            "Add, subtract, multiply or divide by a number",
            "DECIMAL",
            Param.select("operator", "Operator", "MULTIPLY", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE"),
            Param.number("operand", "Number", true, null)),
    TO_NUMBER("Text → number", "Numbers", "Parse text into a decimal number", "DECIMAL"),

    // ---- Dates
    FORMAT_DATE(
            "Format date",
            "Dates",
            "Write a date/time as text with a pattern, e.g. dd/MM/yyyy",
            "VARCHAR(64)",
            Param.text("pattern", "Pattern", true, "yyyy-MM-dd")),
    PARSE_DATE(
            "Parse date",
            "Dates",
            "Read text into a date/time with a pattern, e.g. dd/MM/yyyy",
            "TIMESTAMP",
            Param.text("pattern", "Pattern", true, "dd/MM/yyyy"),
            Param.select("outputType", "Result", "DATE", "DATE", "TIMESTAMP")),
    SHIFT_TIMEZONE(
            "Shift time zone",
            "Dates",
            "Convert timestamps from one zone to another",
            null,
            Param.text("fromZone", "From zone", true, "UTC"),
            Param.text("toZone", "To zone", true, "Asia/Kolkata")),

    // ---- Types
    TO_STRING("To text", "Types", "Convert any value to text", "VARCHAR(255)"),
    TO_BOOLEAN(
            "To boolean",
            "Types",
            "Turn flags such as Y/N or 1/0 into true/false",
            "BOOLEAN",
            Param.text("trueValues", "Values meaning true (comma separated)", false, "Y,YES,TRUE,T,1,ON"));

    /** A parameter of a transform as the UI should render it. {@code kind}: text, number, boolean, select, mapping. */
    public record Param(
            String name, String label, String kind, boolean required, String defaultValue, List<String> options) {

        static Param text(String name, String label, boolean required, String defaultValue) {
            return new Param(name, label, "text", required, defaultValue, null);
        }

        static Param number(String name, String label, boolean required, String defaultValue) {
            return new Param(name, label, "number", required, defaultValue, null);
        }

        static Param bool(String name, String label, String defaultValue) {
            return new Param(name, label, "boolean", false, defaultValue, null);
        }

        static Param select(String name, String label, String defaultValue, String... options) {
            return new Param(name, label, "select", false, defaultValue, List.of(options));
        }
    }

    private final String label;
    private final String category;
    private final String description;
    private final String outputType;
    private final List<Param> params;

    TransformType(String label, String category, String description, String outputType, Param... params) {
        this.label = label;
        this.category = category;
        this.description = description;
        this.outputType = outputType;
        this.params = List.of(params);
    }

    public String label() {
        return label;
    }

    public String category() {
        return category;
    }

    public String description() {
        return description;
    }
    /** Portable type the transform produces, null when it keeps the column type. */
    public String outputType() {
        return outputType;
    }

    public List<Param> params() {
        return params;
    }

    public static TransformType parse(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Transform type is missing");
        try {
            return valueOf(name.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown transform '" + name + "'");
        }
    }
}
