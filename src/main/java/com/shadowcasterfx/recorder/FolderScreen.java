package com.shadowcasterfx.recorder;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

/** Small screen to choose where the videos are saved. */
public class FolderScreen extends Screen {
    private final Screen parent;
    private TextFieldWidget field;

    public FolderScreen(Screen parent) {
        super(Text.literal("Recording folder"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        field = new TextFieldWidget(textRenderer, width / 2 - 150, height / 2 - 30, 300, 20, Text.literal("Folder"));
        field.setMaxLength(512);
        field.setText(RecorderConfig.get().resolvedFolder().toString());
        addDrawableChild(field);
        setInitialFocus(field);

        addDrawableChild(ButtonWidget.builder(Text.literal("Browse..."), b -> browse())
                .dimensions(width / 2 - 150, height / 2, 98, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Save"), b -> {
            RecorderConfig.get().folder = field.getText().trim();
            RecorderConfig.save();
            close();
        }).dimensions(width / 2 - 48, height / 2, 98, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Cancel"), b -> close())
                .dimensions(width / 2 + 52, height / 2, 98, 20).build());
    }

    /** Opens the system folder picker when it is available (PC). On phones just type the path. */
    private void browse() {
        try {
            Class<?> dialogs = Class.forName("org.lwjgl.util.tinyfd.TinyFileDialogs");
            Object result = dialogs.getMethod("tinyfd_selectFolderDialog", CharSequence.class, CharSequence.class)
                    .invoke(null, "Choose the recording folder", field.getText());
            if (result != null) field.setText(result.toString());
        } catch (Throwable ignored) {
            // picker not available: use the text box
        }
    }

    @Override
    public void close() {
        if (client != null) client.setScreen(parent);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 58, 0xFFFFFF);
        context.drawCenteredTextWithShadow(textRenderer, Text.literal("Type a folder path, or press Browse (PC only)"),
                width / 2, height / 2 + 30, 0xA0A0A0);
    }
}
