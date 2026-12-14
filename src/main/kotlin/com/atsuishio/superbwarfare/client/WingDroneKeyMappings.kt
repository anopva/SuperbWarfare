package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RegisterKeyMappingsEvent
import net.minecraftforge.client.settings.IKeyConflictContext
import net.minecraftforge.client.settings.KeyModifier
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import org.lwjgl.glfw.GLFW

/**
 * Свои клавиши «Wing Drone»: тангаж и мощность (Настройки - Управление - Superb Warfare).
 * По умолчанию S/W (S - нос вверх, W - нос вниз) и Ctrl/Shift, но со своим контекстом: работают только при включённом мониторе
 * и не подсвечиваются красным как конфликт с бегом и приседанием.
 */
@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD, value = [Dist.CLIENT])
object WingDroneKeyMappings {
    /** Активен только при включённом мониторе Wing Drone и без открытых экранов. */
    private object MonitorContext : IKeyConflictContext {
        override fun isActive(): Boolean {
            val mc = Minecraft.getInstance()
            return mc.screen == null && WingDroneInputLockClient.isMonitorActive(mc.player)
        }

        override fun conflicts(other: IKeyConflictContext): Boolean = other === this
    }

    /** Поворот курса влево (по умолчанию A); отдельная привязка не зависит от блокировки ходьбы игрока. */
    @JvmField
    val YAW_LEFT = KeyMapping(
        "key.superbwarfare.wing_drone_yaw_left", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_A, ModKeyMappings.CATEGORY
    )

    /** Поворот курса вправо (по умолчанию D). */
    @JvmField
    val YAW_RIGHT = KeyMapping(
        "key.superbwarfare.wing_drone_yaw_right", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_D, ModKeyMappings.CATEGORY
    )

    /** Тангаж: нос вверх (по умолчанию S, как штурвал на себя). */
    @JvmField
    val PITCH_UP = KeyMapping(
        "key.superbwarfare.wing_drone_pitch_up", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_S, ModKeyMappings.CATEGORY
    )

    /** Тангаж: нос вниз (по умолчанию W, штурвал от себя). */
    @JvmField
    val PITCH_DOWN = KeyMapping(
        "key.superbwarfare.wing_drone_pitch_down", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_W, ModKeyMappings.CATEGORY
    )

    @JvmField
    val THROTTLE_UP = KeyMapping(
        "key.superbwarfare.wing_drone_throttle_up", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_CONTROL, ModKeyMappings.CATEGORY
    )

    /** Взлёт с пусковой (по умолчанию пробел). */
    @JvmField
    val LAUNCH = KeyMapping(
        "key.superbwarfare.wing_drone_launch", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_SPACE, ModKeyMappings.CATEGORY
    )

    @JvmField
    val THROTTLE_DOWN = KeyMapping(
        "key.superbwarfare.wing_drone_throttle_down", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_SHIFT, ModKeyMappings.CATEGORY
    )

    /** Свободный обзор: пока зажата, мышь двигает камеру, а не рулит (по умолчанию левый Alt). */
    @JvmField
    val FREE_LOOK = KeyMapping(
        "key.superbwarfare.wing_drone_free_look", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_ALT, ModKeyMappings.CATEGORY
    )

    /** Тепловизор камеры: переключатель обычного и тепловизионного вида (по умолчанию H). */
    @JvmField
    val THERMAL = KeyMapping(
        "key.superbwarfare.wing_drone_thermal", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, ModKeyMappings.CATEGORY
    )

    /** Авто-выравнивание носа: переключатель вкл/выкл (по умолчанию Z: G в сборках часто занята, ванильная клавиша открывает экран и клавиша не доходит). */
    @JvmField
    val AUTO_LEVEL = KeyMapping(
        "key.superbwarfare.wing_drone_auto_level", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Z, ModKeyMappings.CATEGORY
    )

    /** Автопилот: держать текущие высоту и курс, пока мышь свободна для камеры (по умолчанию B). */
    @JvmField
    val AUTOPILOT = KeyMapping(
        "key.superbwarfare.wing_drone_autopilot", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, ModKeyMappings.CATEGORY
    )

    /** Облёт точки: кружить вокруг точки, на которую смотрит камера (по умолчанию I: ванильная L открывает достижения, экран закрывает монитор-контекст и клавиша не срабатывает). */
    @JvmField
    val ORBIT = KeyMapping(
        "key.superbwarfare.wing_drone_orbit", MonitorContext, KeyModifier.NONE,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_I, ModKeyMappings.CATEGORY
    )

    @SubscribeEvent
    fun register(event: RegisterKeyMappingsEvent) {
        event.register(YAW_LEFT)
        event.register(YAW_RIGHT)
        event.register(PITCH_UP)
        event.register(PITCH_DOWN)
        event.register(THROTTLE_UP)
        event.register(THROTTLE_DOWN)
        event.register(LAUNCH)
        event.register(FREE_LOOK)
        event.register(THERMAL)
        event.register(AUTO_LEVEL)
        event.register(AUTOPILOT)
        event.register(ORBIT)
    }

    /**
     * Зажата ли клавиша. Состояние читается напрямую из окна, а не через isDown: у Forge клавиша-модификатор
     * (Ctrl, Shift) с собственным контекстом иначе считается неактивной, пока сама же зажата.
     */
    @JvmStatic
    fun isHeld(mapping: KeyMapping): Boolean {
        if (!MonitorContext.isActive()) return false
        val key = mapping.key
        if (key == InputConstants.UNKNOWN) return false
        val window = Minecraft.getInstance().window.window
        return when (key.type) {
            InputConstants.Type.KEYSYM -> InputConstants.isKeyDown(window, key.value)
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window, key.value) == GLFW.GLFW_PRESS
            else -> false
        }
    }
}
