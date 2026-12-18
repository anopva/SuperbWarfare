package com.atsuishio.superbwarfare.client.input

import com.atsuishio.superbwarfare.client.InterceptorLaunchPrediction
import com.atsuishio.superbwarfare.client.InterceptorSpinSoundClient
import com.atsuishio.superbwarfare.client.animation.AnimationCurves
import com.atsuishio.superbwarfare.client.animation.InterceptorHandMotion
import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.network.message.send.InterceptorFireMessage
import com.atsuishio.superbwarfare.network.message.send.InterceptorHoldMessage
import org.lwjgl.glfw.GLFW
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.notInGame
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.CameraType
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.player.PlayerInteractEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

/**
 * Управление пусковой перехватчика: ЛКМ — выстрел (на пустой пусковой — перезарядка), ПКМ (удерживать) — прицеливание.
 *
 * Кнопки ловятся ТАК ЖЕ, как у оружия мода (ClickEventHandler): на [InputEvent.MouseButton.Pre] по клавишам
 * [ModKeyMappings.FIRE] / [ModKeyMappings.HOLD_ZOOM], событие отменяется, чтобы ваниль не била/не ломала/не использовала.
 * Раньше выстрел шёл через InteractionKeyMappingTriggered, который ваниль вызывает только после своих проверок
 * (missTime, hitResult, isHandsBusy), поэтому ЛКМ срабатывал не всегда.
 */
@EventBusSubscriber(modid = com.atsuishio.superbwarfare.Mod.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.FORGE)
object InterceptorControlsHandler {
    /** Приближение как у Glock 17: DEFAULT_ZOOM = 1.25 (fov /= 1 + zoomPos * (ZOOM - 1)) */
    private const val ZOOM = 1.25

    /** Вес пусковой в формуле скорости прицеливания, как у Glock 17 (Weight = 1): speed = 7 / (вес + 2) */
    private const val WEIGHT = 1.0

    /**
     * Аналог ClientEventHandler.zoomTime: 0.0 — не целится, 1.0 — прицелился полностью.
     * Растёт и падает ЛИНЕЙНО, как у пистолетов; кривая EASE_IN_OUT_QUINT (zoomPos) применяется там, где он используется.
     */
    @JvmStatic
    var aimProgress = 0.0
        private set

    /** Сброс при взятии пусковой в руку (как zoom = false и zoomTime = 0 в resetGunStatus) */
    @JvmStatic
    fun resetAim() {
        aiming = false
        aimProgress = 0.0
    }

    /** Нажата ли кнопка прицеливания (для остановки спринта, как `zoom` у пистолетов) */
    @JvmStatic
    val isAiming: Boolean get() = aiming

    /** Удерживается ли кнопка прицеливания (выставляем сами, т.к. событие кнопки отменено и ванильный keyUse не нажимается) */
    private var aiming = false


    private var heldButton = -1
    private var heldSlot = -1
    private var holdTicks = 0

    private var press = 0
    private var confirmed = false

    private fun releaseHold() {
        if (heldButton < 0) return
        heldButton = -1
        val player = localPlayer
        if (player != null && player.inventory.selected == heldSlot &&
            InterceptorItem.isLaunched(player.mainHandItem)) return
        InterceptorLaunchPrediction.cancel()
        if (player == null) return
        if (heldSlot in 0..8) {
            val stack = player.inventory.getItem(heldSlot)
            (stack.item as? InterceptorItem)?.finishHold(player, stack, false, press)
        }
        InterceptorSpinSoundClient.release(player)
        if (mc.connection != null) sendPacketToServer(InterceptorHoldMessage(false, heldSlot, press))
    }

    private fun heldInterceptor(): InterceptorItem? = localPlayer?.mainHandItem?.item as? InterceptorItem

    private fun matches(key: InputConstants.Key, button: Int) =
        key.type == InputConstants.Type.MOUSE && key.value == button

