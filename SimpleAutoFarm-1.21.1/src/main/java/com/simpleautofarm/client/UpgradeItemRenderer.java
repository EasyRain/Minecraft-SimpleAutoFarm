package com.simpleautofarm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.simpleautofarm.SimpleAutoFarm;
import com.simpleautofarm.item.UpgradeItem;
import com.simpleautofarm.item.UpgradeType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 1.21.1 renderer for the upgrade items: plain 2D pixel sprites sampled from the upgrade atlas
 * (upgrade_atlas.png, 128x32). Like vanilla item/generated, each layer is drawn as a north (-Z)
 * and a south (+Z) face 1/16 apart, both with correct outward normals and unmirrored UVs; the icon
 * layer sits slightly in front of the plate layer on both sides.
 */
@OnlyIn(Dist.CLIENT)
public final class UpgradeItemRenderer extends BlockEntityWithoutLevelRenderer {

    private static final ResourceLocation TEX_ATLAS = SimpleAutoFarm.prefix("textures/item/upgrade_atlas.png");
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

    private static UpgradeItemRenderer instance;

    private UpgradeItemRenderer() {
        super(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels());
    }

    public static UpgradeItemRenderer get() {
        if (instance == null) {
            instance = new UpgradeItemRenderer();
        }
        return instance;
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack poseStack,
                             MultiBufferSource buffer, int packedLight, int packedOverlay) {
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
        PoseStack.Pose pose = poseStack.last();
        VertexConsumer vc = buffer.getBuffer(RenderType.entityCutoutNoCull(TEX_ATLAS));
        drawFlat(vc, pose, plateTile, 0, packedLight, packedOverlay);
        if (iconTile >= 0) {
            drawFlat(vc, pose, iconTile, 1, packedLight, packedOverlay);
        }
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
}
