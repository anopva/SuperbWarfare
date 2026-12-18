package com.atsuishio.superbwarfare.client.animation

import com.atsuishio.superbwarfare.client.input.InterceptorControlsHandler
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.CameraType
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RenderHandEvent
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import software.bernie.geckolib.core.animatable.model.CoreGeoBone
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Покачивание / ходьба / спринт / доставание перехватчика в первом лице — копия формул
 * ClientEventHandler.handleWeaponSway / handleWeaponMove / handleWeaponDraw / gunRootMove
 * для пистолета (вес Glock = 1, без прицеливания, стрельбы и перезарядки).
 * Своё состояние, чтобы не трогать ClientEventHandler (там всё завязано на GunItem).
 */
@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.FORGE, value = [Dist.CLIENT])
object InterceptorHandMotion {
    private const val WEIGHT = 1.0

    // Прицеливание: смещение модели на линию взгляда. У Glock это gun.setPos(1.23, 1.43, 7) * zoomPos
    // с «просадкой» -0.2 * zoomPosZ по Y и +0.3 * zoomPosZ по Z; у пусковой своя геометрия, поэтому X/Y/Z подобраны
    // отдельно (единицы — пиксели модели), а кривые (EASE_IN_OUT_QUINT / PARABOLA), AIM_DIP и AIM_DIP_Z — как у пистолета.
    // AIM_X — вправо/влево, AIM_Y — вверх/вниз, AIM_Z — к камере.
    private const val AIM_X = 2.0
    private const val AIM_Y = 5.2
    private const val AIM_Z = 6.0
    private const val AIM_DIP = 0.2
    private const val AIM_DIP_Z = 0.3

    /** Толчок камеры при пуске: градусов вверх в пике и сколько тиков длится (в прицеливании гасится вдвое) */
    private const val LAUNCH_KICK_DEG = 1.2
    private const val LAUNCH_KICK_TICKS = 8.0

    private var swayTime = 0.0
    private var swayX = 0.0
    private var swayY = 0.0
    private var moveTime = 0.0
    private var sprintTime = 0.0
    private var moveFadeTime = 0.0
    private var sprintFadeTime = 0.0
    private var movePosX = 0.0
    private var movePosY = 0.0
    private var movePosHorizon = 0.0
    private var moveRotZ = 0.0
    private var velocityY = 0.0
    private var sprintPosX = 0.0
    private var sprintPosY = 0.0
    private var sprintBasicRotX = 0.0
    private var sprintBasicRotY = 0.0
    private var sprintBasicRotZ = 0.0
    private var sprintBasicPosX = 0.0
    private var sprintBasicPosY = 0.0
    private var sprintBasicPosZ = 0.0

    /** 1.0 сразу после взятия в руку -> 0.0 (как drawTime у пистолетов) */
    @JvmStatic
    var drawTime = 1.0
        private set

    private var wasHolding = false
    private var lastSlot = -1

    /** Как ClientEventHandler.noSprintTicks: пока > 0, поза спринта не включается (после прицеливания держится ещё несколько тиков) */
    private var noSprintTicks = 0f

