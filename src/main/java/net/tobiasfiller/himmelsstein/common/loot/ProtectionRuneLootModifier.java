package net.tobiasfiller.himmelsstein.common.loot;

import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import org.jetbrains.annotations.Nullable;

/**
 * Adds a protection rune loot table to every chest in one dimension.
 *
 * <p>The vanilla structure modifiers only matched explicit {@code minecraft:chests/...} table
 * ids, so structures from worldgen mods (and structures from data packs) never contained runes.
 * This modifier is generic: it matches every loot table whose path starts with one of the
 * configured {@code path_prefixes} and that is rolled in the configured dimension, no matter
 * which mod or data pack owns the table.</p>
 *
 * <p>Json format:</p>
 * <pre>
 * {
 *   "type": "himmelsstein:protection_rune_chest",
 *   "conditions": [],
 *   "dimension": "minecraft:overworld",
 *   "table": "himmelsstein:chests/protection_runes_overworld",
 *   "path_prefixes": ["chests/"]
 * }
 * </pre>
 */
public class ProtectionRuneLootModifier extends LootModifier {
    /** Loot tables below this path are treated as chest loot; the vanilla and most modded naming. */
    public static final List<String> DEFAULT_PATH_PREFIXES = List.of("chests/");

    public static final MapCodec<ProtectionRuneLootModifier> CODEC = RecordCodecBuilder.mapCodec(instance ->
            codecStart(instance)
                    .and(ResourceKey.codec(Registries.DIMENSION).fieldOf("dimension")
                            .forGetter(modifier -> modifier.dimension))
                    .and(ResourceKey.codec(Registries.LOOT_TABLE).fieldOf("table")
                            .forGetter(modifier -> modifier.table))
                    .and(Codec.STRING.listOf()
                            .optionalFieldOf("path_prefixes", DEFAULT_PATH_PREFIXES)
                            .forGetter(modifier -> modifier.pathPrefixes))
                    .apply(instance, ProtectionRuneLootModifier::new));

    private final ResourceKey<Level> dimension;
    private final ResourceKey<LootTable> table;
    private final List<String> pathPrefixes;

    public ProtectionRuneLootModifier(LootItemCondition[] conditions, ResourceKey<Level> dimension,
            ResourceKey<LootTable> table, List<String> pathPrefixes) {
        super(conditions);
        this.dimension = dimension;
        this.table = table;
        this.pathPrefixes = List.copyOf(pathPrefixes);
    }

    public ResourceKey<Level> dimension() {
        return dimension;
    }

    public ResourceKey<LootTable> table() {
        return table;
    }

    public List<String> pathPrefixes() {
        return pathPrefixes;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> generatedLoot, LootContext context) {
        if (!context.getLevel().dimension().equals(dimension) || !matchesTable(context.getQueriedLootTableId())) {
            return generatedLoot;
        }
        context.getResolver().get(Registries.LOOT_TABLE, table).ifPresent(extraTable ->
                extraTable.value().getRandomItemsRaw(context,
                        LootTable.createStackSplitter(context.getLevel(), generatedLoot::add)));
        return generatedLoot;
    }

    /** True when the rolled loot table belongs to a chest, judged by its path. */
    public boolean matchesTable(@Nullable ResourceLocation lootTableId) {
        if (lootTableId == null) {
            return false;
        }
        String path = lootTableId.getPath();
        return pathPrefixes.stream().anyMatch(path::startsWith);
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
