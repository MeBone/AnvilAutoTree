package dev.lanhuo.anvilautotree.compat;

import dev.dubhe.anvilcraft.client.gui.screen.StorageMenu;
import dev.dubhe.anvilcraft.recipe.multiblock.Multiblock4DRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockConversionRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockRecipe;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.recipe.EmiPlayerInventory;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.handler.EmiCraftContext;
import dev.emi.emi.api.recipe.handler.EmiRecipeHandler;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.stack.EmiStackInteraction;
import dev.emi.emi.api.widget.Bounds;
import dev.emi.emi.api.widget.Widget;
import dev.lanhuo.anvilautotree.client.AutoCraftClient;
import dev.lanhuo.anvilautotree.client.CraftTreeOverlay;
import dev.lanhuo.anvilautotree.client.CraftTreePickScreen;
import dev.lanhuo.anvilautotree.craft.RecipePreference;
import dev.lanhuo.anvilautotree.craft.SmithingWork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;

import java.util.HashMap;
import java.util.List;

/** Optional EMI entry point. This class has no JEI references and is only loaded by EMI. */
@EmiEntrypoint
public final class EmiAutoCraftPlugin implements EmiPlugin {
    @Override
    public void register(EmiRegistry registry) {
        registry.removeEmiStacks(EmiStack.of(dev.lanhuo.anvilautotree.AnvilAutoTree.PIG.get()));
        registry.addGenericExclusionArea((screen, consumer) -> {
            for (var area : CraftTreeOverlay.LIVE.extraAreas()) {
                consumer.accept(new Bounds(area.getX(), area.getY(), area.getWidth(), area.getHeight()));
            }
        });
        registry.addScreenBoundsProvider(CraftTreePickScreen.class, screen ->
            CraftTreeOverlay.LIVE.extraAreas().stream().findFirst()
                .map(a -> new Bounds(a.getX(), a.getY(), a.getWidth(), a.getHeight()))
                .orElse(new Bounds(0, 0, screen.width, screen.height)));
        registry.addGenericStackProvider((screen, x, y) -> {
            var item = CraftTreeOverlay.LIVE.itemAt(x, y);
            return item.isEmpty() ? EmiStackInteraction.EMPTY : new EmiStackInteraction(EmiStack.of(item));
        });
        registry.addRecipeDecorator((recipe, widgets) -> {
            if (resolve(recipe) != null && source() != null) {
                // RecipeDisplay reserves vertical padding around each recipe. Keep the normal
                // EMI fill/tree/favourite buttons intact in their configurable side columns.
                widgets.add(new PlanButton(recipe, new Bounds(Math.max(0, widgets.getWidth() - 12), -12, 12, 12)));
            }
        });
        // This client-side menu has an unregistered MenuType, so registry enumeration
        // alone cannot discover the hyperdimensional storage screen.
        registerHandler(registry, StorageMenu.TYPE);
        for (var id : BuiltInRegistries.MENU.keySet()) {
            if (id.getNamespace().equals("anvilcraft") && BuiltInRegistries.MENU.get(id) != StorageMenu.TYPE) {
                registerHandler(registry, BuiltInRegistries.MENU.get(id));
            }
        }
    }

    private static <T extends AbstractContainerMenu> void registerHandler(EmiRegistry registry, MenuType<T> type) {
        registry.addRecipeHandler(type, new Handler<>());
    }

