package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.config.client.WingDroneClientConfig
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.init.ModSounds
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

    /** Режим дрона включён: читают миксин на ClientEventHandler.hasThermalImagingGoggles и HUD. */
    @JvmStatic
    fun isOn(): Boolean = enabled

    private fun turnOn(player: LocalPlayer) {
        enabled = true
        ClientEventHandler.activeThermalImaging = true
        player.playSound(ModSounds.NIGHT_VISION_ACTIVATE.get())
    }

    private fun turnOff(player: LocalPlayer?, sound: Boolean) {
        if (!enabled) return
        enabled = false
        // Штатный обработчик на следующем тике выключит шейдер сам, как только hasThermalImagingGoggles вернёт false
        ClientEventHandler.activeThermalImaging = false
        if (sound) player?.playSound(ModSounds.CANNON_ZOOM_OUT.get())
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
            // Монитор закрыт, мир выгружен или режим выключен в конфиге: тепловизор гасится без звука
            turnOff(player, sound = false)
            return
        }
        val held = WingDroneKeyMappings.isHeld(WingDroneKeyMappings.THERMAL)
        if (held && !wasHeld) {
            if (enabled) turnOff(player, sound = true) else turnOn(player)
        }
        wasHeld = held
    }
}
