package io.th0rgal.oraxen.utils;

public final class TextParts {
    private TextParts() {}

    public static String before(String text, String separator) {
        if (text == null) return null;
        int index = text.indexOf(separator);
        return index < 0 ? text : text.substring(0, index);
    }

    public static String beforeLast(String text, String separator) {
        if (text == null) return null;
        int index = text.lastIndexOf(separator);
        return index < 0 ? text : text.substring(0, index);
    }

    public static String after(String text, String separator) {
        if (text == null) return null;
        int index = text.indexOf(separator);
        return index < 0 ? "" : text.substring(index + separator.length());
    }

    public static String afterLast(String text, String separator) {
        if (text == null) return null;
        int index = text.lastIndexOf(separator);
        return index < 0 ? "" : text.substring(index + separator.length());
    }

    public static String between(String text, String opening, String closing) {
        if (text == null) return null;
        int start = text.indexOf(opening);
        if (start < 0) return null;
        start += opening.length();
        int end = text.indexOf(closing, start);
        return end < 0 ? null : text.substring(start, end);
    }
}
