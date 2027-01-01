package com.simpleautofarm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.serialization.MapCodec;
import com.simpleautofarm.SimpleAutoFarm;
import com.simpleautofarm.item.UpgradeItem;
import com.simpleautofarm.item.UpgradeType;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * 26.1.2 special-model renderer for the upgrade items: plain 2D pixel sprites sampled from
 * upgrade_atlas.png (128x32). Like vanilla item/generated, each layer is drawn as a north (-Z)
 * and a south (+Z) face 1/16 apart, both with correct outward normals and unmirrored UVs; the icon
 * layer sits slightly in front of the plate layer on both sides.
 */
@OnlyIn(Dist.CLIENT)
public final class UpgradeSpriteSpecialRenderer implements SpecialModelRenderer<ItemStack> {

    private static final Identifier TEX_ATLAS = SimpleAutoFarm.prefix("textures/item/upgrade_atlas.png");
    private static final int ATLAS_COLS = 8;
    private static final float TILE_U = 16.0F / 128.0F;
    private static final float TILE_V = 16.0F / 32.0F;
    private static final int TILE_PLATE_T1 = 0;
    private static final int TILE_PLATE_T2 = 1;
    private static final int TILE_CREATIVE = 4;
    private static final int TILE_ICON_SPEED = 5;
    private static final int TILE_ICON_EFFICIENCY = 6;
    private static final int TILE_ICON_YIELD = 7;
    private static final int TILE_ICON_MOTION = 8;
    private static final int TILE_ICON_FORTUNE = 9;
    private static final int TILE_UPGRADE_BASE = 10;
    private static final int TILE_ICON_SMELT = 11;

    private static final float Z_NORTH = 7.5F / 16.0F;
    private static final float Z_SOUTH = 8.5F / 16.0F;
    private static final float Z_EPS = 0.0005F;

    @Override
    public ItemStack extractArgument(ItemStack stack) {
        return stack;
    }

    @Override
    public void getExtents(Consumer<Vector3fc> output) {
        for (int xi = 0; xi < 2; xi++) {
            for (int yi = 0; yi < 2; yi++) {
                for (int zi = 0; zi < 2; zi++) {
                    output.accept(new Vector3f(xi, yi, zi == 0 ? 7.4F / 16.0F : 8.6F / 16.0F));
                }
            }
        }
    }

    @Override
    public void submit(ItemStack stack, PoseStack poseStack, SubmitNodeCollector collector, int lightCoords,
                       int overlayCoords, boolean hasFoil, int outlineColor) {
        int plateTile;
        int iconTile;
        if (stack.getItem() instanceof UpgradeItem item) {
            plateTile = plateTile(item);
            iconTile = iconTile(item);
        } else if (stack.getItem() == SimpleAutoFarm.UPGRADE_BASE.get()) {
            // crafting base material: a single tile
            plateTile = TILE_UPGRADE_BASE;
            iconTile = -1;
        } else {
            return;
        }
        final int plate = plateTile;
        final int icon = iconTile;
        collector.submitCustomGeometry(poseStack, RenderTypes.itemCutout(TEX_ATLAS), (pose, vc) -> {
            drawFlat(vc, pose, plate, 0, lightCoords, overlayCoords);
            if (icon >= 0) {
                drawFlat(vc, pose, icon, 1, lightCoords, overlayCoords);
            }
        });
    }

    /** Draws one atlas tile as a north (-Z) and a south (+Z) face, layer 1 slightly in front. */
    private static void drawFlat(VertexConsumer vc, PoseStack.Pose pose, int tile, int layer, int light, int overlay) {
        float u0 = tileU(tile);
        float v0 = tileV(tile);
        float u1 = u0 + TILE_U;
        float v1 = v0 + TILE_V;
        float zn = Z_NORTH - Z_EPS * layer;
        float zs = Z_SOUTH + Z_EPS * layer;
        // north face (-Z): viewed from -Z, screen-right is -X, so u decreases with x (reads unmirrored)
        vertex(vc, pose, 1.0F, 1.0F, zn, u0, v0, 0.0F, 0.0F, -1.0F, light, overlay);
        vertex(vc, pose, 1.0F, 0.0F, zn, u0, v1, 0.0F, 0.0F, -1.0F, light, overlay);
        vertex(vc, pose, 0.0F, 0.0F, zn, u1, v1, 0.0F, 0.0F, -1.0F, light, overlay);
        vertex(vc, pose, 0.0F, 1.0F, zn, u1, v0, 0.0F, 0.0F, -1.0F, light, overlay);
        // south face (+Z): GUI-visible side; u increases with x (reads unmirrored)
        vertex(vc, pose, 0.0F, 0.0F, zs, u0, v1, 0.0F, 0.0F, 1.0F, light, overlay);
        vertex(vc, pose, 1.0F, 0.0F, zs, u1, v1, 0.0F, 0.0F, 1.0F, light, overlay);
        vertex(vc, pose, 1.0F, 1.0F, zs, u1, v0, 0.0F, 0.0F, 1.0F, light, overlay);
        vertex(vc, pose, 0.0F, 1.0F, zs, u0, v0, 0.0F, 0.0F, 1.0F, light, overlay);
    }

    private static int plateTile(UpgradeItem item) {
        if (item.getType() == UpgradeType.CREATIVE) {
            return TILE_CREATIVE;
        }
        if (item.getType() == UpgradeType.SMELT) {
            // the automatic smelting card uses the tier-2 gold plate
            return TILE_PLATE_T2;
        }
        int tier = Math.max(1, Math.min(4, item.getTier()));
        return TILE_PLATE_T1 + (tier - 1);
    }

    /** Icon tile index, or -1 when the plate tile already contains the icon (creative). */
    private static int iconTile(UpgradeItem item) {
        return switch (item.getType()) {
            case SPEED -> TILE_ICON_SPEED;
            case EFFICIENCY -> TILE_ICON_EFFICIENCY;
            case YIELD -> TILE_ICON_YIELD;
            case MOTION -> TILE_ICON_MOTION;
            case FORTUNE -> TILE_ICON_FORTUNE;
            case CREATIVE -> -1;
            case SMELT -> TILE_ICON_SMELT;
        };
    }

    private static float tileU(int tile) {
        return (tile % ATLAS_COLS) * TILE_U;
    }

    private static float tileV(int tile) {
        return (tile / ATLAS_COLS) * TILE_V;
    }

    private static void vertex(VertexConsumer vc, PoseStack.Pose pose, float x, float y, float z, float u, float v,
                               float nx, float ny, float nz, int light, int overlay) {
        vc.addVertex(pose, x, y, z)
                .setColor(255, 255, 255, 255)
                .setUv(u, v)
                .setOverlay(overlay)
                .setLight(light)
                .setNormal(pose, nx, ny, nz);
    }

    /** Registered under {@code simpleautofarm:upgrade_sprite}. */
    public record Unbaked() implements SpecialModelRenderer.Unbaked<ItemStack> {
        public static final Unbaked INSTANCE = new Unbaked();
        public static final MapCodec<Unbaked> MAP_CODEC = MapCodec.unit(INSTANCE);

        @Override
        public MapCodec<Unbaked> type() {
            return MAP_CODEC;
        }

        @Override
        public @Nullable SpecialModelRenderer<ItemStack> bake(SpecialModelRenderer.BakingContext context) {
            return new UpgradeSpriteSpecialRenderer();
        }
    }
}
