package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.overlay.WingDroneThermalFade
import com.atsuishio.superbwarfare.config.client.WingDroneClientConfig
import com.atsuishio.superbwarfare.event.ClientEventHandler
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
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

    /** Режим дрона включён: читают миксин на ClientEventHandler.hasThermalImagingGoggles и HUD. */
    @JvmStatic
    fun isOn(): Boolean = enabled

    private fun turnOn(player: LocalPlayer) {
        enabled = true
        ClientEventHandler.activeThermalImaging = true
        applyShaderNow()
    }

    /**
     * Шейдер включается сразу, в тот же кадр, что и выравнивание света. Раньше это делал штатный handleThermalImaging
     * на следующем тике (до 50 мс спустя): сначала менялся свет на старой картинке, потом шейдер включался рывком
     * уже посреди затухания снимка, и переключение выглядело дёрганым.
     */
    private fun applyShaderNow() {
        if (Minecraft.getInstance().gameRenderer.currentEffect() == null) ClientEventHandler.turnOnThermalImaging()
    }

    private fun turnOff(player: LocalPlayer?, fade: Boolean) {
        if (!enabled) return
        if (fade) WingDroneThermalFade.capture()
        enabled = false
        ClientEventHandler.activeThermalImaging = false
        // Шейдер гасится сразу же, а не на следующем тике штатного обработчика (см. applyShaderNow)
        ClientEventHandler.turnOffThermalImaging()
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
            if (player == null) wanted = false
            // Монитор закрыт, мир выгружен или режим выключен в конфиге: тепловизор гасится без звука
            turnOff(player, fade = false)
            return
        }
        val held = WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THERMAL)
        if (held && !wasHeld) {
            wanted = !enabled
            // Звуков при переключении нет: щелчок накладывался на звук двигателя и «дёргал» его. Переход скрывает плавное затухание кадра
            if (enabled) turnOff(player, fade = true) else {
                WingDroneThermalFade.capture()
                turnOn(player)
            }
        } else if (wanted && !enabled) {
            enabled = true
            ClientEventHandler.activeThermalImaging = true
            applyShaderNow()
        }
        wasHeld = held
    }
}
