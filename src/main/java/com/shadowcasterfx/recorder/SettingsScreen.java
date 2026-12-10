package com.shadowcasterfx.recorder;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.text.Text;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Recorder settings: FPS, resolution, bitrate (picture quality) and folder. */
public class SettingsScreen extends Screen {
    private static final int[] HEIGHTS = {120, 144, 240, 360, 480, 720, 1080};

    private final Screen parent;

    public SettingsScreen(Screen parent) {
        super(Text.literal("Recorder settings"));
        this.parent = parent;
    }

    private static final class IntSlider extends SliderWidget {
        private final int min;
        private final int max;
        private final IntFunction<Text> label;
        private final IntConsumer onChange;

        IntSlider(int x, int y, int w, int h, int min, int max, int value, IntFunction<Text> label, IntConsumer onChange) {
            super(x, y, w, h, Text.empty(), (double) (value - min) / (double) (max - min));
            this.min = min;
            this.max = max;
            this.label = label;
            this.onChange = onChange;
            updateMessage();
        }

        private int current() {
            return min + (int) Math.round(this.value * (max - min));
        }

        @Override
        protected void updateMessage() {
            setMessage(label.apply(current()));
        }

        @Override
        protected void applyValue() {
            onChange.accept(current());
        }
    }

    private static int heightIndex(int height) {
        if (height <= 0) return HEIGHTS.length - 1;
        int best = 0;
        for (int i = 0; i < HEIGHTS.length; i++) {
            if (Math.abs(HEIGHTS[i] - height) < Math.abs(HEIGHTS[best] - height)) best = i;
        }
        return best;
    }

    private static String bitrateName(int level) {
        if (level <= 3) return "Low";
        if (level <= 7) return "Medium";
        return "High";
    }

    @Override
    protected void init() {
        RecorderConfig cfg = RecorderConfig.get();
        int w = 200;
        int x = width / 2 - w / 2;
        int y = height / 2 - 70;

        addDrawableChild(new IntSlider(x, y, w, 20, 5, 60, cfg.fps,
                v -> Text.literal("Video FPS: " + v),
                v -> cfg.fps = v));

        addDrawableChild(new IntSlider(x, y + 24, w, 20, 0, HEIGHTS.length - 1, heightIndex(cfg.height),
                i -> Text.literal("Resolution: " + HEIGHTS[i] + "p" + (HEIGHTS[i] >= 720 ? " (HD)" : "")),
                i -> cfg.height = HEIGHTS[i]));

        int level = Math.max(1, Math.min(10, (int) Math.round((cfg.jpegQuality - 30) / 70.0 * 9.0) + 1));
        addDrawableChild(new IntSlider(x, y + 48, w, 20, 1, 10, level,
                l -> Text.literal("Bitrate: " + bitrateName(l) + " (" + l + "/10)"),
                l -> cfg.jpegQuality = 30 + (int) Math.round((l - 1) / 9.0 * 70.0)));

        addDrawableChild(ButtonWidget.builder(Text.literal("Folder..."), b -> {
            if (client != null) client.setScreen(new FolderScreen(this));
        }).dimensions(x, y + 80, w, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Done"), b -> close())
                .dimensions(x, y + 106, w, 20).build());
    }

    @Override
    public void close() {
        RecorderConfig.save();
        if (client != null) client.setScreen(parent);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 90, 0xFFFFFF);
        context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("New settings are used the next time you press Record."),
                width / 2, height / 2 + 62, 0xA0A0A0);
    }
}
