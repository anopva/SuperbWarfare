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

    /** Авто-выравнивание включено (по умолчанию нет). Переключается клавишей AUTO_LEVEL; читает и HUD. */
    @JvmStatic
    var autoLevelEnabled = false
        private set
    private var levelKeyWasDown = false

    /** Автопилот (держать высоту и курс) включён. Переключается клавишей AUTOPILOT, снимается ручным управлением; читают камера и HUD. */
    @JvmStatic
    var autopilotEnabled = false
        private set
    private var autopilotKeyWasDown = false

    /** Облёт точки включён. Переключается клавишей ORBIT, снимается ручным управлением или автопилотом; читают камера и HUD. */
    @JvmStatic
    var orbitEnabled = false
        private set
    private var orbitKeyWasDown = false
    private var tickCounter = 0

    /** Режимы, выбранные для каждого аппарата: выход из монитора их не сбрасывает. */
    private class Modes(val autoLevel: Boolean = false, val autopilot: Boolean = false, val orbit: Boolean = false)
    private val savedModes = HashMap<String, Modes>()
    private var modesDrone = ""

    private fun selectDrone(id: String) {
        if (id == modesDrone) return
        if (modesDrone.isNotEmpty()) savedModes[modesDrone] = Modes(autoLevelEnabled, autopilotEnabled, orbitEnabled)
        val modes = savedModes[id] ?: Modes()
        autoLevelEnabled = modes.autoLevel
        autopilotEnabled = modes.autopilot
        orbitEnabled = modes.orbit
        modesDrone = id
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getInstance()
        val player = mc.player ?: run {
            lastKeys = -1; autoLevelEnabled = false; levelKeyWasDown = false; autopilotEnabled = false; autopilotKeyWasDown = false
            orbitEnabled = false; orbitKeyWasDown = false
            savedModes.clear(); modesDrone = ""; return
        }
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
            // Управление дроном не идёт: режимы остаются, как их выбрал оператор
            levelKeyWasDown = false
            autopilotKeyWasDown = false
            orbitKeyWasDown = false
            if (lastKeys != 0.toShort()) {
                sendPacketToServer(WingDroneMovementMessage(0, 0f, 0f))
                lastKeys = 0
            }
            return
        }
        selectDrone(tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE))
        var keys: Short = 0
        // Мышь рулит аппаратом (камера свободна только с клавишей обзора). Клавиши тоже работают: S/W - тангаж (нос вверх/вниз), A/D - крен и поворот,
        // Ctrl/Shift - мощность больше/меньше. Клавиши читаются напрямую и не конфликтуют с блокировкой ходьбы игрока.
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.YAW_LEFT)) keys = (keys.toInt() or 1).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.YAW_RIGHT)) keys = (keys.toInt() or 2).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.PITCH_UP)) keys = (keys.toInt() or 4).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.PITCH_DOWN)) keys = (keys.toInt() or 8).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THROTTLE_UP)) keys = (keys.toInt() or 16).toShort()
        if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THROTTLE_DOWN)) keys = (keys.toInt() or 32).toShort()
        // Клавиша выравнивания переключает режим по нажатию (не по удержанию). Бит 128 = выравнивание ВЫКЛючено.
        val levelDown = WingDroneKeyMappings.isHeld(WingDroneKeyMappings.AUTO_LEVEL)
        if (levelDown && !levelKeyWasDown) autoLevelEnabled = !autoLevelEnabled
        levelKeyWasDown = levelDown
        if (!autoLevelEnabled) keys = (keys.toInt() or 128).toShort()
        // Автопилот: клавиша переключает; любая ручная клавиша тангажа или крена (W/S/A/D) его снимает, мышь на это не влияет
        // (пока он включён, мышь двигает камеру, а не рулит). Бит 256 = автопилот включён.
        val autopilotDown = WingDroneKeyMappings.isHeld(WingDroneKeyMappings.AUTOPILOT)
        if (autopilotDown && !autopilotKeyWasDown) autopilotEnabled = !autopilotEnabled
        autopilotKeyWasDown = autopilotDown
        if (autopilotEnabled && (keys.toInt() and 15) != 0) autopilotEnabled = false
        // Облёт точки: клавиша переключает; автопилот и облёт взаимно исключают друг друга; W/S/A/D снимают облёт. Бит 512 = облёт включён.
        val orbitDown = WingDroneKeyMappings.isHeld(WingDroneKeyMappings.ORBIT)
        if (orbitDown && !orbitKeyWasDown) {
            orbitEnabled = !orbitEnabled
            if (orbitEnabled) autopilotEnabled = false
        }
        orbitKeyWasDown = orbitDown
        if (autopilotEnabled && orbitEnabled) orbitEnabled = false
        if (orbitEnabled && (keys.toInt() and 15) != 0) orbitEnabled = false
        if (autopilotEnabled) keys = (keys.toInt() or 256).toShort()
        if (orbitEnabled) keys = (keys.toInt() or 512).toShort()
        // Отправляем состояние ввода каждый клиентский тик (20 Гц):
        // редкая отправка раз в 5 тиков давала задержку реакции до 250 мс.
        tickCounter++
        val stick = WingDroneCameraClient.tickStick()
        sendPacketToServer(WingDroneMovementMessage(keys, stick[0], stick[1]))
        lastKeys = keys
    }
}
