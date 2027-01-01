package com.simpleautofarm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.simpleautofarm.SimpleAutoFarm;
import com.simpleautofarm.item.EntityCardItem;
import com.simpleautofarm.item.MaterialCardItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 26.1.2 special-model renderer for the SimpleAutoFarm entity cards.
 *
 * <p>The card items are back to the original 16x16 pixel sprites (item/generated) outside the
 * hand. The item definition only selects this special model in first/third-person hand contexts:
 * there the card is drawn as a sharp-cornered 10x12 portrait 3D card with the engraved
 * bound-card text (name, progress numbers, status dot and bottom progress bar), sampled from the
 * low-resolution pixel atlas card_pixel_atlas.png (the same 16x16 front art's 10x12 card region,
 * matching pixel back, border-colour rim).
 *
 * <p>Geometry is submitted as QUADS in 0..1 model-space coordinates (the pose already contains
 * the display transform and translate(-0.5,-0.5,-0.5)).
 */
@OnlyIn(Dist.CLIENT)
public final class CardSpecialRenderer implements SpecialModelRenderer<ItemStack> {

    private static final Identifier TEX_ATLAS = SimpleAutoFarm.prefix("textures/item/card_pixel_atlas.png");
    /** GUI atlas for the non-held 2D pixel sprite: 64x32 = 4 columns x 2 rows of 16x16 tiles. */
    private static final Identifier TEX_GUI_ATLAS = SimpleAutoFarm.prefix("textures/item/card_gui_atlas.png");
    private static final int GUI_COLS = 4;
    private static final float GUI_TILE_U = 16.0F / 64.0F;
    private static final float GUI_TILE_V = 16.0F / 32.0F;

    // Pixel atlas: 128x64 = 8 columns x 4 rows of 16x16 tiles (held textures).
    //   row 0: fronts bound/animal/monster/boss/ore/crop/tree/plant (0..7)
    //   row 1: backs (8..15)   row 2: sides (16..23)   row 3: white (24)
    private static final int ATLAS_COLS = 8;
    private static final float TILE_U = 16.0F / 128.0F;
    private static final float TILE_V = 16.0F / 64.0F;
    private static final int FRONT_BOUND = 0;
    private static final int BACK_BOUND = 8;
    private static final int SIDE_BOUND = 16;
    private static final int WHITE = 24;

    /** Sharp-cornered card outline in model units: 10 wide (x 3..13) x 12 tall (y 2..14), CCW. */
    private static final float[][] CORNERS = {
            {3.0F, 2.0F},
            {13.0F, 2.0F},
            {13.0F, 14.0F},
            {3.0F, 14.0F},
    };

    // 0..1 model-space coordinates: the pose passed into submit() already contains the item display
    // transform plus ItemTransform.apply's translate(-0.5,-0.5,-0.5), so vertices must stay in the
    // same corner-origin 0..1 space a baked model uses (centre is 0.5, not 0).
    private static final float Z_FRONT = 7.78F / 16.0F;
    private static final float Z_BACK = 8.22F / 16.0F;
    private static final float Z_BAR = Z_FRONT - 0.0005F;
    private static final float Z_TEXT = Z_FRONT - 0.0014F;

    // Held-text layout in model units (card: x 3..13, y 2..14):
    //   title bar highlight: x 6..10, y 10..11; cleared art window: x 5..11, y 5..10.
    // Font scales are model units per font pixel and identical on both axes (no stretching).
    private static final float TITLE_CENTER_X = 8.0F;
    private static final float TITLE_CENTER_Y = 10.5F;
    private static final float TITLE_FONT = 0.105F;
    private static final float TITLE_MAX_WIDTH = 5.6F;
    private static final float TITLE_MIN_FONT = 0.040F;
    // Cleared 5-row window (model y 5..10, 1 model unit per row):
    //   rows 1..3 = entity name (wraps, max 3 lines), next row = numeric progress, row 5 = bar.
    private static final float TEXT_MAX_WIDTH = 5.6F;
    private static final float NAME_FONT = 0.085F;
    private static final float NUMBER_FONT = 0.080F;
    private static final float UNBOUND_FONT = 0.085F;
    private static final float DOT_SIZE = 0.4F;
    private static final float DOT_GAP = 0.2F;
    private static final float BAR_X0 = 5.5F;
    private static final float BAR_X1 = 10.5F;
    private static final float BAR_Y0 = 5.15F;
    private static final float BAR_Y1 = 5.85F;
    private static final float BAR_BORDER = 0.1F;
    /** Dark title on the light highlight bar (no shadow). */
    private static final int TITLE_COLOR = 0xFF14232B;
    /** Bright extra text on the dark cleared window (name lines, numbers, unbound). */
    private static final int SUBTITLE_COLOR = 0xFFF2F8FF;

