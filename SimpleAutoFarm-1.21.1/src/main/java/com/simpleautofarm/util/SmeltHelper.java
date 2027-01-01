package com.simpleautofarm.util;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;

import java.util.Optional;

/**
 * Recipe-driven "cook it once" simulation used by the ore farm's automatic smelting upgrade.
 *
 * <p>The ore farm stands in for a blast furnace / furnace: every produced stack is matched against
 * the game's recipe manager (blasting first, then smelting) and replaced with the cooked result.
 * Stacks with no cooking recipe pass through untouched, and the item count is preserved 1:1 (a
 * stack of N items yields N cooked results). No fuel, time or experience is consumed.
 */
public final class SmeltHelper {

    private SmeltHelper() {
    }

    /**
     * Smelts a produced stack the way a blast furnace (priority) or a furnace would. Returns the
     * input unchanged when no cooking recipe matches, otherwise a new stack of the cooked result
     * with the same item count.
     */
    public static ItemStack smelt(ServerLevel level, ItemStack stack) {
        if (stack.isEmpty()) {
            return stack;
        }
        SingleRecipeInput input = new SingleRecipeInput(stack);
        ItemStack result = cooked(level, RecipeType.BLASTING, input);
        if (result.isEmpty()) {
            result = cooked(level, RecipeType.SMELTING, input);
        }
        if (result.isEmpty()) {
            return stack;
        }
        long count = (long) result.getCount() * stack.getCount();
        return result.copyWithCount((int) Math.min(Integer.MAX_VALUE, count));
    }

    private static <T extends AbstractCookingRecipe> ItemStack cooked(ServerLevel level, RecipeType<T> type,
                                                                       SingleRecipeInput input) {
        Optional<RecipeHolder<T>> holder = level.getRecipeManager().getRecipeFor(type, input, level);
        return holder.map(h -> h.value().getResultItem(level.registryAccess()).copy()).orElse(ItemStack.EMPTY);
    }
}
