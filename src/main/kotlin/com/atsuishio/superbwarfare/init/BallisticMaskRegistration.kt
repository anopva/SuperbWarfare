package com.atsuishio.superbwarfare.init

import net.minecraftforge.event.BuildCreativeModeTabContentsEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.registries.RegisterEvent
import net.minecraft.core.registries.Registries
import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.item.armor.BallisticMaskItem

@Mod.EventBusSubscriber(modid = "superbwarfare", bus = Mod.EventBusSubscriber.Bus.MOD)
object BallisticMaskRegistration {
    private val item by lazy { BallisticMaskItem() }

    @SubscribeEvent
    fun registerItem(event: RegisterEvent) {
        event.register(Registries.ITEM, loc("ballistic_mask")) { item }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun addMask(event: BuildCreativeModeTabContentsEvent) {
        val entries = event.entries
        val helmet = ModItems.GE_HELMET_M_35.get().defaultInstance
        val visibility = entries.get(helmet) ?: return
        val mask = item.defaultInstance
        // The tab may already have populated every registered item.
        if (entries.contains(mask)) entries.remove(mask)
        entries.putAfter(helmet, mask, visibility)
    }
}