    private static final int COLOR_TRACK = 0x343E4B;
    private static final int COLOR_BAR_BORDER = 0x0E141B;
    private static final int COLOR_PROGRESS = 0xF0AC3E;
    private static final int COLOR_DONE = 0x56BE78;

    private final boolean held;

    public CardSpecialRenderer(boolean held) {
        this.held = held;
    }

    @Override
    public ItemStack extractArgument(ItemStack stack) {
        return stack;
    }

    @Override
    public void getExtents(Consumer<Vector3fc> output) {
        for (int xi = 0; xi < 2; xi++) {
            for (int yi = 0; yi < 2; yi++) {
                for (int zi = 0; zi < 2; zi++) {
                    output.accept(new Vector3f(
                            xi == 0 ? 3.0F / 16.0F : 13.0F / 16.0F,
                            yi == 0 ? 2.0F / 16.0F : 14.0F / 16.0F,
                            zi == 0 ? 7.78F / 16.0F : 8.22F / 16.0F));
                }
            }
        }
    }

    @Override
    public void submit(ItemStack stack, PoseStack poseStack, SubmitNodeCollector collector, int lightCoords,
                       int overlayCoords, boolean hasFoil, int outlineColor) {
        if (!this.held) {
            renderFlatSprite(stack, poseStack, collector, lightCoords, overlayCoords);
            return;
        }
        renderCard(collector, poseStack, stack, lightCoords, overlayCoords);
        renderHeldContent(stack, poseStack, collector, lightCoords);
    }

    // ------------------------------------------------------------------ mesh

