package dev.lanhuo.anvilautotree;

import com.mojang.logging.LogUtils;
import dev.lanhuo.anvilautotree.block.TranscendentPigBlock;
import dev.lanhuo.anvilautotree.block.TranscendentPigBlockEntity;
import dev.lanhuo.anvilautotree.craft.CraftJobManager;
import dev.lanhuo.anvilautotree.craft.StandaloneProcessingProvider;
import dev.lanhuo.anvilautotree.item.ProcessBoxItem;
import dev.lanhuo.anvilautotree.net.ModPayloads;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

/** 合成树入口。彩蛋不加入创造模式物品栏。 */
@Mod(AnvilAutoTree.MOD_ID)
public final class AnvilAutoTree {
    public static final String MOD_ID = "anvilautotree";
    public static final Logger LOGGER = LogUtils.getLogger();

    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
        DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MOD_ID);

    private static final String PIG_ID = "transcendent_pig";
    public static final DeferredBlock<TranscendentPigBlock> PIG_BLOCK =
        BLOCKS.registerBlock(PIG_ID, TranscendentPigBlock::new, p -> p
            .mapColor(MapColor.COLOR_PURPLE).sound(BlockSoundSets.AMETHYST_BLOCK)
            .strength(0.3F).noCollision().noOcclusion().pushReaction(PushReaction.POPPED)
            .overrideDescription("item." + MOD_ID + "." + PIG_ID));
    // Retain the old item id, translation key, and item model for existing stacks.
    public static final DeferredItem<BlockItem> PIG =
        ITEMS.registerItem(PIG_ID, p -> new BlockItem(PIG_BLOCK.get(), p.useItemDescriptionPrefix().equippable(EquipmentSlot.HEAD)));
    public static final DeferredItem<ProcessBoxItem> PROCESS_BOX =
        ITEMS.registerItem("process_box", ProcessBoxItem::new, properties -> properties.stacksTo(1));
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<TranscendentPigBlockEntity>> PIG_ENTITY =
        BLOCK_ENTITIES.register(PIG_ID, () -> new BlockEntityType<>(TranscendentPigBlockEntity::new, PIG_BLOCK.get()));
    public static final Identifier PIG_RECIPE = Identifier.fromNamespaceAndPath(
        MOD_ID, "anvil_collision/transcendence_anvil_and_resentful_amber_block_256");

    public AnvilAutoTree(IEventBus modBus, ModContainer container) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        container.registerConfig(ModConfig.Type.LOCAL, AutoCraftConfig.SPEC);
        dev.lanhuo.anvilautotree.api.ProcessingIntegration.register(StandaloneProcessingProvider.INSTANCE);
        modBus.addListener(ModPayloads::register);
        NeoForge.EVENT_BUS.addListener(AnvilAutoTree::onServerTick);
        NeoForge.EVENT_BUS.addListener(AnvilAutoTree::onServerStopping);
        NeoForge.EVENT_BUS.addListener(dev.lanhuo.anvilautotree.command.AutoTreeCommands::register);
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        CraftJobManager.tick(event.getServer());
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        CraftJobManager.clear();
    }
}
