package dev.rikumi.flymemod;

import android.graphics.RuntimeShader;

/**
 * ColorOS 17 contour + inner-shadow parameter center.
 * Pixel-calibrated directly against ColorOS 17 (PKT110) dark-mode control center & notification
 * luminance profiles:
 * - Top rim: ~4px crisp highlight (~+24/255 on dark tiles -> alpha ~0.115)
 * - Bottom rim: ~5px highlight (~+21/255 -> alpha ~0.115) + soft 20px bottom inner glow (~+17/255 -> ~0.08)
 * - Left/right mid-edges: cleanly faded to near-zero (~+2/255) via distanceAll * 0.48 cutoff.
 */
final class ContourInnerLight {
    static final int SCENE_TILE = 0;
    static final int SCENE_SLIDER = 1;
    static final int SCENE_NOTIFICATION = 2;
    static final int SCENE_LAUNCHER_CARD = 3;
    static final int SCENE_LAUNCHER_ICON = 4;

    private static volatile boolean controlCenterLiquidGlass;
    private static volatile boolean notificationLiquidGlass;

    private ContourInnerLight() {}

    static void setControlCenterLiquidGlass(boolean enabled) {
        controlCenterLiquidGlass = enabled;
    }

    static void setNotificationLiquidGlass(boolean enabled) {
        notificationLiquidGlass = enabled;
    }

    static boolean isLiquidGlassForScene(int scene) {
        return switch (scene) {
            case SCENE_TILE, SCENE_SLIDER -> controlCenterLiquidGlass;
            case SCENE_NOTIFICATION -> notificationLiquidGlass;
            default -> false;
        };
    }

    static float cardMaskDepth(float density) {
        // Covers max(solid + fade) (~5.1 * unit ~= 1.75dp) with comfortable headroom.
        return Math.max(1f, density) * 2.2f;
    }

    static float unit(float density) {
        return Math.max(1f, density) * 0.34f;
    }

    static void configure(RuntimeShader shader, float density, boolean night, int scene,
                          float[] edgeScratch, float[] shadowScratch) {
        float u = unit(density);
        float[] edge = edgeScratch != null && edgeScratch.length == 16 ? edgeScratch : new float[16];
        float[] shadow = shadowScratch != null && shadowScratch.length == 16 ? shadowScratch : new float[16];
        fillEdge(edge, u, night, scene);
        fillShadow(shadow, u, night, scene);
        shader.setFloatUniform("u_edgeArray", edge);
        shader.setFloatUniform("u_shadowArray", shadow);
        shader.setFloatUniform("u_liquidGlass", isLiquidGlassForScene(scene) ? 1.0f : 0.0f);
    }

    static void fillEdge(float[] out, float u, boolean night, int scene) {
        out[0] = 1.0f;
        out[1] = 1.0f;
        out[2] = 1.0f;
        switch (scene) {
            case SCENE_NOTIFICATION -> {
                // PKT110 notification: ultra-crisp ~3px top/bottom rim, sides fade cleanly to 0 before 0.50
                packEdge(out, 1.1f * u, 2.5f * u, 1.2f * u, 3.0f * u,
                        night ? 0.125f : 0.24f, night ? 0.135f : 0.24f,
                        0.26f, 0.22f, 0.26f, 0.22f, 0.0f, 3.0f, 0.72f);
            }
            case SCENE_LAUNCHER_CARD -> {
                packEdge(out, 1.2f * u, 3.2f * u, 1.3f * u, 3.6f * u,
                        night ? 0.12f : 0.22f, night ? 0.13f : 0.22f,
                        0.16f, 0.30f, 0.16f, 0.30f, 0.0f, 2.8f, 0.68f);
            }
            case SCENE_LAUNCHER_ICON -> {
                packEdge(out, 0.9f * u, 2.2f * u, 1.0f * u, 2.5f * u,
                        night ? 0.16f : 0.30f, night ? 0.16f : 0.28f,
                        0.12f, 0.34f, 0.12f, 0.34f, 0.0f, 3.0f, 0.68f);
            }
            case SCENE_SLIDER -> {
                // PKT110 tall slider: top rim ~4px (+23), subtle side falloff, bottom rim balanced
                packEdge(out, 1.2f * u, 3.2f * u, 1.3f * u, 3.6f * u,
                        night ? 0.115f : 0.20f, night ? 0.12f : 0.20f,
                        0.10f, 0.30f, 0.10f, 0.30f, 0.0f, 2.8f, 0.70f);
            }
            case SCENE_TILE -> {
                // PKT110 2x1 & circle tiles: top +24 (4px), bottom +21 edge + +17 inner glow = +38, sides ~+2
                packEdge(out, 1.2f * u, 3.4f * u, 1.3f * u, 3.8f * u,
                        night ? 0.115f : 0.21f, night ? 0.125f : 0.22f,
                        0.18f, 0.28f, 0.18f, 0.28f, 0.0f, 2.8f, 0.70f);
            }
            default -> {
                packEdge(out, 1.2f * u, 3.4f * u, 1.3f * u, 3.8f * u,
                        night ? 0.115f : 0.21f, night ? 0.125f : 0.22f,
                        0.18f, 0.28f, 0.18f, 0.28f, 0.0f, 2.8f, 0.70f);
            }
        }
    }

