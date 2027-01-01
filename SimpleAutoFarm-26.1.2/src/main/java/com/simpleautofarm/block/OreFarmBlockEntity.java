package com.simpleautofarm.block;

import com.simpleautofarm.SimpleAutoFarm;
import com.simpleautofarm.item.MaterialCardItem;
import com.simpleautofarm.item.UpgradeItem;
import com.simpleautofarm.item.UpgradeType;
import com.simpleautofarm.util.CrystalHelper;
import com.simpleautofarm.util.OreHelper;
import com.simpleautofarm.util.SmeltHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * Simple Auto Ore Farm: the crop farm's machinery (FE energy, speed/efficiency/yield/creative
 * upgrades, auto-eject, AE2 output, deep stacks) with ore handling instead of growth.
 *
 * <p>Samples are the {@code c:ores} / {@code c:raw_materials} items (recognition mirrors
 * useless_mod's ore generator, see {@link OreHelper}) plus the <b>budding crystal blocks</b>
 * (amethyst / AE2 / GeOre) that used to live on the crop farm — see {@link CrystalHelper}.
 * Ores and raw materials are duplicated one-for-one; a budding crystal yields the drops of the
 * cluster it would grow (budding amethyst -> amethyst shards). Yield upgrades multiply the result.
 *
 * <p>With the automatic smelting upgrade installed (ore farm only), every product is run through
 * the game's blasting / smelting recipes once before the yield and fortune multipliers apply:
 * iron ore / raw iron -> iron ingot, ancient debris -> netherite scrap, and so on. Products with
 * no cooking recipe (amethyst shards, coal, redstone...) pass through unchanged.
 */
public class OreFarmBlockEntity extends FarmBlockEntity {

    public OreFarmBlockEntity(BlockPos pos, BlockState state) {
        super(SimpleAutoFarm.ORE_FARM_BLOCK_ENTITY.get(), pos, state);
    }

    @Override
    public boolean isValidSample(ItemStack stack) {
        if (MaterialCardItem.kindOf(stack) != null) {
            return acceptsMaterialCard(MaterialCardItem.kindOf(stack));
        }
        return OreHelper.isOre(stack) || CrystalHelper.isBudding(stack);
    }

    /** The ore farm only takes the ore card. */
    @Override
    protected boolean acceptsMaterialCard(MaterialCardItem.Kind kind) {
        return kind == MaterialCardItem.Kind.ORE;
    }

    /** The ore farm takes every farm upgrade and also the ore-farm-only automatic smelting card. */
    @Override
    protected boolean acceptsUpgrade(UpgradeItem upgrade) {
        return upgrade.getType() == UpgradeType.SMELT || super.acceptsUpgrade(upgrade);
    }

    /** True when the automatic smelting upgrade card sits in one of the upgrade slots. */
    public boolean hasSmeltUpgrade() {
        IItemHandler upgrades = getUpgradeHandler();
        for (int i = 0; i < upgrades.getSlots(); i++) {
            ItemStack slot = upgrades.getStackInSlot(i);
            if (!slot.isEmpty() && slot.getItem() instanceof UpgradeItem upgrade
                    && upgrade.getType() == UpgradeType.SMELT) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected List<ItemStack> computeProducts(Level level, ItemStack sample) {
        List<ItemStack> products = null;
        if (sample.getItem() instanceof BlockItem blockItem
                && CrystalHelper.isBuddingBlock(blockItem.getBlock())) {
            // Crystal mother rocks produce the drops of the cluster they grow.
            List<ItemStack> drops = CrystalHelper.clusterDrops(level, this.worldPosition, this, blockItem.getBlock());
            if (!drops.isEmpty()) {
                products = drops;
            }
        }
        if (products == null) {
            // The base class multiplies the returned count by the yield-upgrade multiplier.
            products = List.of(sample.copy());
        }
        if (level instanceof ServerLevel serverLevel && hasSmeltUpgrade()) {
            // Auto-smelt: cook each output once (blast furnace recipe first, then furnace) before
            // the base class applies the yield / fortune multipliers.
            List<ItemStack> smelted = new ArrayList<>(products.size());
            for (ItemStack product : products) {
                smelted.add(SmeltHelper.smelt(serverLevel, product));
            }
            return smelted;
        }
        return products;
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("block.simpleautofarm.ore_farm");
    }
}
