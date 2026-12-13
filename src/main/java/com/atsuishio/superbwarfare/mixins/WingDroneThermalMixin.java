package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.WingDroneThermalClient;
import com.atsuishio.superbwarfare.event.ClientEventHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Пока включён тепловизор камеры Wing Drone, штатный код (handleThermalImaging, LightTextureMixin)
 * считает, что у игрока есть тепловизионные очки: режим не гасится каждый тик, а свет на экране выравнивается.
 */
@Mixin(value = ClientEventHandler.class, remap = false)
public class WingDroneThermalMixin {

    @Inject(method = "hasThermalImagingGoggles", at = @At("HEAD"), cancellable = true, remap = false)
    private static void wingDrone$thermalImager(CallbackInfoReturnable<Boolean> cir) {
        if (WingDroneThermalClient.isOn()) {
            cir.setReturnValue(true);
        }
    }
}
