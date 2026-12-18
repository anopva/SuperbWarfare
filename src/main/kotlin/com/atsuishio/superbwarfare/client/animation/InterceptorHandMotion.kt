package com.atsuishio.superbwarfare.client.animation

import com.atsuishio.superbwarfare.config.client.InterceptorClientConfig as Options
import com.atsuishio.superbwarfare.client.InterceptorKeys
import com.atsuishio.superbwarfare.client.input.InterceptorControlsHandler
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.InterceptorItem
import com.atsuishio.superbwarfare.item.misc.InterceptorLauncherItem
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.core.particles.BlockParticleOption
import net.minecraft.core.particles.ParticleTypes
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

    // Keep the entire upper silhouette below the crosshair. Model units, before display scale.
    private const val AIM_EMPTY_Y = -1.65
    private const val AIM_LOADED_Y = -8.55
    private const val AIM_Z = -4.0

    private const val LAUNCH_KICK_DEG = 0.14
    private const val LAUNCH_KICK_TICKS = 11.0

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

    private var wall = 0.0
    private var wallGoal = 0.0
    private var inspectTick = -1
    private var inspectSide = 0.0
    private var inspectLift = 0.0
    private var mass = 0.0
    private var lagX = 0.0
    private var lagY = 0.0
    private var landing = 0.0
    private var previousFall = 0.0
    private var grounded = true
    private var motion = 0.0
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
        var pressed = false
        while (InterceptorKeys.inspect.consumeClick()) pressed = true
        val player = localPlayer
        if (player == null || player.mainHandItem.item !is InterceptorItem ||
            !mc.options.cameraType.isFirstPerson || mc.cameraEntity !== player) {
            inspectTick = -1
            wallGoal = 0.0
            return
        }
        if (mc.isPaused) return
        val held = player.mainHandItem
        val busy = InterceptorItem.isReloading(held) || InterceptorItem.isSpinningUp(held) ||
            InterceptorControlsHandler.isAiming || player.isSprinting || mc.screen != null ||
            drawTime > 0.01 || (InterceptorItem.isLaunched(held) &&
            clientGameTime() - (held.tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: 0L) < InterceptorItem.FIRE_TICKS)
        // Reuse vanilla's crosshair result. No extra ray casts or level queries.
        val hit = mc.hitResult as? BlockHitResult
        wallGoal = if (!busy && Options.WALL.get() && hit != null && hit.type == HitResult.Type.BLOCK)
            ((1.38 - player.eyePosition.distanceTo(hit.location)) / 0.86).coerceIn(0.0, 1.0) else 0.0
        if (busy || wallGoal > 0.2) inspectTick = -1
        else if (pressed && inspectTick < 0) {
            inspectTick = 0
        } else if (inspectTick >= 0) {
            inspectTick++
            if (inspectTick == 25) mc.soundManager.play(
                SimpleSoundInstance.forUI(ModSounds.INTERCEPTOR_RELOAD_READY.get(), 1.12f, 0.28f))
            if (inspectTick >= 52) inspectTick = -1
        }
        if (!InterceptorItem.isSpinningUp(held) || !Options.PARTICLES.get()) return
        val level = mc.level ?: return
        val elapsed = level.gameTime - (held.tag?.getLong(InterceptorItem.TAG_SPINUP_START) ?: return)
        // Four small pairs at most during the final 0.6 seconds, local player only.
        if (elapsed !in (InterceptorItem.SPINUP_TICKS - 12) until InterceptorItem.SPINUP_TICKS ||
            elapsed % 3L != 0L || !player.onGround() || player.isPassenger) return
        val state = level.getBlockState(player.blockPosition().below())
        if (state.isAir || !state.fluidState.isEmpty) return
        val dust = BlockParticleOption(ParticleTypes.BLOCK, state)
        val angle = player.yRot * Mth.DEG_TO_RAD + elapsed.toFloat() * 0.21f
        val dx = Mth.cos(angle).toDouble()
        val dz = Mth.sin(angle).toDouble()
        for (side in -1..1 step 2) {
            level.addParticle(dust, player.x + side * dx * 0.32, player.y + 0.09,
                player.z + side * dz * 0.32, side * dx * 0.11, 0.04, side * dz * 0.11)
        }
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
            wall = 0.0
            wallGoal = 0.0
            inspectTick = -1
            inspectSide = 0.0
            inspectLift = 0.0
            mass = loadFactor(player)
            lagX = 0.0
            lagY = 0.0
            landing = 0.0
            previousFall = 0.0
            grounded = player.onGround()
            motion = 0.0
            // как ClientEventHandler.resetGunStatus при взятии оружия: доставание с нуля, без прицеливания, спринт-поза 10 тиков не включается
            drawTime = 1.0
            noSprintTicks = 10f
            InterceptorControlsHandler.resetAim()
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
        val k = if (since < 4.0) smooth(since / 4.0) else 1.0 - smooth((since - 4.0) / (LAUNCH_KICK_TICKS - 4.0))
        event.pitch = (event.pitch - LAUNCH_KICK_DEG * Options.MOTION.get() * k * (1.0 - 0.5 * InterceptorControlsHandler.aimProgress)).toFloat()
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
    private fun smooth(v: Double): Double {
        val x = v.coerceIn(0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }

    private fun ease(k: Double, current: Double, target: Double): Double =
        current + (target - current) * (1.0 - exp(-k.coerceAtLeast(0.0)))

    private fun loadFactor(player: Player): Double {
        val stack = player.mainHandItem
        return if (stack.item is InterceptorLauncherItem || InterceptorItem.isLaunched(stack)) 0.0 else 1.0
    }

    private fun tick(player: Player) {
        if (mc.isPaused) return
        val delta = mc.deltaFrameTime.coerceIn(0f, 1.5f)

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
        // Small secondary movement, independent of aim direction and server state.
        val dt = delta.coerceIn(0f, 1.5f).toDouble()
        wall = ease(0.42 * dt, wall, wallGoal)
        val t = if (inspectTick < 0) 0.0 else inspectTick + mc.frameTime.toDouble()
        val lift = smooth(t / 10.0) * smooth((52.0 - t) / 12.0)
        val side = lift * (1.0 - 1.48 * smooth((t - 19.0) / 13.0))
        inspectSide = ease(0.75 * dt, inspectSide, side)
        inspectLift = ease(0.75 * dt, inspectLift, lift)
        mass = ease(0.42 * dt, mass, loadFactor(player))
        val turn = ClientEventHandler.turnRot
        val follow = (0.95 - 0.44 * mass) * dt
        lagX = ease(follow, lagX, turn[0].coerceIn(-4.0, 4.0))
        lagY = ease(follow, lagY, turn[1].coerceIn(-6.0, 6.0))
        val ground = player.onGround()
        if (!ground && player.deltaMovement.y < 0.0) {
            previousFall = maxOf(previousFall, -player.deltaMovement.y)
        }
        if (ground && !grounded) {
            landing = (previousFall - 0.14).coerceIn(0.0, 0.65)
            previousFall = 0.0
        } else landing = ease(0.45 * dt, landing, 0.0)
        grounded = ground
        val strength = when {
            InterceptorItem.isReloading(player.mainHandItem) || player.isSprinting -> 0.0
            player.isCrouching -> 0.45
            else -> 1.0
        }
        motion = ease(0.55 * dt, motion, strength)
        val w = WEIGHT + 0.35 * mass
        val held = player.mainHandItem
        val operating = InterceptorItem.isReloading(held) || InterceptorItem.isSpinningUp(held) ||
            (InterceptorItem.isLaunched(held) && clientGameTime() -
                (held.tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: 0L) in 0L until InterceptorItem.FIRE_TICKS)
        if (operating) noSprintTicks = 3f
        val sprintAnim = !operating && player.isSprinting && drawTime < 0.01 && noSprintTicks == 0f

        moveRotZ = if (!player.isSprinting && mc.options.keyUp.isDown) {
            ease(0.2 * times, moveRotZ, 0.14) * (1 - zt)
        } else {
            ease(0.2 * times, moveRotZ, 0.0) * (1 - zt)
        }

        if (operating) {
            val fade = exp(-0.56 * dt)
            sprintBasicRotX *= fade
            sprintBasicRotY *= fade
            sprintBasicRotZ *= fade
            sprintBasicPosX *= fade
            sprintBasicPosY *= fade
            sprintBasicPosZ *= fade
        } else if (sprintAnim && zt < 0.5) {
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
            sprintPosX = (1.7 - 0.24 * mass) * sin(PI * sprintTime) * sprintFadeTime
            sprintPosY = (0.8 * sin(2 * PI * sprintTime) - 0.11 * mass * sin(PI * sprintTime)) * sprintFadeTime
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
    fun apply(root: CoreGeoBone, left: Boolean, emptyItem: Boolean) {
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
        val free = (1.0 - zt) * (1.0 - drawTime)
        val show = free * inspectLift
        val tilt = free * inspectSide
        val near = free * wall
        root.posX += (-1.9 * show + 0.48 * tilt).toFloat()
        root.posY += (1.3 * show - 2.4 * near).toFloat()
        root.posZ += (1.1 * show + 1.8 * near).toFloat()
        root.rotZ += (0.50 * tilt + 0.11 * near).toFloat()
        root.rotY += (-0.38 * tilt + 0.12 * near).toFloat()
        root.rotX += (-0.14 * show - 0.32 * near).toFloat()
        val amount = Options.MOTION.get() * motion * (1.0 - zt) * (1.0 - drawTime) * (0.55 + 0.45 * mass)
        val breath = sin(0.71 * swayTime) * (1.0 - moveFadeTime)
        root.posY += ((0.065 * breath - 0.92 * landing - 0.12 * mass) * amount).toFloat()
        root.posX += ((0.025 * lagY + 0.045 * breath) * amount).toFloat()
        root.rotX += ((0.004 * lagX - 0.032 * landing) * amount).toFloat()
        root.rotZ += ((0.0045 * lagY + 0.003 * breath) * amount).toFloat()

        if (zt > 0.0) {
            val zp = AnimationCurves.EASE_IN_OUT_QUINT.apply(zt)
            val held = localPlayer?.mainHandItem
            val loaded = when {
                emptyItem -> 0.0
                held == null || !InterceptorItem.isLaunched(held) -> 1.0
                else -> {
                    val start = held.tag?.getLong(InterceptorItem.TAG_LAUNCH_TIME) ?: 0L
                    val age = (clientGameTime() - start).toDouble() + mc.frameTime
                    1.0 - smooth((age - InterceptorItem.DRONE_GONE_TICKS) / 8.0)
                }
            }
            // The left-hand display transforms differ between empty and fired stacks.
            val y = if (left) {
                val offset = if (emptyItem) -6.726 else -10.32
                (-2.0 - offset) / 0.385 - 9.65 - loaded * 6.90
            } else AIM_EMPTY_Y + loaded * (AIM_LOADED_Y - AIM_EMPTY_Y)
            root.posX += ((if (left) -15.48 else 2.2) * zp).toFloat()
            root.posY += (y * zp).toFloat()
            root.posZ += (AIM_Z * zp).toFloat()
        }
    }

    @JvmStatic
    fun reset(root: CoreGeoBone) {
        root.posX = 0f; root.posY = 0f; root.posZ = 0f
        root.rotX = 0f; root.rotY = 0f; root.rotZ = 0f
    }
}