    /** Only registered recipe identities may be sent to the server. Display IDs are never rewritten. */
    static RecipeHolder<?> resolve(EmiRecipe display) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        var backing = display.getBackingRecipe();
        if (backing == null && display.getClass().getName().equals("dev.emi.emi.jemi.JemiRecipe")) {
            // JEMI assigns synthetic IDs to non-RecipeHolder displays. Frost smithing uses
            // a display wrapper containing a real registered recipe and a selected variant.
            // Keep this bridge reflective so EMI-only does not load a JEI API class.
            try {
                var raw = display.getClass().getField("recipe").get(display);
                if (raw instanceof RecipeHolder<?> holder) backing = holder;
                else if (raw != null && raw.getClass().getName().equals(
                    "dev.dubhe.anvilcraft.integration.jei.category.FrostSmithingCategory$Display")) {
                    var value = raw.getClass().getMethod("recipe").invoke(raw);
                    backing = level.getRecipeManager().getRecipes().stream()
                        .filter(h -> h.value().equals(value)).findFirst().orElse(null);
                }
            } catch (ReflectiveOperationException ignored) {
                return null;
            }
        }
        var id = backing == null ? display.getId() : backing.id();
        var holder = id == null ? null : level.getRecipeManager().byKey(id).orElse(null);
        if (holder == null) return null;
        var value = holder.value();
        return RecipePreference.supports(value) || SmithingWork.supports(value)
            || value instanceof MultiblockRecipe || value instanceof MultiblockConversionRecipe
            || value instanceof Multiblock4DRecipe
            || dev.lanhuo.anvilautotree.api.ProcessingIntegration.supports(value, level) ? holder : null;
    }

    private static AbstractContainerScreen<?> source() {
        return AutoCraftClient.serverSupportsCrafting() ? EmiApi.getHandledScreen() : null;
    }

    private static boolean available(EmiRecipe display, AbstractContainerScreen<?> screen) {
        if (screen == null || !AutoCraftClient.serverSupportsCrafting() || AutoCraftClient.craftingLocked(screen)) return false;
        var recipe = resolve(display);
        if (recipe == null) return false;
        var level = Minecraft.getInstance().level;
        var pos = EmiMenuSource.position(screen.getMenu()).orElse(null);
        if (level == null || pos == null) return false;
        if (dev.lanhuo.anvilautotree.api.CrateSources.isCrate(level, pos)) {
            return !SmithingWork.supports(recipe.value())
                && !dev.lanhuo.anvilautotree.api.ProcessingIntegration.supports(recipe.value(), level);
        }
        return level.hasChunkAt(pos) && (!SmithingWork.supports(recipe.value()) || screen.getMenu() instanceof StorageMenu);
    }

    private static boolean plan(EmiRecipe display, AbstractContainerScreen<?> screen) {
        var minecraft = Minecraft.getInstance();
        if (!available(display, screen) || minecraft.player == null) return false;
        var holder = resolve(display);
        var pos = EmiMenuSource.position(screen.getMenu()).orElseThrow();
        if (SmithingWork.supports(holder.value())) {
            var variants = new HashMap<String, ResourceLocation>();
            if (holder.value() instanceof SmithingTrimRecipe trim) {
                for (var ingredient : display.getInputs()) {
                    for (var candidate : ingredient.getEmiStacks()) {
                        var stack = candidate.getItemStack();
                        if (trim.isBaseIngredient(stack)) variants.putIfAbsent(SmithingWork.INPUT, RecipePreference.item(stack));
                        if (trim.isAdditionIngredient(stack)) variants.putIfAbsent(SmithingWork.ADDITION, RecipePreference.item(stack));
                    }
                }
            } else if (holder.value() instanceof dev.dubhe.anvilcraft.recipe.frost.IFrostSmithingRecipe frost) {
                // A displayed base/output pair identifies one of the dynamic frost variants.
                display.getInputs().stream().flatMap(i -> i.getEmiStacks().stream())
                    .filter(s -> !s.getItemStack().isEmpty() && frost.isInput(s.getItemStack())).findFirst()
                    .ifPresent(s -> variants.put(SmithingWork.INPUT, RecipePreference.item(s.getItemStack())));
                display.getOutputs().stream().filter(s -> !s.getItemStack().isEmpty()).findFirst()
                    .ifPresent(s -> variants.put(SmithingWork.OUTPUT, RecipePreference.item(s.getItemStack())));
            }
            AutoCraftClient.planSmithing(screen.getMenu(), pos, holder, minecraft.player, variants);
        } else {
            AutoCraftClient.plan(screen.getMenu(), pos, holder, minecraft.player, null);
        }
        minecraft.setScreen(screen);
        return true;
    }

    private static List<ClientTooltipComponent> planTooltip(AbstractContainerScreen<?> screen) {
        String key = AutoCraftClient.craftingLocked(screen)
            ? "anvilautotree.error.not_unlocked" : "anvilautotree.jei.open_tree";
        return List.of(ClientTooltipComponent.create(Component.translatable(key).getVisualOrderText()));
    }

    private static final class PlanButton extends Widget {
        private final EmiRecipe recipe;
        private final Bounds bounds;

        PlanButton(EmiRecipe recipe, Bounds bounds) {
            this.recipe = recipe;
            this.bounds = bounds;
        }
        @Override
        public Bounds getBounds() { return bounds; }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            int x = bounds.x(), y = bounds.y();
            boolean active = available(recipe, source());
            graphics.fill(x, y, x + 12, y + 12, bounds.contains(mouseX, mouseY) ? 0xFF463153 : 0xD0222028);
            int color = active ? 0xFFCB92FF : 0xFF76717C;
            graphics.fill(x + 5, y + 2, x + 7, y + 10, color);
            graphics.fill(x + 2, y + 5, x + 10, y + 7, color);
        }

        @Override
        public List<ClientTooltipComponent> getTooltip(int mouseX, int mouseY) {
            return planTooltip(source());
        }

        @Override
        public boolean mouseClicked(int mouseX, int mouseY, int button) {
            return button == 0 && bounds.contains(mouseX, mouseY) && plan(recipe, source());
        }
    }

    private static final class Handler<T extends AbstractContainerMenu> implements EmiRecipeHandler<T> {
        @Override
        public EmiPlayerInventory getInventory(AbstractContainerScreen<T> screen) {
            return EmiPlayerInventory.of(Minecraft.getInstance().player);
        }

        @Override
        public boolean supportsRecipe(EmiRecipe recipe) {
            var holder = resolve(recipe);
            // Keep AnvilCraft's regular crafting/stonecutting fill behaviour. The
            // dedicated purple button remains available for recursive planning.
            return holder != null && !RecipePreference.supports(holder.value());
        }

        @Override
        public boolean canCraft(EmiRecipe recipe, EmiCraftContext<T> context) {
            return available(recipe, context.getScreen());
        }

        @Override
        public boolean craft(EmiRecipe recipe, EmiCraftContext<T> context) {
            return plan(recipe, context.getScreen());
        }

        @Override
        public List<ClientTooltipComponent> getTooltip(EmiRecipe recipe, EmiCraftContext<T> context) {
            return planTooltip(context.getScreen());
        }
    }
}
