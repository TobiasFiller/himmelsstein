package net.tobiasfiller.himmelsstein.core.utility;

/**
 * Aura colour and intensity per upgrade level.
 *
 * <p>Pure math without client classes, so it can be covered by GameTests on the server.</p>
 */
public final class UpgradeGlow {
    /** Wide outward light from +1, item mist from +5, hand aura from +10, lightning from +15 / +20. */
    public static final int WIDE_AURA_LEVEL = 1;
    public static final int ITEM_MIST_LEVEL = 5;
    public static final int HAND_AURA_LEVEL = 10;
    public static final int HAND_AURA_PEAK_LEVEL = 20;
    public static final int HANDLE_LIGHTNING_LEVEL = 15;
    public static final int BLADE_LIGHTNING_LEVEL = 20;

    /** Fixed band colour for +1..+6. */
    public static final int COLOR_WHITE = 0xF8F8FF;
    /** Fixed band colour for +7..+12. */
    public static final int COLOR_BLUE = 0x5555FF;
    /** Fixed band colour for +13..+18. */
    public static final int COLOR_VIOLET = 0xFF55FF;
    /** Fixed band colour for +19..+24. */
    public static final int COLOR_RED = 0xFF3333;
    /** Fixed band colour for +25..+30. */
    public static final int COLOR_GOLD = 0xFFD700;

    private static final float MIN_INTENSITY = 0.02F;
    private static final float MAX_INTENSITY = 0.20F;
    /** Intensity stops rising here and stays at {@link #MAX_INTENSITY} up to +30. */
    public static final int INTENSITY_PEAK_LEVEL = 15;

    private UpgradeGlow() {}

    /** RGB colour (0xRRGGBB) for the fixed level band; 0 for +0. */
    public static int color(int level) {
        int clamped = UpgradeHelper.clampLevel(level);
        if (clamped <= 0) {
            return 0;
        }
        if (clamped <= 6) {
            return COLOR_WHITE;
        }
        if (clamped <= 12) {
            return COLOR_BLUE;
        }
        if (clamped <= 18) {
            return COLOR_VIOLET;
        }
        if (clamped <= 24) {
            return COLOR_RED;
        }
        return COLOR_GOLD;
    }

    /** Rises evenly from 2% at +1 to 20% at +15, then stays at 20%; 0 for +0. */
    public static float intensity(int level) {
        int clamped = UpgradeHelper.clampLevel(level);
        if (clamped <= 0) {
            return 0.0F;
        }
        float rise = (Math.min(clamped, INTENSITY_PEAK_LEVEL) - 1) / (float) (INTENSITY_PEAK_LEVEL - 1);
        return MIN_INTENSITY + (MAX_INTENSITY - MIN_INTENSITY) * rise;
    }

    /** Linear 0..1 position of the level between +1 and +30, used for the aura width. */
    public static float progress(int level) {
        int clamped = UpgradeHelper.clampLevel(level);
        if (clamped <= 0) {
            return 0.0F;
        }
        return (clamped - 1) / (float) (UpgradeHelper.MAX_LEVEL - 1);
    }

    public static boolean hasWideAura(int level) {
        return UpgradeHelper.clampLevel(level) >= WIDE_AURA_LEVEL;
    }

    public static boolean hasItemMist(int level) {
        return UpgradeHelper.clampLevel(level) >= ITEM_MIST_LEVEL;
    }

    public static boolean hasHandAura(int level) {
        return UpgradeHelper.clampLevel(level) >= HAND_AURA_LEVEL;
    }

    /**
     * Linear 0..1 position of the level between +10 and +20, used for the hand aura size and
     * brightness. Stays at 1.0 from +20 to +30 so the aura does not keep growing.
     */
    public static float handAuraProgress(int level) {
        int clamped = UpgradeHelper.clampLevel(level);
        if (clamped <= HAND_AURA_LEVEL) {
            return 0.0F;
        }
        if (clamped >= HAND_AURA_PEAK_LEVEL) {
            return 1.0F;
        }
        return (clamped - HAND_AURA_LEVEL) / (float) (HAND_AURA_PEAK_LEVEL - HAND_AURA_LEVEL);
    }

    public static boolean hasHandleLightning(int level) {
        return UpgradeHelper.clampLevel(level) >= HANDLE_LIGHTNING_LEVEL;
    }

    public static boolean hasBladeLightning(int level) {
        return UpgradeHelper.clampLevel(level) >= BLADE_LIGHTNING_LEVEL;
    }
}
