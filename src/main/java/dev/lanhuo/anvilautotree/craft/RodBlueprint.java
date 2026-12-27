package dev.lanhuo.anvilautotree.craft;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/** A separate read-only view for material queries. Never edit the disk or preview cache. */
public final class RodBlueprint {
    private RodBlueprint() {}

    public static CompoundTag blocksOnly(CompoundTag source) {
        if (source == null || !(source.get("entities") instanceof ListTag entries) || entries.isEmpty()) return source;
        var result = new CompoundTag();
        for (var key : source.getAllKeys()) {
            if (!key.equals("entities")) result.put(key, source.get(key));
        }
        result.put("entities", new ListTag());
        return result;
    }
}
