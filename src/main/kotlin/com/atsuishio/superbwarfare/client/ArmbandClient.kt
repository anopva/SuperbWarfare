package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.renderer.curio.ArmbandRenderer
import com.atsuishio.superbwarfare.init.ModArmbands
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent
import top.theillusivec4.curios.api.client.CuriosRendererRegistry

@net.minecraftforge.fml.common.Mod.EventBusSubscriber(
    bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD,
    value = [Dist.CLIENT]
)
object ArmbandClient {
    @SubscribeEvent
    fun onClientSetup(event: FMLClientSetupEvent) {
        event.enqueueWork {
            for (item in ModArmbands.ITEMS) {
                CuriosRendererRegistry.register(item) { ArmbandRenderer() }
            }
        }
    }
}
