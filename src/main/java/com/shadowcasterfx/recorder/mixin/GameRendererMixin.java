package com.shadowcasterfx.recorder.mixin;

import com.shadowcasterfx.recorder.Recorder;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** After every rendered frame (menus included) give the recorder a chance to grab the picture. */
@Mixin(GameRenderer.class)
public class GameRendererMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void shadowcast$afterRender(RenderTickCounter tickCounter, boolean tick, CallbackInfo ci) {
        Recorder.I.onFrame(MinecraftClient.getInstance());
    }
}
