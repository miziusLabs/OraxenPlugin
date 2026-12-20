package io.th0rgal.oraxen.pack.generation;

/** Client downloads generated in multi-version mode. */
public enum PackVariant {
    /** Minecraft 1.20.1 through 1.21.3. */
    LEGACY("1.21.3", 15, 45),
    /** Minecraft 1.21.4 and later. */
    MODERN("1.21.4", 46, 999);

    final String version;
    // 1.20.1 reads only pack_format, so use the first supported format for each download.
    final int minimum;
    final int maximum;

    PackVariant(String version, int minimum, int maximum) {
        this.version = version;
        this.minimum = minimum;
        this.maximum = maximum;
    }
}
