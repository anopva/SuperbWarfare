package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.config.client.WingDroneClientConfig
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import kotlin.math.abs
import kotlin.math.max

/**
 * Предупреждения оператору «Wing Drone»: низкая высота над землёй и слабый сигнал.
 * Считается раз в тик на клиенте, HUD только читает поля. Пока звучит предупреждение, пищит зуммер.
 * Пороги и звук берутся из клиентского конфига (WingDroneClientConfig, superbwarfare-client.toml).
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneWarningClient {
    /** Минимальная длина луча вниз; дальше высота показывается как «---». Растёт, если порог высоты в конфиге больше. */
    const val GROUND_PROBE = 64.0

    /** Высота над землёй, м; < 0 - земли в пределах [GROUND_PROBE] нет. */
    @JvmStatic var heightAboveGround = -1.0; private set
    /** Сила сигнала 0..100 % (линейно от оператора до предела дальности). */
    @JvmStatic var signalPercent = 100; private set
    @JvmStatic var lowAltitude = false; private set
    @JvmStatic var weakSignal = false; private set

    private var ticks = 0

    /** Мигание надписей: полсекунды видно, полсекунды нет. */
    @JvmStatic
    fun blinkOn(): Boolean = (ticks / 10) % 2 == 0

    private fun reset() {
        heightAboveGround = -1.0
        signalPercent = 100
        lowAltitude = false
        weakSignal = false
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getInstance()
        val player = mc.player ?: run { reset(); return }
        val stack = player.mainHandItem
        val tag = stack.tag
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get() || tag == null || !tag.getBoolean(WingDroneMonitorItem.USING)) {
            reset(); return
        }
        val drone = WingDroneMonitorItem.findWingDrone(player.level(), stack) ?: run { reset(); return }
        if (mc.isPaused) return
        ticks++

        val lowAltitudeLimit = WingDroneClientConfig.LOW_ALTITUDE_WARNING.get()
        val weakSignalFraction = WingDroneClientConfig.WEAK_SIGNAL_RANGE_PERCENT.get() / 100.0

        // Высота над землёй: луч вниз, вода тоже считается поверхностью
        val start = drone.position()
        val probe = max(GROUND_PROBE, lowAltitudeLimit + 8.0)
        val hit = drone.level().clip(
            ClipContext(start, start.add(0.0, -probe, 0.0), ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, drone)
        )
        heightAboveGround = if (hit.type == HitResult.Type.MISS) -1.0 else start.y - hit.location.y

        // Сила сигнала: та же метрика, что на сервере (WingDroneEntity, max по X и Z)
        val range = drone.entityData.get(WingDroneEntity.CONTROL_RANGE).toDouble()
        val distance = max(abs(player.x - drone.x), abs(player.z - drone.z))
        val signalState = drone.entityData.get(WingDroneEntity.SIGNAL_STATE)
        signalPercent = when {
            signalState != 0 -> 0
            range <= 0.0 -> 100
            else -> ((1.0 - distance / range) * 100.0).toInt().coerceIn(0, 100)
        }

        val crashing = signalState < 0
        lowAltitude = !crashing && lowAltitudeLimit > 0.0 && heightAboveGround in 0.0..lowAltitudeLimit
        weakSignal = !crashing && (signalState > 0 ||
                (weakSignalFraction < 1.0 && range > 0.0 && distance >= range * weakSignalFraction))
        if (!WingDroneClientConfig.WARNING_SOUND.get()) return

        // Зуммер: низкая высота - частый высокий писк, слабый сигнал - редкий низкий
        when {
            lowAltitude && ticks % 6 == 0 ->
                mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BIT.value(), 1.8f, 0.5f))
            !lowAltitude && weakSignal && ticks % 20 == 0 ->
                mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BIT.value(), 0.9f, 0.5f))
        }
    }
}
