package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.network.message.send.WingDroneMovementMessage
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.Minecraft
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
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

    private var tickCounter = 0

    /**
     * Сколько ближайших клиентских тиков слать бит запуска после нажатия пробела. Клавиша читается опросом раз в тик (50 мс), и быстрый тап
     * мог целиком уместиться между двумя опросами и не попасть в пакет. Само нажатие ловится событием, бит держится 2 тика.
     */
    private var launchPressTicks = 0
    private const val LAUNCH_PRESS_HOLD_TICKS = 2

    private fun onLaunchPressed() {
        if (WingDroneKeyMappings.isMonitorContextActive()) launchPressTicks = LAUNCH_PRESS_HOLD_TICKS
    }

    @SubscribeEvent
    fun onKey(event: InputEvent.Key) {
        val key = WingDroneKeyMappings.LAUNCH.key
        if (event.action == org.lwjgl.glfw.GLFW.GLFW_PRESS &&
            key.type == com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM && key.value == event.key
        ) onLaunchPressed()
    }

    @SubscribeEvent
    fun onMouse(event: InputEvent.MouseButton.Pre) {
        val key = WingDroneKeyMappings.LAUNCH.key
        if (event.action == org.lwjgl.glfw.GLFW.GLFW_PRESS &&
            key.type == com.mojang.blaze3d.platform.InputConstants.Type.MOUSE && key.value == event.button
        ) onLaunchPressed()
    }

    /** Режимы, выбранные для каждого аппарата: выход из монитора их не сбрасывает. */
    private class Modes(val autoLevel: Boolean = false, val autopilot: Boolean = false)
    private val savedModes = HashMap<String, Modes>()
    private var modesDrone = ""

    /** Новый аппарат начинает с выключенными выравниванием и автопилотом: вызывает [WingDroneSessionClient], когда прежний аппарат пропал. */
    @JvmStatic
    fun reset() {
        autoLevelEnabled = false
        autopilotEnabled = false
        levelKeyWasDown = false
        autopilotKeyWasDown = false
        launchPressTicks = 0
        savedModes.clear()
        modesDrone = ""
    }

    private fun selectDrone(id: String) {
        if (id == modesDrone) return
        if (modesDrone.isNotEmpty()) savedModes[modesDrone] = Modes(autoLevelEnabled, autopilotEnabled)
        val modes = savedModes[id] ?: Modes()
        autoLevelEnabled = modes.autoLevel
        autopilotEnabled = modes.autopilot
        modesDrone = id
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getInstance()
        val player = mc.player ?: run {
            launchPressTicks = 0; lastKeys = -1; autoLevelEnabled = false; levelKeyWasDown = false; autopilotEnabled = false; autopilotKeyWasDown = false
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
                if (WingDroneKeyMappings.isHeld(WingDroneKeyMappings.LAUNCH) || launchPressTicks > 0) railKeys = (railKeys.toInt() or 64).toShort()
                if (launchPressTicks > 0) launchPressTicks--
                sendPacketToServer(WingDroneMovementMessage(railKeys, 0f, 0f))
                lastKeys = railKeys
                return
            }
            // Управление дроном не идёт: режимы остаются, как их выбрал оператор
            levelKeyWasDown = false
            autopilotKeyWasDown = false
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
        // Рули повреждены: выравнивание и автопилот сами выключаются и не включаются (сервер делает то же самое)
        val controlsDamaged = WingDroneMonitorItem.findWingDrone(player.level(), stack)?.areControlsDamaged() == true
        if (controlsDamaged) {
            autoLevelEnabled = false
            autopilotEnabled = false
        } else if (levelDown && !levelKeyWasDown) autoLevelEnabled = !autoLevelEnabled
        levelKeyWasDown = levelDown
        if (!autoLevelEnabled) keys = (keys.toInt() or 128).toShort()
        // Автопилот: клавиша переключает; любая ручная клавиша тангажа или крена (W/S/A/D) его снимает, мышь на это не влияет
        // (пока он включён, мышь двигает камеру, а не рулит). Бит 256 = автопилот включён.
        val autopilotDown = WingDroneKeyMappings.isHeld(WingDroneKeyMappings.AUTOPILOT)
        if (autopilotDown && !autopilotKeyWasDown && !controlsDamaged) autopilotEnabled = !autopilotEnabled
        autopilotKeyWasDown = autopilotDown
        if (autopilotEnabled && (keys.toInt() and 15) != 0) autopilotEnabled = false
        if (autopilotEnabled) keys = (keys.toInt() or 256).toShort()
        // Отправляем состояние ввода каждый клиентский тик (20 Гц):
        // редкая отправка раз в 5 тиков давала задержку реакции до 250 мс.
        tickCounter++
        val stick = WingDroneCameraClient.tickStick()
        sendPacketToServer(WingDroneMovementMessage(keys, stick[0], stick[1]))
        lastKeys = keys
    }
}
