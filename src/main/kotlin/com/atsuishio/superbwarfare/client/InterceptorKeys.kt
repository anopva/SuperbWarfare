package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RegisterKeyMappingsEvent
import net.minecraftforge.client.settings.IKeyConflictContext
import net.minecraftforge.client.settings.KeyModifier
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import org.lwjgl.glfw.GLFW

@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD, value = [Dist.CLIENT])
object InterceptorKeys {
    private object Held : IKeyConflictContext {
        override fun isActive() = mc.screen == null && mc.player?.mainHandItem?.item is InterceptorItem
        override fun conflicts(other: IKeyConflictContext) = other === this
    }

    val inspect = KeyMapping("key.superbwarfare.interceptor_inspect", Held, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_I, ModKeyMappings.CATEGORY)

    @SubscribeEvent
    fun register(event: RegisterKeyMappingsEvent) {
        event.register(inspect)
    }
}
