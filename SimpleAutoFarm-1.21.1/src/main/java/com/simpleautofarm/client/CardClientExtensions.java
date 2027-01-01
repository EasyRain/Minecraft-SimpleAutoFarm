package com.simpleautofarm.client;

import com.simpleautofarm.SimpleAutoFarm;
import com.simpleautofarm.item.UpgradeItem;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.world.item.Item;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;

/**
 * Registers the custom renderers for the SimpleAutoFarm card items (1.21.1).
 *
 * <p>The four entity cards and four material cards draw a flat 2D pixel sprite from the GUI atlas
 * outside the hand, and a 3D card (with text) in first/third-person hand contexts. Every
 * {@link UpgradeItem} is a plain 2D pixel sprite sampled from the upgrade atlas. All of them use
 * {@code builtin/entity} models so the baked model reports a custom renderer.
 */
@OnlyIn(Dist.CLIENT)
public final class CardClientExtensions {

    private static final IClientItemExtensions CARD = new IClientItemExtensions() {
        @Override
        public BlockEntityWithoutLevelRenderer getCustomRenderer() {
            return CardItemRenderer.get();
        }
    };

    private static final IClientItemExtensions UPGRADE = new IClientItemExtensions() {
        @Override
        public BlockEntityWithoutLevelRenderer getCustomRenderer() {
            return UpgradeItemRenderer.get();
        }
    };

    private CardClientExtensions() {
    }

    public static void register(RegisterClientExtensionsEvent event) {
        event.registerItem(CARD,
                SimpleAutoFarm.ENTITY_CARD.get(),
                SimpleAutoFarm.ENTITY_CARD_ANIMAL.get(),
                SimpleAutoFarm.ENTITY_CARD_MONSTER.get(),
                SimpleAutoFarm.ENTITY_CARD_BOSS.get(),
                SimpleAutoFarm.MATERIAL_CARD_ORE.get(),
                SimpleAutoFarm.MATERIAL_CARD_CROP.get(),
                SimpleAutoFarm.MATERIAL_CARD_TREE.get(),
                SimpleAutoFarm.MATERIAL_CARD_PLANT.get());

        Item[] upgrades = SimpleAutoFarm.ITEMS.getEntries().stream()
                .map(holder -> holder.get())
                .filter(item -> item instanceof UpgradeItem || item == SimpleAutoFarm.UPGRADE_BASE.get())
                .toArray(Item[]::new);
        event.registerItem(UPGRADE, upgrades);
    }
}