    /** Non-held contexts: plain 2D pixel item sprite from the GUI atlas (front & back quads). */
    private static void renderFlatSprite(ItemStack stack, PoseStack poseStack, SubmitNodeCollector collector,
                                         int light, int overlay) {
        int kind = kindIndex(stack);
        float u0 = (kind % GUI_COLS) * GUI_TILE_U;
        float v0 = (kind / GUI_COLS) * GUI_TILE_V;
        float u1 = u0 + GUI_TILE_U;
        float v1 = v0 + GUI_TILE_V;
        collector.submitCustomGeometry(poseStack, RenderTypes.itemCutout(TEX_GUI_ATLAS), (pose, vc) -> {
            // front (-Z): top-left -> bottom-left -> bottom-right -> top-right
            vertex(vc, pose, 1.0F, 1.0F, 0.5F, u0, v0, 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, 1.0F, 0.0F, 0.5F, u0, v1, 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, 0.0F, 0.0F, 0.5F, u1, v1, 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, 0.0F, 1.0F, 0.5F, u1, v0, 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            // back (+Z, mirrored): bottom-left -> bottom-right -> top-right -> top-left
            vertex(vc, pose, 0.0F, 0.0F, 0.5F, u1, v1, 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, 1.0F, 0.0F, 0.5F, u0, v1, 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, 1.0F, 1.0F, 0.5F, u0, v0, 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, 0.0F, 1.0F, 0.5F, u1, v0, 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
        });
    }

    private static void renderCard(SubmitNodeCollector collector, PoseStack poseStack, ItemStack stack,
                                   int light, int overlay) {
        int kind = kindIndex(stack);
        int frontTile = FRONT_BOUND + kind;
        int backTile = BACK_BOUND + kind;
        int sideTile = SIDE_BOUND + kind;
        float sideU = tileU(sideTile) + 0.5F * TILE_U;
        float sideV = tileV(sideTile) + 0.5F * TILE_V;
        float xMax = px(CORNERS[1][0]);
        float xMin = px(CORNERS[0][0]);
        float yMin = py(CORNERS[0][1]);
        float yMax = py(CORNERS[2][1]);

        // All faces sample one atlas via one render type: a single submission keeps the draw order
        // (front/back/rim) deterministic.
        collector.submitCustomGeometry(poseStack, RenderTypes.itemCutout(TEX_ATLAS), (pose, vc) -> {
            // front quad (normal -Z: top-left, bottom-left, bottom-right, top-right)
            vertex(vc, pose, xMax, yMax, Z_FRONT, artU(frontTile, 0.0F), artV(frontTile, 0.0F), 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, xMax, yMin, Z_FRONT, artU(frontTile, 0.0F), artV(frontTile, 1.0F), 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, xMin, yMin, Z_FRONT, artU(frontTile, 1.0F), artV(frontTile, 1.0F), 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, xMin, yMax, Z_FRONT, artU(frontTile, 1.0F), artV(frontTile, 0.0F), 0.0F, 0.0F, -1.0F, light, overlay, 255, 255, 255);
            // back quad (normal +Z: bottom-left, bottom-right, top-right, top-left)
            vertex(vc, pose, xMin, yMin, Z_BACK, artU(backTile, 0.0F), artV(backTile, 1.0F), 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, xMax, yMin, Z_BACK, artU(backTile, 1.0F), artV(backTile, 1.0F), 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, xMax, yMax, Z_BACK, artU(backTile, 1.0F), artV(backTile, 0.0F), 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
            vertex(vc, pose, xMin, yMax, Z_BACK, artU(backTile, 0.0F), artV(backTile, 0.0F), 0.0F, 0.0F, 1.0F, light, overlay, 255, 255, 255);
            for (int i = 0; i < 4; i++) {
                float[] p0 = CORNERS[i];
                float[] p1 = CORNERS[(i + 1) % 4];
                float dx = p1[0] - p0[0];
                float dy = p1[1] - p0[1];
                float len = (float) Math.sqrt(dx * dx + dy * dy);
                if (len < 1.0E-5F) {
                    continue;
                }
                float nx = dy / len;
                float ny = -dx / len;
                float x0 = px(p0[0]), y0 = py(p0[1]);
                float x1 = px(p1[0]), y1 = py(p1[1]);
                vertex(vc, pose, x0, y0, Z_FRONT, sideU, sideV, nx, ny, 0.0F, light, overlay, 255, 255, 255);
                vertex(vc, pose, x1, y1, Z_FRONT, sideU, sideV, nx, ny, 0.0F, light, overlay, 255, 255, 255);
                vertex(vc, pose, x1, y1, Z_BACK, sideU, sideV, nx, ny, 0.0F, light, overlay, 255, 255, 255);
                vertex(vc, pose, x0, y0, Z_BACK, sideU, sideV, nx, ny, 0.0F, light, overlay, 255, 255, 255);
            }
        });
    }

    /** 0..3 = bound/animal/monster/boss; 4..7 = ore/crop/tree/plant material cards. */
    private static int kindIndex(ItemStack stack) {
        if (stack.getItem() instanceof EntityCardItem) {
            EntityCardItem.CardKind kind = EntityCardItem.kindOf(stack);
            if (kind == EntityCardItem.CardKind.ANIMAL) {
                return 1;
            }
            if (kind == EntityCardItem.CardKind.MONSTER) {
                return 2;
            }
            if (kind == EntityCardItem.CardKind.BOSS) {
                return 3;
            }
        }
        if (stack.getItem() instanceof MaterialCardItem) {
            MaterialCardItem.Kind kind = MaterialCardItem.kindOf(stack);
            if (kind == MaterialCardItem.Kind.ORE) {
                return 4;
            }
            if (kind == MaterialCardItem.Kind.CROP) {
                return 5;
            }
            if (kind == MaterialCardItem.Kind.TREE) {
                return 6;
            }
            if (kind == MaterialCardItem.Kind.PLANT) {
                return 7;
            }
        }
        return 0;
    }

    private static float tileU(int tile) {
        return (tile % ATLAS_COLS) * TILE_U;
    }

    private static float tileV(int tile) {
        return (tile / ATLAS_COLS) * TILE_V;
    }

    /** Atlas U for a point of the card art: the 10x12 card region at x 3..12, y 2..13 of the 16x16 tile. */
    private static float artU(int tile, float u01) {
        return tileU(tile) + ((3.0F + u01 * 10.0F) / 16.0F) * TILE_U;
    }

    private static float artV(int tile, float v01) {
        return tileV(tile) + ((2.0F + v01 * 12.0F) / 16.0F) * TILE_V;
    }

    private static float px(float modelX) {
        return modelX / 16.0F;
    }

    private static float py(float modelY) {
        return modelY / 16.0F;
    }

    private static float frontU(float modelX) {
        return (15.0F - modelX) / 14.0F;
    }

    private static float backU(float modelX) {
        return (modelX - 1.0F) / 14.0F;
    }

    private static float texV(float modelY) {
        return (12.5F - modelY) / 9.0F;
    }

    private static void vertex(VertexConsumer vc, PoseStack.Pose pose, float x, float y, float z, float u, float v,
                               float nx, float ny, float nz, int light, int overlay, int r, int g, int b) {
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, 255)
                .setUv(u, v)
                .setOverlay(overlay)
                .setLight(light)
                .setNormal(pose, nx, ny, nz);
    }

    // ------------------------------------------------------------------ held content

    private static void renderHeldContent(ItemStack stack, PoseStack poseStack, SubmitNodeCollector collector, int light) {
        Font font = Minecraft.getInstance().font;
        // Auto-fit: keep TITLE_FONT when the title fits the inner card width, otherwise shrink the
        // font proportionally (only truncate if it would drop below TITLE_MIN_FONT).
        String title = stack.getHoverName().getString();
        float titleFont = TITLE_FONT;
        int titlePx = font.width(title);
        if (titlePx * titleFont > TITLE_MAX_WIDTH) {
            titleFont = TITLE_MAX_WIDTH / titlePx;
            if (titleFont < TITLE_MIN_FONT) {
                titleFont = TITLE_MIN_FONT;
                title = font.plainSubstrByWidth(title, (int) (TITLE_MAX_WIDTH / titleFont));
                titlePx = font.width(title);
            }
        }
        // title: horizontally centred on the card and vertically centred on the highlight bar
        float titleWidth = titlePx * titleFont;
        submitText(collector, poseStack, title, TITLE_CENTER_X + titleWidth / 2.0F,
                TITLE_CENTER_Y + 4.0F * titleFont, titleFont, TITLE_COLOR, light);

        // Random category cards (animal / monster / boss) only show their title; the gem stays.
        boolean entity = stack.getItem() instanceof EntityCardItem;
        EntityCardItem.CardKind kind = entity ? EntityCardItem.kindOf(stack) : null;
        if (!entity || (kind != null && kind != EntityCardItem.CardKind.BOUND)) {
            return;
        }

        Identifier boundId = EntityCardItem.getBoundTypeId(stack);
        int required = EntityCardItem.getRequired(stack);
        if (boundId == null || required <= 0) {
            // Unbound: show "未绑定" (or its localized text) centred in the cleared window.
            String unbound = Component.translatable("card.simpleautofarm.unbound").getString();
            float w = font.width(unbound) * UNBOUND_FONT;
            submitText(collector, poseStack, unbound, TITLE_CENTER_X + w / 2.0F, 7.5F + 4.0F * UNBOUND_FONT,
                    UNBOUND_FONT, SUBTITLE_COLOR, light);
            return;
        }

        // Bound: entity name on rows 1..3 (wraps, max 3 lines; excess truncated).
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(boundId).orElse(null);
        String name = type != null ? type.getDescription().getString() : boundId.toString();
        List<String> lines = wrapText(font, name, (int) (TEXT_MAX_WIDTH / NAME_FONT), 3);
        for (int i = 0; i < lines.size(); i++) {
            float cy = 9.5F - i;
            float w = font.width(lines.get(i)) * NAME_FONT;
            submitText(collector, poseStack, lines.get(i), TITLE_CENTER_X + w / 2.0F, cy + 4.0F * NAME_FONT,
                    NAME_FONT, SUBTITLE_COLOR, light);
        }

        // Numeric progress on the row right after the name lines (row 2..4); bar fixed at row 5.
        int kills = EntityCardItem.getKills(stack);
        final float fraction = Math.max(0.0F, Math.min(1.0F, kills / (float) required));
        final int accent = kills >= required ? COLOR_DONE : COLOR_PROGRESS;
        final float numberCy = 9.5F - lines.size();
        final String subtitle = kills + " / " + required;
        final float subWidth = font.width(subtitle) * NUMBER_FONT;
        final float groupWidth = DOT_SIZE + DOT_GAP + subWidth;
        final float groupLeft = TITLE_CENTER_X + groupWidth / 2.0F;
        final float dotCx = groupLeft - DOT_SIZE / 2.0F;
        final float bx0 = Math.min(BAR_X0, BAR_X1);
        final float bx1 = Math.max(BAR_X0, BAR_X1);
        final float by0 = Math.min(BAR_Y0, BAR_Y1);
        final float by1 = Math.max(BAR_Y0, BAR_Y1);
        final float fill = (bx1 - bx0) * fraction;
        collector.submitCustomGeometry(poseStack, RenderTypes.itemCutout(TEX_ATLAS), (pose, vc) -> {
            rect(vc, pose, bx0 - BAR_BORDER, by0 - BAR_BORDER, bx1 + BAR_BORDER, by1 + BAR_BORDER, Z_BAR, COLOR_BAR_BORDER, light);
            rect(vc, pose, bx0, by0, bx1, by1, Z_BAR - 0.00008F, COLOR_TRACK, light);
            if (fraction > 0.0F) {
                rect(vc, pose, bx1 - fill, by0, bx1, by1, Z_BAR - 0.00016F, accent, light);
            }
            rect(vc, pose, dotCx - DOT_SIZE / 2.0F, numberCy - DOT_SIZE / 2.0F,
                    dotCx + DOT_SIZE / 2.0F, numberCy + DOT_SIZE / 2.0F, Z_BAR - 0.00024F, accent, light);
        });
        submitText(collector, poseStack, subtitle, groupLeft - DOT_SIZE - DOT_GAP, numberCy + 4.0F * NUMBER_FONT,
                NUMBER_FONT, SUBTITLE_COLOR, light);
    }

    /** Greedy word/char wrap to maxWidthPx; truncates whatever does not fit in maxLines. */
    private static List<String> wrapText(Font font, String text, int maxWidthPx, int maxLines) {
        List<String> lines = new ArrayList<>();
        String rest = text.trim();
        while (!rest.isEmpty() && lines.size() < maxLines) {
            String fit = font.plainSubstrByWidth(rest, maxWidthPx);
            int cut = fit.length();
            if (cut <= 0) {
                cut = 1;
            }
            if (cut < rest.length() && rest.charAt(cut) != ' ' && rest.charAt(cut - 1) != ' ') {
                int sp = fit.lastIndexOf(' ');
                if (sp > 0) {
                    cut = sp;
                }
            }
            String line = rest.substring(0, cut).trim();
            if (!line.isEmpty()) {
                lines.add(line);
            }
            rest = rest.substring(cut).trim();
        }
        return lines;
    }

    /** Submits text with its top-left at model (xLeft, yTop); fontPx is model units per font pixel. */
    private static void submitText(SubmitNodeCollector collector, PoseStack poseStack, String text, float xLeft, float yTop,
                                   float fontPx, int color, int light) {
        poseStack.pushPose();
        poseStack.translate(xLeft / 16.0F, yTop / 16.0F, Z_TEXT);
        poseStack.scale(-fontPx / 16.0F, -fontPx / 16.0F, fontPx / 16.0F);
        collector.submitText(poseStack, 0.0F, 0.0F, Component.literal(text).getVisualOrderText(), false,
                Font.DisplayMode.NORMAL, light, color, 0, 0);
        poseStack.popPose();
    }

    private static void rect(VertexConsumer vc, PoseStack.Pose pose, float u0, float v0, float u1, float v1,
                             float z, int rgb, int light) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        float wu = tileU(WHITE) + 0.5F * TILE_U;
        float wv = tileV(WHITE) + 0.5F * TILE_V;
        float xa = Math.max(u0, u1) / 16.0F;   // screen-left edge (model +X)
        float xb = Math.min(u0, u1) / 16.0F;   // screen-right edge
        float ya = Math.max(v0, v1) / 16.0F;   // top edge
        float yb = Math.min(v0, v1) / 16.0F;   // bottom edge
        // QUADS mode, wind so the quad faces -Z (top-left, bottom-left, bottom-right, top-right)
        vertex(vc, pose, xa, ya, z, wu, wv, 0.0F, 0.0F, -1.0F, light, 0, r, g, b);
        vertex(vc, pose, xa, yb, z, wu, wv, 0.0F, 0.0F, -1.0F, light, 0, r, g, b);
        vertex(vc, pose, xb, yb, z, wu, wv, 0.0F, 0.0F, -1.0F, light, 0, r, g, b);
        vertex(vc, pose, xb, ya, z, wu, wv, 0.0F, 0.0F, -1.0F, light, 0, r, g, b);
    }

    /**
     * Registered under {@code simpleautofarm:card}. The item definition only selects this special
     * model (with {@code held: true}) in first/third-person hand contexts; everywhere else the
     * plain 16x16 pixel item model is used.
     */
    public record Unbaked(boolean held) implements SpecialModelRenderer.Unbaked<ItemStack> {
        public static final MapCodec<Unbaked> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.BOOL.optionalFieldOf("held", false).forGetter(Unbaked::held)
        ).apply(i, Unbaked::new));

        @Override
        public MapCodec<Unbaked> type() {
            return MAP_CODEC;
        }

        @Override
        public @Nullable SpecialModelRenderer<ItemStack> bake(SpecialModelRenderer.BakingContext context) {
            return new CardSpecialRenderer(held);
        }
    }
}
