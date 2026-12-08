package net.tobiasfiller.himmelsstein.core.gametest;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.conditions.WithConditions;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.tobiasfiller.himmelsstein.Himmelsstein;
import net.tobiasfiller.himmelsstein.common.loot.ProtectionRuneLootModifier;
import net.tobiasfiller.himmelsstein.core.registry.ModItems;

/**
 * Protection rune loot injection: the data pack entries, the per-dimension tables, the chest path
 * filter and the dimension guard.
 */
@GameTestHolder(Himmelsstein.MODID)
@PrefixGameTestTemplate(false)
public final class LootModifierGameTests {
    private static final String OVERWORLD_FILE = "structure_protection_runes_overworld";
    private static final String NETHER_FILE = "structure_protection_runes_nether";
    private static final String END_FILE = "structure_protection_runes_end";

    private static final ResourceKey<LootTable> OVERWORLD_TABLE = tableKey("chests/protection_runes_overworld");
    private static final ResourceKey<LootTable> NETHER_TABLE = tableKey("chests/protection_runes_nether");
    private static final ResourceKey<LootTable> END_TABLE = tableKey("chests/protection_runes_end");

    private LootModifierGameTests() {}

    private static ResourceKey<LootTable> tableKey(String path) {
        return ResourceKey.create(Registries.LOOT_TABLE,
                ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, path));
    }

    private static ResourceLocation id(String value) {
        return ResourceLocation.parse(value);
    }

    private static JsonElement readJson(GameTestHelper helper, ResourceLocation resourceId) {
        Resource resource = helper.getLevel().getServer().getResourceManager()
                .getResource(resourceId)
                .orElseThrow(() -> new IllegalStateException("Missing resource " + resourceId));
        try (Reader reader = resource.openAsReader()) {
            return JsonParser.parseReader(reader);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read " + resourceId, exception);
        }
    }

    /** Decodes one shipped loot modifier json, the same way {@code LootModifierManager} does. */
    private static ProtectionRuneLootModifier loadModifier(GameTestHelper helper, String fileName) {
        ResourceLocation resourceId = ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID,
                "loot_modifiers/" + fileName + ".json");
        JsonElement json = readJson(helper, resourceId);
        DataResult<Optional<WithConditions<IGlobalLootModifier>>> decoded =
                IGlobalLootModifier.CONDITIONAL_CODEC.parse(JsonOps.INSTANCE, json);
        helper.assertTrue(decoded.result().isPresent(),
                "Could not decode " + resourceId + ": "
                        + decoded.error().map(DataResult.Error::message).orElse("unknown error"));
        IGlobalLootModifier modifier = decoded.result().orElseThrow()
                .map(WithConditions::carrier)
                .orElseThrow(() -> new IllegalStateException("No modifier in " + resourceId));
        helper.assertTrue(modifier instanceof ProtectionRuneLootModifier,
                resourceId + " must decode to a ProtectionRuneLootModifier, got " + modifier.getClass());
        return (ProtectionRuneLootModifier) modifier;
    }

    /** A chest loot context with a fixed random seed, as created for a container in a structure. */
    private static LootContext chestContext(GameTestHelper helper, long seed, ResourceLocation lootTableId) {
        ServerLevel level = helper.getLevel();
        LootParams params = new LootParams.Builder(level)
                .withParameter(LootContextParams.ORIGIN, Vec3.ZERO)
                .create(LootContextParamSets.CHEST);
        LootContext context = new LootContext.Builder(params)
                .withOptionalRandomSource(RandomSource.create(seed))
                .create(Optional.empty());
        context.setQueriedLootTableId(lootTableId);
        return context;
    }

    private static ObjectArrayList<ItemStack> rollTable(GameTestHelper helper, ResourceKey<LootTable> key, long seed) {
        LootTable table = helper.getLevel().getServer().reloadableRegistries().getLootTable(key);
        ObjectArrayList<ItemStack> items = new ObjectArrayList<>();
        table.getRandomItemsRaw(chestContext(helper, seed, key.location()), items::add);
        return items;
    }

    private static boolean sameStacks(List<ItemStack> expected, List<ItemStack> actual) {
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            ItemStack left = expected.get(i);
            ItemStack right = actual.get(i);
            if (!left.is(right.getItem()) || left.getCount() != right.getCount()) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- data pack

    @GameTest(template = "empty")
    public static void serializerIsRegistered(GameTestHelper helper) {
        helper.assertTrue(NeoForgeRegistries.GLOBAL_LOOT_MODIFIER_SERIALIZERS.containsKey(
                        ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, "protection_rune_chest")),
                "The protection_rune_chest loot modifier serializer must be registered");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void globalListReferencesAllModifiers(GameTestHelper helper) {
        JsonObject global = readJson(helper,
                ResourceLocation.fromNamespaceAndPath("neoforge", "loot_modifiers/global_loot_modifiers.json"))
                .getAsJsonObject();
        List<String> entries = new ArrayList<>();
        global.getAsJsonArray("entries").forEach(entry -> entries.add(entry.getAsString()));

        for (String file : List.of(OVERWORLD_FILE, NETHER_FILE, END_FILE)) {
            String entry = Himmelsstein.MODID + ":" + file;
            helper.assertTrue(entries.contains(entry),
                    "global_loot_modifiers.json must list " + entry + ", got " + entries);
        }
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void modifiersLoadWithDimensionAndTable(GameTestHelper helper) {
        ProtectionRuneLootModifier overworld = loadModifier(helper, OVERWORLD_FILE);
        helper.assertTrue(overworld.dimension().equals(Level.OVERWORLD), "Overworld modifier dimension");
        helper.assertTrue(overworld.table().equals(OVERWORLD_TABLE), "Overworld modifier table");

        ProtectionRuneLootModifier nether = loadModifier(helper, NETHER_FILE);
        helper.assertTrue(nether.dimension().equals(Level.NETHER), "Nether modifier dimension");
        helper.assertTrue(nether.table().equals(NETHER_TABLE), "Nether modifier table");

        ProtectionRuneLootModifier end = loadModifier(helper, END_FILE);
        helper.assertTrue(end.dimension().equals(Level.END), "End modifier dimension");
        helper.assertTrue(end.table().equals(END_TABLE), "End modifier table");

        for (ProtectionRuneLootModifier modifier : List.of(overworld, nether, end)) {
            helper.assertTrue(modifier.pathPrefixes().contains("chests/"),
                    "Every modifier must target chest loot tables, got " + modifier.pathPrefixes());
        }
        helper.succeed();
    }

    // ---------------------------------------------------------------- injection

    @GameTest(template = "empty")
    public static void overworldChestAddsProtectionRunes(GameTestHelper helper) {
        ProtectionRuneLootModifier modifier = loadModifier(helper, OVERWORLD_FILE);
        ResourceLocation chestTable = id("examplemod:chests/dungeon");

        // Find a seed that rolls a rune so the comparison below is deterministic.
        long seed = 0L;
        ObjectArrayList<ItemStack> expected = rollTable(helper, modifier.table(), seed);
        while (expected.isEmpty() && seed < 1000L) {
            seed++;
            expected = rollTable(helper, modifier.table(), seed);
        }
        helper.assertFalse(expected.isEmpty(), "The rune table must roll a rune for at least one seed");

        ObjectArrayList<ItemStack> loot = new ObjectArrayList<>();
        modifier.apply(loot, chestContext(helper, seed, chestTable));

        helper.assertTrue(sameStacks(expected, loot),
                "Expected the added rune table result " + expected + ", got " + loot);
        helper.assertTrue(loot.stream().allMatch(stack -> stack.is(ModItems.PROTECTION_RUNE.get())
                        || stack.is(ModItems.IRON_PROTECTION_RUNE.get())),
                "Only overworld runes may roll, got " + loot);
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void everyChestTableIsCovered(GameTestHelper helper) {
        ProtectionRuneLootModifier modifier = loadModifier(helper, OVERWORLD_FILE);
        helper.assertTrue(modifier.matchesTable(id("minecraft:chests/village/village_plains_house")),
                "Vanilla village chests must be covered");
        helper.assertTrue(modifier.matchesTable(id("somemod:chests/deep_dungeon")),
                "Modded chest tables must be covered");
        helper.assertTrue(modifier.matchesTable(id("minecraft:chests/trial_chambers/reward_common")),
                "Trial chamber chests must be covered");
        helper.succeed();
    }

    // ---------------------------------------------------------------- guards

    @GameTest(template = "empty")
    public static void nonChestTablesAreIgnored(GameTestHelper helper) {
        ProtectionRuneLootModifier modifier = loadModifier(helper, OVERWORLD_FILE);

        ObjectArrayList<ItemStack> loot = new ObjectArrayList<>();
        modifier.apply(loot, chestContext(helper, 0L, id("minecraft:gameplay/fishing")));
        modifier.apply(loot, chestContext(helper, 0L, id("minecraft:entities/zombie")));
        helper.assertTrue(loot.isEmpty(), "Non chest loot tables must not receive runes, got " + loot);
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void otherDimensionsAreIgnored(GameTestHelper helper) {
        ResourceLocation chestTable = id("examplemod:chests/dungeon");

        ObjectArrayList<ItemStack> loot = new ObjectArrayList<>();
        loadModifier(helper, NETHER_FILE).apply(loot, chestContext(helper, 0L, chestTable));
        loadModifier(helper, END_FILE).apply(loot, chestContext(helper, 0L, chestTable));
        helper.assertTrue(loot.isEmpty(),
                "Nether and end modifiers must not fire in the overworld, got " + loot);
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void customPathPrefixesAreHonoured(GameTestHelper helper) {
        ProtectionRuneLootModifier modifier = new ProtectionRuneLootModifier(new LootItemCondition[0],
                Level.OVERWORLD, OVERWORLD_TABLE, List.of("loot/chests/"));

        helper.assertTrue(modifier.matchesTable(id("somemod:loot/chests/dungeon")),
                "Custom path prefixes must match");
        helper.assertFalse(modifier.matchesTable(id("somemod:chests/dungeon")),
                "Tables outside the configured prefixes must not match");
        helper.succeed();
    }
}
