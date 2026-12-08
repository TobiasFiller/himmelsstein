package net.tobiasfiller.himmelsstein;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.tobiasfiller.himmelsstein.core.registry.ModBlockEntities;
import net.tobiasfiller.himmelsstein.core.registry.ModBlocks;
import net.tobiasfiller.himmelsstein.core.registry.ModCreativeTabs;
import net.tobiasfiller.himmelsstein.core.registry.ModDataComponents;
import net.tobiasfiller.himmelsstein.core.registry.ModDataMaps;
import net.tobiasfiller.himmelsstein.core.registry.ModItems;
import net.tobiasfiller.himmelsstein.core.registry.ModLootModifiers;
import net.tobiasfiller.himmelsstein.core.registry.ModMenuTypes;
import net.tobiasfiller.himmelsstein.network.UpgradeNetwork;

@Mod(Himmelsstein.MODID)
public class Himmelsstein {
    public static final String MODID = "himmelsstein";
    public static final Logger LOGGER = LogUtils.getLogger();

    public Himmelsstein(IEventBus modEventBus, ModContainer modContainer) {
        ModDataComponents.COMPONENTS.register(modEventBus);
        ModBlocks.BLOCKS.register(modEventBus);
        ModItems.ITEMS.register(modEventBus);
        ModBlockEntities.BLOCK_ENTITIES.register(modEventBus);
        ModMenuTypes.MENUS.register(modEventBus);
        ModCreativeTabs.TABS.register(modEventBus);
        ModLootModifiers.SERIALIZERS.register(modEventBus);

        modEventBus.addListener(ModDataMaps::register);
        modEventBus.addListener(UpgradeNetwork::register);

        modContainer.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
    }
}
