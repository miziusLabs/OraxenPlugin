package io.th0rgal.oraxen.pack.upload.hosts;

import io.th0rgal.oraxen.utils.HashUtils;

import java.io.File;
import java.util.UUID;
import java.util.function.Supplier;

public record UploadedPack(Supplier<String> getPackURLSource, String getOriginalSHA1, UUID getPackUUID)
        implements HostingProvider {

    public UploadedPack(HostingProvider provider) {
        this(provider.getPackURLSource(), provider.getOriginalSHA1(), provider.getPackUUID());
    }

    static UploadedPack of(String url, String sha1) {
        if (url.isBlank() || sha1.length() != 40) throw new IllegalArgumentException("Invalid pack URL or SHA-1");
        return new UploadedPack(() -> url, sha1, UUID.nameUUIDFromBytes(HashUtils.hexToBytes(sha1)));
    }

    @Override public String getPackURL() { return getPackURLSource.get(); }
    @Override public byte[] getSHA1() { return HashUtils.hexToBytes(getOriginalSHA1); }
    @Override public boolean uploadPack(File file) { throw new UnsupportedOperationException("Read-only pack"); }
}
