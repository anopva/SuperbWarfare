package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.client.overlay.OverlayTraceHandler
import com.atsuishio.superbwarfare.client.sound.WingDroneEngineSoundInstance
import com.atsuishio.superbwarfare.client.sound.WingDroneEngineStartSoundInstance
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.network.message.send.AdjustWingDroneLauncherAngleMessage
import com.atsuishio.superbwarfare.network.message.send.OpenWingDroneLauncherInventoryMessage
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraftforge.api.distmarker.Dist
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.client.event.ScreenEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

/** Клиентская часть пусковой «Wing Drone»: звук двигателя и обработка колеса мыши. */
@Mod.EventBusSubscriber(Dist.CLIENT)
object WingDroneLauncherClient {

    /** Вызывается из тика сущности на клиенте: запускает петлю звука, когда привод начал движение. */
    @JvmStatic
    fun tickDriveSounds(launcher: WingDroneLauncherEntity) {
        // Отдельного звука привода наклона нет: как у миномёта, при каждом шаге колеса играет только щелчок
        // (ADJUST_FOV в AdjustWingDroneLauncherAngleMessage).

        // Звук работающего двигателя: ближний и дальний циклы стартуют один раз и сами гаснут
        // Звук запуска играет, пока крутит запуск (и дальше, плавно уходя под цикл), только если двигатель действительно только что
        // завели (не при загрузке чанка с уже работающим)
        val cranking = launcher.isEngineRunning()
        if (cranking && !launcher.startSoundPlaying &&
            launcher.getEngineTicks() < WingDroneLauncherEntity.ENGINE_SPINUP_TICKS
        ) {
            mc.soundManager.play(WingDroneEngineStartSoundInstance(launcher, ModSounds.WING_DRONE_ENGINE_START.get()))
        }
        launcher.startSoundPlaying = cranking
        // Цикл звука двигателя включается только после зажигания: без топлива двигатель не схватывается, и цикла нет
        val ignited = launcher.isEngineIgnited()
        if (ignited && !launcher.engineSoundPlaying) {
            mc.soundManager.play(WingDroneEngineSoundInstance(launcher, ModSounds.WING_DRONE_ENGINE_LOOP.get(), false))
            mc.soundManager.play(WingDroneEngineSoundInstance(launcher, ModSounds.WING_DRONE_ENGINE_LOOP_FAR.get(), true))
        }
        launcher.engineSoundPlaying = ignited
    }

    /** Shift + колесо мыши, когда игрок смотрит на пусковую: изменить угол подъёма. */
    @SubscribeEvent
    fun onMouseScrolling(event: InputEvent.MouseScrollingEvent) {
        val player = localPlayer ?: return
        if (!player.isShiftKeyDown) return
        if (WingDroneLauncherEntity.fromTrace(OverlayTraceHandler.playerReachEntity) == null) return

        sendPacketToServer(AdjustWingDroneLauncherAngleMessage(event.scrollDelta))
        event.isCanceled = true
    }

    /**
     * Shift + клавиша инвентаря (по умолчанию E), когда игрок смотрит на пусковую с аппаратом на рельсе: вместо обычного
     * инвентаря игрока открывается инвентарь пусковой (как у A-10: батареи в нём заряжают аппарат).
     * Без Shift, без аппарата или при взгляде мимо пусковой ничего не меняется.
     */
    @SubscribeEvent
    fun onInventoryOpening(event: ScreenEvent.Opening) {
        val screen = event.newScreen
        if (screen !is InventoryScreen && screen !is CreativeModeInventoryScreen) return
        val player = localPlayer ?: return
        if (!player.isShiftKeyDown) return
        val launcher = WingDroneLauncherEntity.fromTrace(OverlayTraceHandler.playerReachEntity) ?: return
        if (!launcher.isDeployed() || !launcher.hasDrone()) return

        sendPacketToServer(OpenWingDroneLauncherInventoryMessage)
        event.isCanceled = true
    }
}
