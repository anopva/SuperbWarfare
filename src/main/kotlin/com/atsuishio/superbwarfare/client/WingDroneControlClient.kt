package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.network.message.send.WingDroneMovementMessage
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.Minecraft
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneControlClient {
    private var lastKeys: Short = -1
    private var tickCounter = 0

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getInstance()
        val player = mc.player ?: run { lastKeys = -1; return }
        val stack = player.mainHandItem
        val tag = stack.tag
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get() || tag == null ||
            !tag.getBoolean(WingDroneMonitorItem.USING) ||
            tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE).let { it.isBlank() || it == "none" }) {
            // Аппарат на пусковой: пока монитор включён, отправляем только клавиши мощности (Ctrl добавляет, Shift убавляет)
            if (stack.item === ModItems.WING_DRONE_MONITOR.get() && tag != null &&
                tag.getBoolean(WingDroneMonitorItem.USING) && tag.getBoolean(WingDroneMonitorItem.LINKED)
            ) {
                var railKeys: Short = 0
                if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THROTTLE_UP)) railKeys = (railKeys.toInt() or 16).toShort()
                if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THROTTLE_DOWN)) railKeys = (railKeys.toInt() or 32).toShort()
                if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.LAUNCH)) railKeys = (railKeys.toInt() or 64).toShort()
                sendPacketToServer(WingDroneMovementMessage(railKeys, 0f, 0f))
                lastKeys = railKeys
                return
            }
            if (lastKeys != 0.toShort()) {
                sendPacketToServer(WingDroneMovementMessage(0, 0f, 0f))
                lastKeys = 0
            }
            return
        }
        var keys: Short = 0
        // Мышь рулит аппаратом (камера свободна только с клавишей обзора). Клавиши тоже работают: S/W - тангаж (нос вверх/вниз), A/D - крен и поворот,
        // Ctrl/Shift - мощность больше/меньше. Клавиши читаются напрямую и не конфликтуют с блокировкой ходьбы игрока.
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.YAW_LEFT)) keys = (keys.toInt() or 1).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.YAW_RIGHT)) keys = (keys.toInt() or 2).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.PITCH_UP)) keys = (keys.toInt() or 4).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.PITCH_DOWN)) keys = (keys.toInt() or 8).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THROTTLE_UP)) keys = (keys.toInt() or 16).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THROTTLE_DOWN)) keys = (keys.toInt() or 32).toShort()
        // Отправляем состояние ввода каждый клиентский тик (20 Гц):
        // редкая отправка раз в 5 тиков давала задержку реакции до 250 мс.
        tickCounter++
        val stick = WingDroneCameraClient.tickStick()
        sendPacketToServer(WingDroneMovementMessage(keys, stick[0], stick[1]))
        lastKeys = keys
    }
}