    static void fillShadow(float[] out, float u, boolean night, int scene) {
        out[0] = 1.0f;
        out[1] = 1.0f;
        out[2] = 1.0f;
        switch (scene) {
            case SCENE_SLIDER -> {
                packShadow(out,
                        night ? 0.065f : 0.11f, 0.0f, 0.0f,
                        38.0f * u, 0.0f, 65.0f * u, 1.3f, 1.3f, 12.0f, 0.55f,
                        6.0f * u, 16.0f, 0.3f);
            }
            case SCENE_NOTIFICATION -> {
                // PKT110 notification: very subtle bottom inner glow
                packShadow(out,
                        night ? 0.055f : 0.10f, 0.0f, night ? 0.008f : 0.018f,
                        34.0f * u, 0.0f, 28.0f * u, 1.22f, 1.22f, 12.0f, 0.50f,
                        14.0f * u, 12.0f, 0.45f);
            }
            case SCENE_LAUNCHER_CARD -> {
                packShadow(out,
                        night ? 0.065f : 0.10f, 0.0f, night ? 0.01f : 0.02f,
                        30.0f * u, 0.0f, 55.0f * u, 1.2f, 1.7f, 10.0f, 0.50f,
                        9.0f * u, 4.0f, 0.50f);
            }
            case SCENE_LAUNCHER_ICON -> {
                packShadow(out,
                        night ? 0.06f : 0.10f, 0.0f, night ? 0.01f : 0.02f,
                        22.0f * u, 0.0f, 24.0f * u, 1.2f, 1.5f, 10.0f, 0.50f,
                        6.0f * u, 4.0f, 0.50f);
            }
            case SCENE_TILE -> {
                // PKT110 2x1 bottom tail: +15@5px -> +7@10px -> +4@15px -> +3@19px
                packShadow(out,
                        night ? 0.085f : 0.13f, 0.0f, 0.0f,
                        38.0f * u, 0.0f, (night ? 26.0f : 34.0f) * u, 1.3f, 1.3f, 10.0f, 0.55f,
                        6.0f * u, 16.0f, 0.3f);
            }
            default -> {
                packShadow(out,
                        night ? 0.085f : 0.13f, 0.0f, 0.0f,
                        38.0f * u, 0.0f, (night ? 26.0f : 34.0f) * u, 1.3f, 1.3f, 10.0f, 0.55f,
                        6.0f * u, 16.0f, 0.3f);
            }
        }
    }

    private static void packEdge(float[] out, float nearSolid, float nearFade, float farSolid, float farFade,
                                 float alphaNear, float alphaFar,
                                 float transNearSolid, float transNearFade,
                                 float transFarSolid, float transFarFade,
                                 float angle, float pow, float mix) {
        out[3] = nearSolid;
        out[4] = nearSolid + nearFade;
        out[5] = farSolid;
        out[6] = farSolid + farFade;
        out[7] = alphaNear;
        out[8] = alphaFar;
        out[9] = transNearSolid;
        out[10] = transNearSolid + transNearFade;
        out[11] = transFarSolid;
        out[12] = transFarSolid + transFarFade;
        out[13] = angle;
        out[14] = pow;
        out[15] = mix;
    }

    private static void packShadow(float[] out, float offsetMaxAlpha, float offsetMinAlpha, float noOffsetAlpha,
                                   float offsetRange, float offsetX, float offsetY,
                                   float scaleX, float scaleY, float offsetPow, float offsetMix,
                                   float noOffsetRange, float noOffsetPow, float noOffsetMix) {
        out[3] = offsetMaxAlpha;
        out[4] = offsetMinAlpha;
        out[5] = noOffsetAlpha;
        out[6] = offsetRange;
        out[7] = offsetX;
        out[8] = offsetY;
        out[9] = scaleX;
        out[10] = scaleY;
        out[11] = offsetPow;
        out[12] = offsetMix;
        out[13] = noOffsetRange;
        out[14] = noOffsetPow;
        out[15] = noOffsetMix;
    }
}
