package com.atsuishio.superbwarfare.client.sound;

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity;
import com.atsuishio.superbwarfare.init.ModSounds;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Starts separate near/far loops only on the client when a Wing Drone enters its render world. */
@Mod.EventBusSubscriber(modid = "superbwarfare", bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class WingDroneFlightSoundHandler {
    private WingDroneFlightSoundHandler() {}

    @SubscribeEvent
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() || !(event.getEntity() instanceof WingDroneEntity wingDrone)) return;
        Minecraft.getInstance().getSoundManager().play(
                new WingDroneFlightSoundInstance(wingDrone, ModSounds.WING_DRONE_ENGINE_LOOP.get(), false));
        Minecraft.getInstance().getSoundManager().play(
                new WingDroneFlightSoundInstance(wingDrone, ModSounds.WING_DRONE_ENGINE_LOOP_FAR.get(), true));
    }
}