    /** Раз в тик клиента: после прицеливания спринт-поза возвращается не сразу (как у пистолетов) */
    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        if (InterceptorControlsHandler.isAiming) noSprintTicks = 3f
        if (noSprintTicks > 0) noSprintTicks--
    }

    /** Игровое время клиента (для анимации выстрела в InterceptorItem) */
    @JvmStatic
    fun clientGameTime(): Long = mc.level?.gameTime ?: 0L

    @SubscribeEvent
    fun onCamera(event: ViewportEvent.ComputeCameraAngles) {
        val player = localPlayer ?: return
        if (event.camera.entity !== player) return
        if (player.mainHandItem.item !is InterceptorItem) {
            wasHolding = false
            return
        }
        // доставание — при взятии в руку и при смене слота (в т.ч. на вторую пусковую)
        val slot = player.inventory.selected
        if (!wasHolding || slot != lastSlot) {
            wasHolding = true
            lastSlot = slot
            // как ClientEventHandler.resetGunStatus при взятии оружия: доставание с нуля, без прицеливания, спринт-поза 10 тиков не включается
            drawTime = 1.0
            noSprintTicks = 10f
            InterceptorControlsHandler.resetAim()
            // шорох и щелчок при доставании (как у пистолетов); играем локально, без пакета и без задержки на пинг
            mc.soundManager.play(SimpleSoundInstance.forUI(ModSounds.INTERCEPTOR_DRAW.get(), 1.0f, 0.9f))
        }
        tick(player)
        launchKick(event, player)
    }

    /**
     * Отдача пуска на камеру: короткий рывок взгляда вверх (нарастает за ~1 тик, спадает за ~7 тиков). Только отрисовка,
     * прицел и сам угол игрока не меняются. Только первое лицо. Отсчёт от TAG_LAUNCH_TIME, который пишет сервер при отделении дрона.
     */
    private fun launchKick(event: ViewportEvent.ComputeCameraAngles, player: Player) {
        if (mc.options.cameraType != CameraType.FIRST_PERSON) return
        val stack = player.mainHandItem
        if (!InterceptorItem.isLaunched(stack)) return
        val start = stack.tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: return
        val since = (clientGameTime() - start) + event.partialTick
        if (since < 0.0 || since > LAUNCH_KICK_TICKS) return
        val k = if (since < 1.0) since else (1.0 - (since - 1.0) / (LAUNCH_KICK_TICKS - 1.0)).let { it * it }
        event.pitch = (event.pitch - LAUNCH_KICK_DEG * k * (1.0 - 0.5 * InterceptorControlsHandler.aimProgress)).toFloat()
    }

    /** Как у пистолетов: пока идёт доставание, ванильную руку не рисуем */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onRenderHand(event: RenderHandEvent) {
        val player = localPlayer ?: return
        if (player.mainHandItem.item !is InterceptorItem) return
        // вторая рука, как у пистолетов, не рисуется: левая уже есть на модели
        if (event.hand == InteractionHand.OFF_HAND || drawTime > 0.15) {
            event.isCanceled = true
        }
    }

    private fun isMoving(player: Player): Boolean =
        mc.options.keyLeft.isDown || mc.options.keyRight.isDown ||
                mc.options.keyUp.isDown || mc.options.keyDown.isDown || player.isSprinting

    /**
     * Экспоненциальное сглаживание: фактор 1 - e^(-k) всегда в 0..1, поэтому значение не перелетает цель
     * (у обычного lerp при k >= 1 перелёт + coerceIn давали мгновенный сброс), и результат не зависит от частоты кадров.
     */
    private fun ease(k: Double, current: Double, target: Double): Double =
        current + (target - current) * (1.0 - exp(-k.coerceAtLeast(0.0)))

    private fun tick(player: Player) {
        val delta = mc.deltaFrameTime

        // draw: ровно ClientEventHandler.handleWeaponDraw (speed = 20 / (вес + 5), нижний порог шага 0.0008 не зависит от delta)
        val drawSpeed = 20 / (WEIGHT + 5)
        drawTime = (drawTime - (0.2 * drawSpeed * delta * drawTime).coerceAtLeast(0.0008)).coerceAtLeast(0.0)

        // zoomTime пистолетов: линейный 0..1 (см. InterceptorControlsHandler)
        val zt = InterceptorControlsHandler.aimProgress
        // как handleWeaponZoom: у прицеленного оружия спринт-поза гаснет ещё на несколько тиков
        if (AnimationCurves.EASE_IN_OUT_QUINT.apply(zt) > 0.8) noSprintTicks = 5f

        // sway
        swayTime += 0.05 * 2 * delta.coerceAtMost(0.8f)
        swayX = -0.008 * sin(swayTime) * (1 - 0.95 * zt)
        swayY = 0.125 * sin(swayTime - 1.585) * (1 - 0.95 * zt) - 3 * moveRotZ

        // move
        val times = 3.7f * delta.coerceAtMost(0.8f)
        val moveSpeed = player.deltaMovement.horizontalDistance()
        val animSpeed = if (player.onGround()) (if (player.isSprinting) 1.8 else 2.0) else 0.005
        val w = WEIGHT.coerceIn(1.0, 50.0)
        val sprintAnim = player.isSprinting && drawTime < 0.01 && noSprintTicks == 0f

        moveRotZ = if (!player.isSprinting && mc.options.keyUp.isDown) {
            ease(0.2 * times, moveRotZ, 0.14) * (1 - zt)
        } else {
            ease(0.2 * times, moveRotZ, 0.0) * (1 - zt)
        }

        if (sprintAnim && zt < 0.5) {
            sprintBasicRotX = ease(0.3f * times / (w + 4), sprintBasicRotX, 1.0).coerceIn(0.0, 1.0)
            sprintBasicRotY = ease(0.18f * times / (w + 4), sprintBasicRotY, 1.0).coerceIn(0.0, 1.0)
            sprintBasicRotZ = ease(0.3f * times / (w + 4), sprintBasicRotZ, 1.0).coerceIn(0.0, 1.0)
            sprintBasicPosX = ease(0.8f * times / (w + 4), sprintBasicPosX, 1.0).coerceIn(0.0, 1.0)
            sprintBasicPosY = ease(0.25f * times / (w + 4), sprintBasicPosY, 1.0).coerceIn(0.0, 1.0)
            sprintBasicPosZ = ease(0.8f * times / (w + 4), sprintBasicPosZ, 1.0).coerceIn(0.0, 1.0)
        } else {
            sprintBasicRotX = ease(0.12 * times / w, sprintBasicRotX, 0.0).coerceIn(0.0, 1.0)
            sprintBasicRotY = ease(0.09 * times / w, sprintBasicRotY, 0.0).coerceIn(0.0, 1.0)
            sprintBasicRotZ = ease(0.12 * times / w, sprintBasicRotZ, 0.0).coerceIn(0.0, 1.0)
            sprintBasicPosX = ease(0.09 * times / w, sprintBasicPosX, 0.0).coerceIn(0.0, 1.0)
            sprintBasicPosY = ease(0.09 * times / w, sprintBasicPosY, 0.0).coerceIn(0.0, 1.0)
            sprintBasicPosZ = ease(0.09 * times / w, sprintBasicPosZ, 0.0).coerceIn(0.0, 1.0)
        }

        if (isMoving(player)) {
            moveTime += 0.15 * animSpeed * times * moveSpeed
            sprintTime += 0.15 * animSpeed * times * moveSpeed * (if (player.isSprinting) sprintBasicPosX else 1.0)
            moveFadeTime = ease(0.13 * times, moveFadeTime, 1.0)
        } else {
            moveFadeTime = ease(0.1 * times, moveFadeTime, 0.0)
        }

        if (sprintAnim) {
            sprintFadeTime = if (player.onGround()) {
                ease(0.08 * times, sprintFadeTime, 1.0)
            } else {
                ease(0.15 * times, sprintFadeTime, 0.0)
            }
            sprintPosX = 2 * sin(1 * PI * sprintTime) * sprintFadeTime
            sprintPosY = 1 * sin(2 * PI * sprintTime) * sprintFadeTime
        } else {
            sprintPosX = ease(0.1 * times, sprintPosX, 0.0)
            sprintPosY = ease(0.1 * times, sprintPosY, 0.0)
            sprintFadeTime = ease(0.1 * times, sprintFadeTime, 0.0)
        }

        movePosX = 0.2 * sin(1 * PI * moveTime) * (1 - 0.4 * zt) * moveFadeTime
        movePosY = -0.135 * sin(2 * PI * (moveTime - 0.25)) * (1 - 0.4 * zt) * moveFadeTime

        val left = mc.options.keyLeft.isDown
        val right = mc.options.keyRight.isDown
        var pos = 0.0
        if (left) pos = -0.04
        if (right) pos = 0.04
        if (left && right) pos = 0.0
        movePosHorizon = ease(0.1 * times, movePosHorizon, pos * (1 - 1 * zt))

        val velocity = player.deltaMovement.y + 0.078
        velocityY = (ease(0.23 * times, velocityY, velocity) * (1 - 0.5 * zt)).coerceIn(-0.8, 0.8)
    }

    /** Применить к кости root (аналог ClientEventHandler.gunRootMove с параметрами Glock 17: 4, 2, 3) */
    @JvmStatic
    fun apply(root: CoreGeoBone) {
        val turn = ClientEventHandler.turnRot

        val basicSprintPosX = (sprintBasicPosX * (1.5 + 4)).toFloat()
        val basicSprintPosY =
            (sprintBasicPosY * (-2.35 + 2 - 8 * AnimationCurves.PARABOLA.apply(sprintBasicPosY))).toFloat()
        val basicSprintPosZ = (sprintBasicPosZ * (-0.55 + 3)).toFloat()
        val basicSprintRotX = (sprintBasicRotX * 39 * Mth.DEG_TO_RAD).toFloat()
        val basicSprintRotY = (sprintBasicRotY * 35.6 * Mth.DEG_TO_RAD).toFloat()
        val basicSprintRotZ = (sprintBasicRotZ * 34.7 * Mth.DEG_TO_RAD).toFloat()

        val walkPosY = (swayY + movePosY).toFloat()
        val walkRotY = (0.2f * movePosX).toFloat()
        val walkRotZ = (0.2f * movePosX).toFloat()

        // Всё как в ClientEventHandler.gunRootMove (i = 1): при прицеливании движение гасится по zoomTime
        val zt = InterceptorControlsHandler.aimProgress
        root.posX = ((movePosX + basicSprintPosX + sprintPosX + 20 * drawTime + 9.3f * movePosHorizon) * (1 - 0.5 * zt)).toFloat()
        root.posY = ((walkPosY + basicSprintPosY + sprintPosY - 40 * drawTime - 2f * velocityY) * (1 - 0.5 * zt)).toFloat()
        root.posZ = (basicSprintPosZ * (1 - 1 * zt)).toFloat()
        root.rotX = ((swayX + basicSprintRotX - Mth.DEG_TO_RAD * 60 * drawTime - 0.15f * velocityY) * (1 - 0.5 * zt) +
                Mth.DEG_TO_RAD * turn[0] * (1 - 0.75 * zt)).toFloat()
        root.rotY = ((walkRotY + basicSprintRotY + (0.2f * sprintBasicPosX) + Mth.DEG_TO_RAD * 300 * drawTime) * (1 - 0.75 * zt) +
                Mth.DEG_TO_RAD * turn[1] * (1 - 0.75 * zt)).toFloat()
        root.rotZ = ((walkRotZ + basicSprintRotZ + moveRotZ + Mth.DEG_TO_RAD * 90 * drawTime + 2.7f * movePosHorizon) * (1 - 0.5 * zt) +
                Mth.DEG_TO_RAD * turn[2] * (1 - 1 * zt)).toFloat()

        // прицеливание: модель уезжает на линию взгляда (zoomPos / zoomPosZ как у пистолетов)
        if (zt > 0.0) {
            val zp = AnimationCurves.EASE_IN_OUT_QUINT.apply(zt)
            val zpz = AnimationCurves.PARABOLA.apply(zt)
            root.posX += (AIM_X * zp).toFloat()
            root.posY += (AIM_Y * zp - AIM_DIP * zpz).toFloat()
            root.posZ += (AIM_Z * zp + AIM_DIP_Z * zpz).toFloat()
        }
    }

    @JvmStatic
    fun reset(root: CoreGeoBone) {
        root.posX = 0f; root.posY = 0f; root.posZ = 0f
        root.rotX = 0f; root.rotY = 0f; root.rotZ = 0f
    }
}
