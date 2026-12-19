package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.renderer.curio.ArmbandRenderer
import com.atsuishio.superbwarfare.init.ModArmbands
import com.atsuishio.superbwarfare.item.curio.ArmbandItem
import net.minecraft.client.color.item.ItemColor
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RegisterColorHandlersEvent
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

    @SubscribeEvent
    fun onItemColors(event: RegisterColorHandlersEvent.Item) {
        for (item in ModArmbands.ITEMS) {
            event.register(ItemColor { stack, tint ->
                val dye = (stack.item as? ArmbandItem)?.color ?: return@ItemColor -1
                if (tint != 0) return@ItemColor -1
                val c = dye.textureDiffuseColors
                (0xFF shl 24) or ((c[0] * 255f).toInt() shl 16) or ((c[1] * 255f).toInt() shl 8) or (c[2] * 255f).toInt()
            }, item)
        }
    }
}
