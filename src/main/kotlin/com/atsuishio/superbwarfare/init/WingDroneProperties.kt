package com.atsuishio.superbwarfare.init

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.client.renderer.item.ItemProperties
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent

/**
 * Свойство модели монитора «Wing Drone»: 1, пока монитор подключён к аппарату (ПКМ по аппарату на пусковой,
 * двигатель не нужен). При старте иконка не меняется. Подключение снимается, когда аппарат уничтожен или пусковая разобрана, и текстура возвращается.
 * Отдельный файл, чтобы не трогать ModProperties оригинального мода.
 */
@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD, value = [Dist.CLIENT])
object WingDroneProperties {
    @SubscribeEvent
    fun propertyOverrideRegistry(event: FMLClientSetupEvent) {
        event.enqueueWork {
            ItemProperties.register(ModItems.WING_DRONE_MONITOR.get(), loc("wing_drone_monitor_linked")) { itemStack, _, _, _ ->
                if (itemStack.tag?.getBoolean(WingDroneMonitorItem.LINKED) == true) 1f else 0f
            }
        }
    }
}
