package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Half-open interval over major and minor formats. Only metadata uses inclusive upper bounds. */
record PackFormatRange(long start, long end) {
    static final long MINOR_SCALE = 1L << 31;

    static PackFormatRange majors(int first, int last) {
        return new PackFormatRange(first * MINOR_SCALE, (last + 1L) * MINOR_SCALE);
    }

    private static PackFormatRange inclusive(long first, long last) {
        return first <= last ? new PackFormatRange(first, last + 1) : null;
    }

    boolean contains(long format) {
        return start <= format && format < end;
    }

    PackFormatRange intersection(JsonObject declaration) {
        PackFormatRange other = parse(declaration);
        if (other == null || other.start >= end || other.end <= start) return null;
        return new PackFormatRange(Math.max(start, other.start), Math.min(end, other.end));
    }

    private static long format(JsonElement value, boolean upper) {
        if (value.isJsonArray()) {
            JsonArray pair = value.getAsJsonArray();
            if (pair.isEmpty() || pair.size() > 2) throw new IllegalArgumentException("Invalid format pair");
            long major = pair.get(0).getAsLong();
            long minor = pair.size() > 1 ? pair.get(1).getAsLong() : upper ? MINOR_SCALE - 1 : 0;
            if (major < 0 || major > Integer.MAX_VALUE || minor < 0 || minor >= MINOR_SCALE)
                throw new IllegalArgumentException("Format is outside the supported integer range");
            return major * MINOR_SCALE + minor;
        }
        long major = value.getAsLong();
        if (major < 0 || major > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid major format");
        return major * MINOR_SCALE + (upper ? MINOR_SCALE - 1 : 0);
    }

    static PackFormatRange parse(JsonObject declaration) {
        try {
            if (declaration.has("min_format") && declaration.has("max_format"))
                return inclusive(format(declaration.get("min_format"), false), format(declaration.get("max_format"), true));
            JsonElement formats = declaration.get("formats");
            if (formats == null) return null;
            if (formats.isJsonObject()) {
                JsonObject range = formats.getAsJsonObject();
                return inclusive(format(range.get("min_inclusive"), false), format(range.get("max_inclusive"), true));
            }
            if (formats.isJsonArray()) {
                JsonArray range = formats.getAsJsonArray();
                return inclusive(format(range.get(0), false), format(range.get(1), true));
            }
            long value = format(formats, false);
            return new PackFormatRange(value, value + MINOR_SCALE);
        } catch (RuntimeException exception) { return null; }
    }

    private static JsonElement formatValue(long value, boolean upper) {
        if (value % MINOR_SCALE == (upper ? MINOR_SCALE - 1 : 0)) return new JsonPrimitive(value / MINOR_SCALE);
        JsonArray pair = new JsonArray();
        pair.add(value / MINOR_SCALE);
        pair.add(value % MINOR_SCALE);
        return pair;
    }

    void writeTo(JsonObject declaration) {
        long min = start;
        long max = end - 1;
        declaration.remove("formats");
        declaration.add("min_format", formatValue(min, false));
        declaration.add("max_format", formatValue(max, true));
        if (min / MINOR_SCALE < 65) {
            JsonObject legacy = new JsonObject();
            legacy.addProperty("min_inclusive", min / MINOR_SCALE);
            legacy.addProperty("max_inclusive", max / MINOR_SCALE);
            declaration.add("formats", legacy);
        }
    }
}
