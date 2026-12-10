package com.shadowcasterfx.recorder;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class RecorderClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        RecorderConfig.load();

        ClientTickEvents.END_CLIENT_TICK.register(client -> Recorder.I.tick(client));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> Recorder.I.stop(client, false));

        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            boolean title = screen instanceof TitleScreen;
            boolean pauseMenu = screen instanceof GameMenuScreen;
            if (!title && !pauseMenu) return;

            ButtonWidget record = ButtonWidget.builder(Text.literal("Record"), b -> Recorder.I.start(client))
                    .dimensions(4, 4, 100, 20).build();
            ButtonWidget stop = ButtonWidget.builder(Text.literal("Stop"), b -> Recorder.I.stop(client, true))
                    .dimensions(4, 4, 48, 20).build();
            ButtonWidget pause = ButtonWidget.builder(Text.literal("Pause"), b -> Recorder.I.togglePause())
                    .dimensions(56, 4, 48, 20).build();

            List<ClickableWidget> widgets = Screens.getButtons(screen);
            widgets.add(record);
            widgets.add(stop);
            widgets.add(pause);

            ButtonWidget settings = ButtonWidget.builder(Text.literal("Settings"), b -> client.setScreen(new SettingsScreen(screen)))
                    .dimensions(4, title ? 52 : 28, 100, 20).build();
            widgets.add(settings);
            if (title) {
                ButtonWidget open = ButtonWidget.builder(Text.literal("Open folder"), b -> openFolder())
                        .dimensions(4, 28, 100, 20).build();
                widgets.add(open);
            }

            Runnable refresh = () -> {
                Recorder.State s = Recorder.I.state();
                record.visible = s == Recorder.State.IDLE;
                stop.visible = s != Recorder.State.IDLE;
                pause.visible = s != Recorder.State.IDLE;
                pause.setMessage(Text.literal(s == Recorder.State.PAUSED ? "Resume" : "Pause"));
            };
            refresh.run();
            ScreenEvents.afterTick(screen).register(s -> refresh.run());
        });
    }

    private static void openFolder() {
        try {
            Path dir = RecorderConfig.get().resolvedFolder();
            Files.createDirectories(dir);
            Util.getOperatingSystem().open(dir.toFile());
        } catch (Exception ignored) {
        }
    }
}
