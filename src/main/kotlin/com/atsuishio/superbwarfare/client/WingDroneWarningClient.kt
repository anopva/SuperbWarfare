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
import kotlin.math.max

/**
 * Предупреждение оператору «Wing Drone»: низкая высота над землёй.
 * Считается раз в тик на клиенте, HUD только читает поля. Пока звучит предупреждение, пищит зуммер.
 * Пороги и звук берутся из клиентского конфига (WingDroneClientConfig, superbwarfare-client.toml).
 */
@Mod.EventBusSubscriber(value = [Dist.CLIENT])
object WingDroneWarningClient {
    /** Минимальная длина луча вниз; дальше высота показывается как «---». Растёт, если порог высоты в конфиге больше. */
    const val GROUND_PROBE = 64.0

    /** Высота над землёй, м; < 0 - земли в пределах [GROUND_PROBE] нет. */
    @JvmStatic var heightAboveGround = -1.0; private set
    @JvmStatic var lowAltitude = false; private set
    @JvmStatic var stalling = false; private set
    @JvmStatic var stallNear = false; private set
    @JvmStatic var lowPower = false; private set

    private var ticks = 0

    /** Мигание надписей: полсекунды видно, полсекунды нет. */
    @JvmStatic
    fun blinkOn(): Boolean = (ticks / 10) % 2 == 0

    /**
     * Мигание монитора при пропадании связи (как у FPV Drone за пределом дальности): HUD с ЭЛТ-полосами вспыхивает на один тик
     * из пяти (4 раза в секунду), остальное время виден чистый кадр камеры. Период и длина вспышки взяты с видео FPV.
     */
    @JvmStatic
    fun signalBlinkOn(): Boolean = ticks % SIGNAL_BLINK_PERIOD_TICKS < SIGNAL_BLINK_ON_TICKS

    private const val SIGNAL_BLINK_PERIOD_TICKS = 5
    private const val SIGNAL_BLINK_ON_TICKS = 1

    private fun reset() {
        heightAboveGround = -1.0
        lowAltitude = false
        stalling = false
        stallNear = false
        lowPower = false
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

        // Высота над землёй: луч вниз, вода тоже считается поверхностью
        val start = drone.position()
        val probe = max(GROUND_PROBE, lowAltitudeLimit + 8.0)
        val hit = drone.level().clip(
            ClipContext(start, start.add(0.0, -probe, 0.0), ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, drone)
        )
        heightAboveGround = if (hit.type == HitResult.Type.MISS) -1.0 else start.y - hit.location.y

        val crashing = drone.entityData.get(WingDroneEntity.SIGNAL_STATE) < 0
        lowAltitude = !crashing && lowAltitudeLimit > 0.0 && heightAboveGround in 0.0..lowAltitudeLimit
        stalling = !crashing && drone.getStallPercent() > 0
        stallNear = !crashing && !stalling && drone.isStallNear()
        lowPower = drone.getLowPowerState() > 0
        if (!WingDroneClientConfig.WARNING_SOUND.get()) return

        // Предупреждение о дальности («ПОТЕРЯ СИГНАЛА», за 48 блоков до предела) без звука, как у FPV: пока оно показывается,
        // никакие писки не играют (условие то же, что у красной надписи в WingDroneHudOverlay)
        val controlRange = drone.entityData.get(WingDroneEntity.CONTROL_RANGE).toDouble()
        val serverDistance = Math.hypot(player.x - drone.x, player.z - drone.z)
        val ceiling = drone.entityData.get(WingDroneEntity.MAX_ALTITUDE)
        val rangeWarning = drone.entityData.get(WingDroneEntity.SIGNAL_STATE) != 0 ||
            (ceiling > 0 && drone.y > ceiling - WingDroneEntity.ALTITUDE_WARNING_MARGIN) ||
            (controlRange > 0.0 && serverDistance > controlRange - 48)
        if (rangeWarning) return

        // Срыв потока: частый высокий писк (как стик-шейкер на самолёте), чаще и выше, чем у низкой высоты
        if (stalling && ticks % 4 == 0) {
            mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BIT.value(), 2.0f, 0.5f))
        }

        // Приближение срыва: редкий сигнал пониже, чтобы отличался от самого срыва
        if (stallNear && ticks % 10 == 0) {
            mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BIT.value(), 1.5f, 0.4f))
        }

        // Низкая мощность: ровный сигнал раз в 8 тиков, пока мощность ниже порога (и пока аппарат падает из-за неё)
        if (lowPower && ticks % 8 == 0) {
            mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BIT.value(), 1.2f, 0.5f))
        }

        // Зуммер только на низкой высоте; у потери сигнала, как у FPV Drone, звука нет
        if (lowAltitude && ticks % 6 == 0) {
            mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BIT.value(), 1.8f, 0.5f))
        }
    }
}
