package dev.lanhuo.anvilautotree.craft;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * 合成计划中的一步：把 {@code crafts} 次同一配方的合成合并成一次批量操作。
 *
 * <p>步骤按「子步骤在前、父步骤在后」排列，执行时顺序推进即可保证原料已经就位。</p>
 *
 * @param ingredients 每次合成消耗的原料
 * @param output 每次合成的净产物
 * @param retained 复制配方必须保留的同种原件数
 * @param crafts 本步骤合并的合成次数
 * @param stonecutter 是否来自切石机配方
 * @param recipeId 配方标识，仅用于日志与提示
 */
public record CraftStep(List<IngredientChoice> ingredients, ItemStack output, int crafts, boolean stonecutter, ResourceLocation recipeId,
                        FluidFill fill, SmithingWork.Guard smithing, boolean finalOutput, List<Refill> refills,
                        int retained) {
    // Keep the previous constructor for integrations. Only direct duplication
    // has an identical input that stays in stock and counts against gross yield.
    public CraftStep(List<IngredientChoice> ingredients, ItemStack output, int crafts, boolean stonecutter,
                     ResourceLocation recipeId, FluidFill fill, SmithingWork.Guard smithing, boolean finalOutput, List<Refill> refills) {
        this(ingredients, output, crafts, stonecutter, recipeId, fill, smithing, finalOutput, refills, 0);
    }

    // A refill belongs to the consuming recipe, never to a transfer into a grid.
    record Refill(FluidFill fill, int perCraft, int stocked) {
        int fromStock(int completed, int count) {
            return Math.clamp(stocked - completed * perCraft, 0, count * perCraft);
        }

        int empties(int completed) {
            return perCraft - fromStock(completed, 1);
        }
    }

    public CraftStep(List<IngredientChoice> ingredients, ItemStack output, int crafts, boolean stonecutter,
                     ResourceLocation recipeId, FluidFill fill, SmithingWork.Guard smithing, boolean finalOutput) {
        this(ingredients, output, crafts, stonecutter, recipeId, fill, smithing, finalOutput, List.of());
    }

    public CraftStep(List<IngredientChoice> ingredients, ItemStack output, int crafts, boolean stonecutter,
                     ResourceLocation recipeId, FluidFill fill, SmithingWork.Guard smithing) {
        this(ingredients, output, crafts, stonecutter, recipeId, fill, smithing, false);
    }

    public CraftStep(List<IngredientChoice> ingredients, ItemStack output, int crafts, boolean stonecutter,
                     ResourceLocation recipeId, FluidFill fill) {
        this(ingredients, output, crafts, stonecutter, recipeId, fill, null);
    }

    public CraftStep(List<IngredientChoice> ingredients, ItemStack output, int crafts, boolean stonecutter, ResourceLocation recipeId) {
        this(ingredients, output, crafts, stonecutter, recipeId, null);
    }

    public CraftStep {
        ingredients = List.copyOf(ingredients);
        refills = List.copyOf(refills);
        if (crafts <= 0) {
            throw new IllegalArgumentException("crafts must be positive");
        }
    }

    public ItemStack totalOutput() {
        return this.output.copyWithCount(this.output.getCount() * this.crafts);
    }
}
