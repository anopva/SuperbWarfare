package com.atsuishio.superbwarfare.client.animation

import com.atsuishio.superbwarfare.client.input.InterceptorControlsHandler
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RenderHandEvent
import net.minecraftforge.client.event.ViewportEvent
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

    /** Скорость доставания относительно формулы пистолета (1.0 — как у Glock по формуле, меньше — медленнее). */
    private const val DRAW_SPEED_FACTOR = 0.45

    // Прицеливание как у пистолета (у Glock: gun.setPos(1.23, 1.43, 7) * zoomPos). Единицы — пиксели модели.
    // Значения подобраны по геометрии и display-трансформу, в игре при необходимости подкрутить:
    // AIM_X — вправо/влево, AIM_Y — вверх/вниз, AIM_Z — к камере, AIM_DIP — «просадка» в середине движения.
    private const val AIM_X = 2.0
    private const val AIM_Y = 2.0
    private const val AIM_Z = 6.0
    private const val AIM_DIP = 0.2
    /** Во сколько раз гасятся покачивание и ходьба при полном прицеливании */
    private const val AIM_SWAY_DAMP = 0.7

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
            drawTime = 1.0
        }
        tick(player)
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

        // draw
        val drawSpeed = 20 / (WEIGHT + 5)
        drawTime = (drawTime - (0.2 * drawSpeed * DRAW_SPEED_FACTOR * delta * drawTime).coerceAtLeast(0.0008 * delta * DRAW_SPEED_FACTOR)).coerceAtLeast(0.0)

        // sway
        swayTime += 0.05 * 2 * delta.coerceAtMost(0.8f)
        swayX = -0.008 * sin(swayTime)
        swayY = 0.125 * sin(swayTime - 1.585) - 3 * moveRotZ

        // move
        val times = 3.7f * delta.coerceAtMost(0.8f)
        val moveSpeed = player.deltaMovement.horizontalDistance()
        val animSpeed = if (player.onGround()) (if (player.isSprinting) 1.8 else 2.0) else 0.005
        val w = WEIGHT.coerceIn(1.0, 50.0)
        val sprintAnim = player.isSprinting && drawTime < 0.01

        moveRotZ = if (!player.isSprinting && mc.options.keyUp.isDown) {
            ease(0.2 * times, moveRotZ, 0.14)
        } else {
            ease(0.2 * times, moveRotZ, 0.0)
        }

        if (sprintAnim) {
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

        movePosX = 0.2 * sin(1 * PI * moveTime) * moveFadeTime
        movePosY = -0.135 * sin(2 * PI * (moveTime - 0.25)) * moveFadeTime

        val left = mc.options.keyLeft.isDown
        val right = mc.options.keyRight.isDown
        var pos = 0.0
        if (left) pos = -0.04
        if (right) pos = 0.04
        if (left && right) pos = 0.0
        movePosHorizon = ease(0.1 * times, movePosHorizon, pos)

        val velocity = player.deltaMovement.y + 0.078
        velocityY = ease(0.23 * times, velocityY, velocity).coerceIn(-0.8, 0.8)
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

        root.posX = (movePosX + basicSprintPosX + sprintPosX + 20 * drawTime + 9.3f * movePosHorizon).toFloat()
        root.posY = (walkPosY + basicSprintPosY + sprintPosY - 40 * drawTime - 2f * velocityY).toFloat()
        root.posZ = basicSprintPosZ
        root.rotX = (swayX + basicSprintRotX - Mth.DEG_TO_RAD * 60 * drawTime - 0.15f * velocityY + Mth.DEG_TO_RAD * turn[0]).toFloat()
        root.rotY = (walkRotY + basicSprintRotY + (0.2f * sprintBasicPosX) + Mth.DEG_TO_RAD * 300 * drawTime + Mth.DEG_TO_RAD * turn[1]).toFloat()
        root.rotZ = (walkRotZ + basicSprintRotZ + moveRotZ + Mth.DEG_TO_RAD * 90 * drawTime + 2.7f * movePosHorizon + Mth.DEG_TO_RAD * turn[2]).toFloat()

        // прицеливание (ПКМ): модель уезжает на линию взгляда, качание затухает
        val aim = InterceptorControlsHandler.aimProgress
        if (aim > 0.0) {
            val p = AnimationCurves.EASE_IN_OUT_QUINT.apply(aim)
            val pz = AnimationCurves.PARABOLA.apply(aim)
            val calm = (1.0 - AIM_SWAY_DAMP * p).toFloat()
            root.posX = root.posX * calm + (AIM_X * p).toFloat()
            root.posY = root.posY * calm + (AIM_Y * p - AIM_DIP * pz).toFloat()
            root.posZ = root.posZ * calm + (AIM_Z * p + 0.3 * pz).toFloat()
            root.rotX = root.rotX * calm
            root.rotY = root.rotY * calm
            root.rotZ = root.rotZ * calm
        }
    }

    @JvmStatic
    fun reset(root: CoreGeoBone) {
        root.posX = 0f; root.posY = 0f; root.posZ = 0f
        root.rotX = 0f; root.rotY = 0f; root.rotZ = 0f
    }
}
