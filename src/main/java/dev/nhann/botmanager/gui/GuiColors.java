package dev.nhann.botmanager.gui;

public final class GuiColors {
    public static final int BG = 0xFF0D0D0D;
    public static final int BG_LIGHT = 0xFF141414;
    public static final int BORDER = 0xFF1F1F1F;
    public static final int ACCENT = 0xFF00FF88;
    public static final int ACCENT_DIM = 0x3300FF88;
    public static final int TEXT = 0xFFE0E0E0;
    public static final int TEXT_MUTED = 0xFF555555;
    public static final int SUCCESS = 0xFF00CC66;
    public static final int WARNING = 0xFFFFAA00;
    public static final int ERROR = 0xFFFF4444;

    private GuiColors() {
    }

    public static float accentRedF() {
        return channel(ACCENT, 16);
    }

    public static float accentGreenF() {
        return channel(ACCENT, 8);
    }

    public static float accentBlueF() {
        return channel(ACCENT, 0);
    }

    public static float mutedTextRedF() {
        return channel(TEXT_MUTED, 16);
    }

    public static float mutedTextGreenF() {
        return channel(TEXT_MUTED, 8);
    }

    public static float mutedTextBlueF() {
        return channel(TEXT_MUTED, 0);
    }

    private static float channel(int color, int shift) {
        return ((color >> shift) & 0xFF) / 255.0F;
    }
}

