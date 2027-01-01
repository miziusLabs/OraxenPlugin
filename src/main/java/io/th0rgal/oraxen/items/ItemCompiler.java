package io.th0rgal.oraxen.items;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Compiles {@link ItemBuilder} definitions into immutable {@link CompiledItemTemplate}
 * records with deterministic 64-bit SHA-256-truncated schema fingerprints.
 */
public final class ItemCompiler {

    public static final NamespacedKey SCHEMA_HASH_KEY = new NamespacedKey("oraxen", "schema_hash");
    private static final int SCHEMA_VERSION = 2;

    private ItemCompiler() {
    }

    @NotNull
    public static CompiledItemTemplate compile(@NotNull String itemId, @NotNull ItemBuilder builder) {
        boolean noUpdate = builder.hasOraxenMeta() && builder.getOraxenMeta().isNoUpdate();
        ItemReconciliationPolicy policy = ItemReconciliationPolicy.parse(null, noUpdate);
        long fingerprint = computeFingerprint(itemId, builder, policy);
        return new CompiledItemTemplate(itemId, fingerprint, policy);
    }

    public static long computeFingerprint(
            @NotNull String itemId,
            @NotNull ItemBuilder builder,
            @NotNull ItemReconciliationPolicy policy
    ) {
        CompiledItemTemplate cached = builder.compiledTemplate();
        if (cached != null && cached.itemId().equals(itemId) && cached.policy() == policy)
            return cached.schemaFingerprint();
        ItemStack template = builder.build();
        return computeStackFingerprint(
                itemId,
                template,
                builder.unsetComponents(),
                builder.isUnstackable(),
                policy
        );
    }

    public static long computeStackFingerprint(
            @NotNull String itemId,
            @NotNull ItemStack stack,
            @NotNull Set<String> unsetComponents,
            boolean unstackable,
            @NotNull ItemReconciliationPolicy policy
    ) {
        MessageDigest digest = newSha256();
        feed(digest, "v", String.valueOf(SCHEMA_VERSION));
        feed(digest, "id", itemId);
        feed(digest, "policy", policy.name());
        feed(digest, "material", stack.getType().name());
        feed(digest, "unstackable", String.valueOf(unstackable));

        List<String> sortedUnset = new ArrayList<>(unsetComponents);
        sortedUnset.sort(String::compareTo);
        for (String unset : sortedUnset) {
            feed(digest, "unset", unset);
        }

        // Hash the complete template, excluding the per-instance UUID on legacy unstackable items.
        if (readSchemaHash(stack) != null || unstackable && stack.hasItemMeta()) {
            stack = stack.clone();
            stack.editMeta(meta -> {
                meta.getPersistentDataContainer().remove(SCHEMA_HASH_KEY);
                if (unstackable) meta.getPersistentDataContainer().remove(ItemBuilder.UNSTACKABLE_KEY);
            });
        }
        digest.update(stack.serializeAsBytes());

        byte[] hash = digest.digest();
        return ByteBuffer.wrap(hash, 0, Long.BYTES).getLong();
    }

    @Nullable
    public static Long readSchemaHash(@Nullable ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return null;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (!pdc.has(SCHEMA_HASH_KEY, PersistentDataType.LONG)) {
            return null;
        }
        return pdc.get(SCHEMA_HASH_KEY, PersistentDataType.LONG);
    }

    public static void stampSchemaHash(@NotNull ItemMeta meta, long fingerprint) {
        meta.getPersistentDataContainer().set(SCHEMA_HASH_KEY, PersistentDataType.LONG, fingerprint);
    }

    private static void feed(MessageDigest digest, String key, String value) {
        digest.update(key.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '=');
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '\n');
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
