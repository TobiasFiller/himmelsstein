package net.tobiasfiller.himmelsstein.core.registry;

import com.mojang.serialization.MapCodec;

import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.tobiasfiller.himmelsstein.Himmelsstein;
import net.tobiasfiller.himmelsstein.common.loot.ProtectionRuneLootModifier;

/** Global loot modifier serializers of the mod. */
public final class ModLootModifiers {
    public static final DeferredRegister<MapCodec<? extends IGlobalLootModifier>> SERIALIZERS =
            DeferredRegister.create(NeoForgeRegistries.Keys.GLOBAL_LOOT_MODIFIER_SERIALIZERS,
                    Himmelsstein.MODID);

    /**
     * Adds protection runes to chests in one dimension, for every chest loot table regardless of
     * the owning mod or data pack. Configured by
     * {@code data/himmelsstein/loot_modifiers/structure_protection_runes_*.json}.
     */
    public static final DeferredHolder<MapCodec<? extends IGlobalLootModifier>, MapCodec<ProtectionRuneLootModifier>> PROTECTION_RUNE_CHEST =
            SERIALIZERS.register("protection_rune_chest", () -> ProtectionRuneLootModifier.CODEC);

    private ModLootModifiers() {}
}
