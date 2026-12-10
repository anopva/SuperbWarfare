package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.overlay.OverlayTraceHandler
import com.atsuishio.superbwarfare.client.sound.WingDroneEngineSoundInstance
import com.atsuishio.superbwarfare.client.sound.WingDroneEngineStartSoundInstance
import com.atsuishio.superbwarfare.client.sound.WingDroneLauncherDriveSound
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.network.message.send.AdjustWingDroneLauncherAngleMessage
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

/** Клиентская часть пусковой «Wing Drone»: звуки приводов и обработка колеса мыши. */
@Mod.EventBusSubscriber(Dist.CLIENT)
object WingDroneLauncherClient {

    /** Вызывается из тика сущности на клиенте: запускает петлю звука, когда привод начал движение. */
    @JvmStatic
    fun tickDriveSounds(launcher: WingDroneLauncherEntity) {
        val yaw = launcher.isMovingYaw()
        if (yaw && !launcher.yawSoundPlaying) {
            mc.soundManager.play(WingDroneLauncherDriveSound(launcher, ModSounds.WING_DRONE_LAUNCHER_ROTATE.get(), true))
        }
        launcher.yawSoundPlaying = yaw

        val pitch = launcher.isMovingPitch()
        if (pitch && !launcher.pitchSoundPlaying) {
            mc.soundManager.play(WingDroneLauncherDriveSound(launcher, ModSounds.WING_DRONE_LAUNCHER_ELEVATE.get(), false))
        }
        launcher.pitchSoundPlaying = pitch

        // Звук работающего двигателя: ближний и дальний циклы стартуют один раз и сами гаснут
        val engine = launcher.isEngineRunning()
        if (engine && !launcher.engineSoundPlaying) {
            // Звук запуска только если двигатель действительно только что завели (не при загрузке чанка с уже работающим)
            if (launcher.getEngineTicks() < WingDroneLauncherEntity.ENGINE_SPINUP_TICKS) {
                mc.soundManager.play(WingDroneEngineStartSoundInstance(launcher, ModSounds.WING_DRONE_ENGINE_START.get()))
            }
            mc.soundManager.play(WingDroneEngineSoundInstance(launcher, ModSounds.WING_DRONE_ENGINE_LOOP.get(), false))
            mc.soundManager.play(WingDroneEngineSoundInstance(launcher, ModSounds.WING_DRONE_ENGINE_LOOP_FAR.get(), true))
        }
        launcher.engineSoundPlaying = engine
    }

    /** Shift + колесо мыши, когда игрок смотрит на пусковую: изменить угол подъёма. */
    @SubscribeEvent
    fun onMouseScrolling(event: InputEvent.MouseScrollingEvent) {
        val player = localPlayer ?: return
        if (!player.isShiftKeyDown) return
        if (OverlayTraceHandler.playerReachEntity !is WingDroneLauncherEntity) return

        sendPacketToServer(AdjustWingDroneLauncherAngleMessage(event.scrollDelta))
        event.isCanceled = true
    }
}
