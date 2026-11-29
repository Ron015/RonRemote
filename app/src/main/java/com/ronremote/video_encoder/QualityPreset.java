package com.ronremote.video_encoder;

/**
 * Standard RonRemote streaming quality presets and adaptive configuration parameters.
 */
public enum QualityPreset {
    LOW("Low", 480, 15, 1_200_000),
    BALANCED("Balanced", 720, 30, 3_000_000),
    HIGH("High", 1080, 30, 6_000_000),
    ULTRA("Ultra", 0, 60, 12_000_000); // 0 = device native maximum

    public final String label;
    public final int shortEdgePx;
    public final int targetFps;
    public final int defaultBitrateBps;

    QualityPreset(String label, int shortEdgePx, int targetFps, int defaultBitrateBps) {
        this.label = label;
        this.shortEdgePx = shortEdgePx;
        this.targetFps = targetFps;
        this.defaultBitrateBps = defaultBitrateBps;
    }

    public static class StreamConfig {
        public QualityPreset preset = BALANCED;
        public int customWidth;
        public int customHeight;
        public int fps;
        public int bitrateBps;
        public boolean adaptiveQualityEnabled = true;

        public StreamConfig(QualityPreset preset, int deviceWidth, int deviceHeight) {
            applyPreset(preset, deviceWidth, deviceHeight);
        }

        public void applyPreset(QualityPreset preset, int deviceWidth, int deviceHeight) {
            this.preset = preset;
            this.fps = preset.targetFps;
            this.bitrateBps = preset.defaultBitrateBps;
            if (preset == ULTRA || preset.shortEdgePx <= 0) {
                this.customWidth = align16(deviceWidth);
                this.customHeight = align16(deviceHeight);
            } else {
                float aspect = (float) deviceHeight / Math.max(1, deviceWidth);
                if (deviceWidth <= deviceHeight) {
                    this.customWidth = align16(Math.min(deviceWidth, preset.shortEdgePx));
                    this.customHeight = align16(Math.round(this.customWidth * aspect));
                } else {
                    this.customHeight = align16(Math.min(deviceHeight, preset.shortEdgePx));
                    this.customWidth = align16(Math.round(this.customHeight / Math.max(0.1f, aspect)));
                }
            }
        }

        private static int align16(int value) {
            return Math.max(16, (value / 16) * 16);
        }
    }
}
