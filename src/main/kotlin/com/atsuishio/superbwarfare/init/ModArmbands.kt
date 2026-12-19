package com.atsuishio.superbwarfare.init

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.item.curio.ArmbandItem
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.DyeColor
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.registries.ForgeRegistries
import net.minecraftforge.registries.RegisterEvent

/**
 * Регистрация 16 повязок armband_<цвет>. Работает сама, без правок Mod.kt:
 * предметы добавляются через RegisterEvent, а во вкладку предметов (в самый конец) — через BuildCreativeModeTabContentsEvent.
 */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(
    modid = Mod.MODID,
    bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD
)
object ModArmbands {
    @JvmField
    val ITEMS: MutableList<ArmbandItem> = mutableListOf()

    @SubscribeEvent
    fun onRegister(event: RegisterEvent) {
        event.register(ForgeRegistries.Keys.ITEMS) { helper ->
            ITEMS.clear()
            for (color in DyeColor.values()) {
                val item = ArmbandItem(color)
                ITEMS.add(item)
                helper.register(ResourceLocation(Mod.MODID, "armband_${color.serializedName}"), item)
            }
        }
    }

    @SubscribeEvent
    fun onBuildTab(event: BuildCreativeModeTabContentsEvent) {
        if (event.tabKey == ModTabs.ITEM_TAB.key) {
            ITEMS.forEach { event.accept(it) }
        }
    }
}
