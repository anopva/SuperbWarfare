package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.config.client.WingDroneClientConfig
import com.atsuishio.superbwarfare.event.ClientEventHandler
import net.minecraft.client.Minecraft
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

/**
 * Тепловизор на камере Wing Drone. Использует штатный тепловизионный шейдер Superbwarfare (ThermalShaderHandler):
 * сущности светятся, мир заливается ровным светом, небо и туман темнеют. Своего шейдера нет.
 *
 * Переключается клавишей [WingDroneKeyMappings.THERMAL] (по умолчанию H), пока включён монитор. Выключается сам,
 * когда монитор закрыт, аппарат потерян или игрок сменил предмет: очки и сиденья техники этот режим не трогает.
 *
 * Штатный ClientEventHandler.handleThermalImaging каждый тик гасит режим, если у игрока нет очков или сиденья с тепловизором.
 * Чтобы он не мигал, [isOn] через WingDroneThermalMixin выдаёт себя за «очки надеты», пока режим включён у дрона.
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneThermalClient {
    @Volatile
    private var enabled = false
    private var wasHeld = false
    /** Выбор оператора: после возврата в монитор тепловизор включается снова. */
    private var wanted = false

    /** Новый аппарат начинает с выключенным тепловизором: вызывает [WingDroneSessionClient], когда прежний аппарат пропал. */
    @JvmStatic
    fun reset() {
        wanted = false
        turnOff()
    }

    /** Режим дрона включён: читают миксин на ClientEventHandler.hasThermalImagingGoggles и HUD. */
    @JvmStatic
    fun isOn(): Boolean = enabled

    /**
     * Переключение как у очков Superbwarfare: меняется только флаг, а шейдер включает и выключает штатный
     * ClientEventHandler.handleThermalImaging на следующем тике. Никаких снимков кадра, затуханий и принудительных вызовов шейдера.
     */
    private fun turnOn() {
        enabled = true
        ClientEventHandler.activeThermalImaging = true
    }

    private fun turnOff() {
        if (!enabled) return
        enabled = false
        ClientEventHandler.activeThermalImaging = false
    }

    /** После штатного обработчика тика (приоритет LOWEST): состояние клавиши читается уже после его сброса. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getInstance()
        val player = mc.player
        if (player == null || !WingDroneInputLockClient.isMonitorActive(player)
            || !WingDroneClientConfig.THERMAL_IMAGER.get()
        ) {
            wasHeld = false
            if (player == null) {
                wanted = false
                // Мир выгружен: штатный обработчик тика уже не вызывается, шейдер гасим сами
                if (enabled) ClientEventHandler.turnOffThermalImaging()
            }
            turnOff()
            return
        }
        val held = WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THERMAL)
        if (held && !wasHeld) {
            wanted = !enabled
            if (enabled) turnOff() else turnOn()
        } else if (wanted && !enabled) {
            turnOn()
        }
        wasHeld = held
    }
}
