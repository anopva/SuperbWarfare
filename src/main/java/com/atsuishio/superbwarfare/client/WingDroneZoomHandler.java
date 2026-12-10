package com.atsuishio.superbwarfare.client;

import com.atsuishio.superbwarfare.init.ModItems;
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Wing Drone-only optical zoom. It deliberately does not touch the FPV drone FOV fields. */
@Mod.EventBusSubscriber(modid = "superbwarfare", bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class WingDroneZoomHandler {
    private static double zoom = 1.0;
    private static double zoomLerp = 1.0;

    private WingDroneZoomHandler() {}

    private static boolean isWingDroneMonitorActive() {
        var player = Minecraft.getInstance().player;
        if (player == null) return false;
        var stack = player.getMainHandItem();
        if (!stack.is(ModItems.WING_DRONE_MONITOR.get())) return false;
        var tag = stack.getOrCreateTag();
        // Зум только когда монитор подключён к летящему аппарату, а не к пусковой на земле
        String droneId = tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE);
        return tag.getBoolean(WingDroneMonitorItem.USING)
                && tag.getBoolean(WingDroneMonitorItem.LINKED)
                && !droneId.isEmpty() && !droneId.equals("none");
    }

    @SubscribeEvent
    public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        if (!isWingDroneMonitorActive()) return;
        zoom = Mth.clamp(zoom + event.getScrollDelta() * 0.4, 1.0, 6.0);
        event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onComputeFov(ViewportEvent.ComputeFov event) {
        if (!isWingDroneMonitorActive()) {
            zoom = 1.0;
            zoomLerp = 1.0;
            return;
        }
        zoomLerp = Mth.lerp(0.22, zoomLerp, zoom);
        event.setFOV(event.getFOV() / zoomLerp);
    }

    public static double getZoom() {
        return zoomLerp;
    }
}