    // The base mod handles R at NORMAL priority. Leave reload dispatch to it.
    @SubscribeEvent(priority = EventPriority.HIGH)
    fun beforeReload(event: InputEvent.Key) {
        if (event.action == GLFW.GLFW_PRESS && event.key >= 0 &&
            event.key == ModKeyMappings.RELOAD.key.value && !notInGame && heldInterceptor() != null) {
            syncInterceptorSlot()
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    fun onMouseButton(event: InputEvent.MouseButton.Pre) {
        if (event.action == InputConstants.RELEASE && event.button == heldButton) {
            releaseHold()
            return
        }
        if (notInGame) return
        val player = localPlayer ?: return
        if (player.isSpectator) return

        // отпускание: сбрасываем прицеливание независимо от того, что в руке
        if (event.action == InputConstants.RELEASE) {
            if (aiming && matches(ModKeyMappings.HOLD_ZOOM.key, event.button)) {
                aiming = false
                event.isCanceled = true
            }
            return
        }
        if (event.action != InputConstants.PRESS) return

        val stack = player.mainHandItem
        val item = stack.item as? InterceptorItem ?: return
        if (player.hasEffect(ModMobEffects.SHOCK.get())) return

        if (matches(ModKeyMappings.FIRE.key, event.button)) {
            // ЛКМ: вместо удара/ломания блока — выстрел (или перезарядка, если пусковая пуста)
            event.isCanceled = true
            // заряжена -> выстрел; пустая -> сервер сам начнёт перезарядку (как по R)
            if (heldButton >= 0) return
            syncInterceptorSlot()
            val nextPress = if (press == Int.MAX_VALUE) 1 else press + 1
            val fired = item.tryFire(player.level(), player, stack, nextPress)
            // звук раскрутки играем сразу на клиенте (без задержки на пинг); сервер этому игроку его не шлёт
            if (fired) {
                press = nextPress
                confirmed = false
                heldButton = event.button
                heldSlot = player.inventory.selected
                holdTicks = 0
                InterceptorSpinSoundClient.start(player)
                sendPacketToServer(InterceptorFireMessage(heldSlot, press))
            } else if (item.canStartReload(stack)) {
                sendPacketToServer(InterceptorFireMessage(player.inventory.selected, 0))
            }
        } else if (matches(ModKeyMappings.HOLD_ZOOM.key, event.button)) {
            // ПКМ: только прицеливание, взаимодействия с блоками и сущностями не нужны
            event.isCanceled = true
            aiming = true
        }
    }

    /** Подстраховка: сменили предмет / открыли меню — прицеливание выключается */
    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        if (heldButton >= 0) {
            val player = localPlayer
            if (notInGame || player == null || !player.isAlive || player.isSpectator ||
                player.inventory.selected != heldSlot || heldInterceptor() == null ||
                player.hasEffect(ModMobEffects.SHOCK.get()) ||
                GLFW.glfwGetMouseButton(mc.window.window, heldButton) != GLFW.GLFW_PRESS) {
                releaseHold()
            } else if (!mc.isPaused) {
                val stack = player.mainHandItem
                holdTicks++
                if (InterceptorItem.isLaunched(stack)) {
                    heldButton = -1
                } else if ((!InterceptorItem.isSpinningUp(stack) && holdTicks >= 10) ||
                    holdTicks > InterceptorItem.SPINUP_TICKS + 60L) {
                    releaseHold()
                } else if (!confirmed && holdTicks >= InterceptorItem.SPINUP_TICKS) {
                    confirmed = true
                    sendPacketToServer(InterceptorHoldMessage(true, heldSlot, press))
                    InterceptorLaunchPrediction.beginBridge(player)
                }
            }
        }
        if (aiming) {
            val zoom = ModKeyMappings.HOLD_ZOOM.key
            if (notInGame || heldInterceptor() == null || localPlayer?.isAlive != true ||
                zoom.type != InputConstants.Type.MOUSE || zoom.value !in 0..GLFW.GLFW_MOUSE_BUTTON_LAST ||
                GLFW.glfwGetMouseButton(mc.window.window, zoom.value) != GLFW.GLFW_PRESS) aiming = false
        }
        // как у пистолетов (ClientEventHandler.handlePlayerSprint): при прицеливании спринт выключается
        if (aiming) localPlayer?.isSprinting = false
    }

    /** Запасной путь (другие моды, клавиши не на мыши): ванильные действия кнопок с пусковой в руке всё равно отключены */
    @SubscribeEvent
    fun onInteractionKey(event: InputEvent.InteractionKeyMappingTriggered) {
        if (heldInterceptor() == null) return
        if (event.isAttack || event.isUseItem) {
            event.isCanceled = true
            event.setSwingHand(false)
        }
    }

    /** Удерживаемая ЛКМ не должна начинать ломать блок */
    @SubscribeEvent
    fun onLeftClickBlock(event: PlayerInteractEvent.LeftClickBlock) {
        if (!event.level.isClientSide || event.entity !== localPlayer) return
        if (event.entity.mainHandItem.item is InterceptorItem) event.isCanceled = true
    }

    /** Плавное приближение при удержании ПКМ (только для мира: руку приближать не нужно) */
    @SubscribeEvent
    fun onComputeFov(event: ViewportEvent.ComputeFov) {
        val player = localPlayer ?: return
        if (event.camera.entity !== player || !event.usedConfiguredFov()) return

        val held = heldInterceptor()
        // во время перезарядки руки заняты — прицеливание не работает
        // (у Glock ZOOM_RELOAD = true, то есть пистолет целится и при перезарядке; здесь оставлено выключенным:
        //  анимация reload двигает руки и дрон. Чтобы было как у пистолета, убрать `!reloading`)
        val reloading = held != null && InterceptorItem.isReloading(player.mainHandItem)
        // как handleWeaponZoom: целиться можно только после доставания (drawTime < 0.01)
        val wants = held != null && aiming && !reloading && mc.screen == null && InterceptorHandMotion.drawTime < 0.01

        // те же формулы, что в ClientEventHandler.handleWeaponZoom
        val times = 5 * mc.deltaFrameTime.toDouble()
        val speed = 7.0 / (WEIGHT + 2)
        aimProgress = if (wants) {
            (aimProgress + 0.03 * speed * times).coerceIn(0.0, 1.0)
        } else {
            (aimProgress - 0.04 * speed * times).coerceIn(0.0, 1.0)
        }
        if (aimProgress <= 0.0) return

        // как у оружия: fov /= 1 + zoomPos * (customZoom - 1), zoomPos = EASE_IN_OUT_QUINT(zoomTime)
        val zoomPos = AnimationCurves.EASE_IN_OUT_QUINT.apply(aimProgress)
        if (mc.options.cameraType.isFirstPerson) {
            event.fov = event.fov / (1.0 + zoomPos * (ZOOM - 1.0))
        } else if (mc.options.cameraType == CameraType.THIRD_PERSON_BACK) {
            event.fov = event.fov / (1.0 + zoomPos * 0.01)
        }
    }
}

// Keep the vanilla selected-slot cache and packet order in sync for raw mouse input.
interface InterceptorSlotSync {
    fun sbwSyncInterceptorSlot()
}

internal fun syncInterceptorSlot() {
    (mc.gameMode as? InterceptorSlotSync)?.sbwSyncInterceptorSlot()
}
