package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.client.animation.AnimationPlayType
import com.atsuishio.superbwarfare.client.animation.entity.BasicProjectileAnimationInstance
import com.atsuishio.superbwarfare.client.InterceptorEngineSoundClient
import com.atsuishio.superbwarfare.config.server.InterceptorConfig
import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.CustomExplosion
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.config.server.ExplosionConfig
import com.atsuishio.superbwarfare.tools.SeekTool
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Item
import net.minecraft.world.level.Level
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin

/**
 * Дрон-перехватчик.
 *
 * После запуска сам ищет цель — FPV-дрон ([DroneEntity]) или крылатый дрон ([WingDroneEntity]) —
 * в зоне [SEARCH_RADIUS_H] блоков по длине и ширине и [SEARCH_RADIUS_V] блоков по высоте вокруг себя,
 * наводится на ближайшую и взрывается при попадании (взрыв как у гранаты M67).
 * Взлёт: вертикально на высоту SEARCH_RADIUS_V над местом запуска с учётом потолка мира, затем
 * цель ищет по всем сторонам. Как только цель найдена — сразу наводится на неё, справа она или слева.
 * Цель выбирается не просто по близости, а по «стоимости перехвата»: учитываются дистанция, угол разворота и движение цели.
 * Если цель потеряна или сбита — ищет следующую.
 * Захват цели: писк владельцу и вспышка частиц; при потере цели — тихий сигнал.
 * Подрыв: при сближении до [FUSE_DISTANCE] или в точке наибольшего сближения (дистанция пошла расти ближе [PROXIMITY_FUSE_DISTANCE]).
 * Пока цели нет — держит круг на высоте патрулирования; если цель не нашлась за [SEARCH_TIMEOUT] тиков —
 * дрон выполняет самоподрыв на высоте патруля.
 *
 * У дрона есть своё здоровье ([MAX_HEALTH]) и хитбокс (см. [DestroyableProjectile]): его можно сбить оружием
 * мода и любым другим уроном, в том числе взрывом или касанием другого перехватчика.
 * Другие перехватчики дрон как цель не выбирает (только FPV и крылатые дроны). При потере всего здоровья дрон взрывается там, где его сбили.
 */
open class InterceptorDroneEntity : DestroyableProjectile, BasicGeoProjectileEntity {
    constructor(type: EntityType<out InterceptorDroneEntity>, level: Level) : super(type, level)

    constructor(shooter: LivingEntity?, level: Level) : super(ModEntities.INTERCEPTOR_DRONE.get(), shooter, level) {
        entityData.set(OWNER_ID, shooter?.id ?: -1)
    }

    /** Клиентская анимация: вращение винтов (animations/bedrock/projectile/interceptor_drone.animation.json) */
    val anim: BasicProjectileAnimationInstance<*>? =
        if (this.level().isClientSide) BasicProjectileAnimationInstance(this, true) else null

    override fun getAnimationInstance() = this.anim

    /** Клиент получил FALLING = true: мотор заглох, винты плавно останавливаются и замирают */
    override fun onSyncedDataUpdated(key: EntityDataAccessor<*>) {
        super.onSyncedDataUpdated(key)
        if (key == FALLING && falling) {
            anim?.context?.playAnimation("animation.projectile.fall", AnimationPlayType.PLAY_ONCE_HOLD)
        }
    }

    /** UUID захваченной цели ("" — цели нет) */
    private var targetUuid: String = ""

    /** Режим выбора цели, заданный пусковой: all / nearest / fastest. */
    private var targetMode: Int = TARGET_MODE_ALL

    fun setTargetMode(mode: Int) {
        targetMode = mode.coerceIn(TARGET_MODE_ALL, TARGET_MODE_LAST)
        entityData.set(TARGET_MODE_DATA, targetMode)
    }

    /** Текущий режим для HUD владельца (синхронизируется с сервера). */
    val hudTargetMode: Int get() = entityData.get(TARGET_MODE_DATA)

    /** UUID цели, по которой считаются [lockTicks] и [prevLos] (чтобы сбросить их при смене цели) */
    private var lockedUuid: String = ""

    /** Сколько тиков дрон наводится на текущую цель: от этого зависит, насколько круто он может поворачивать */
    private var lockTicks: Int = 0

    /** Линия визирования (единичный вектор дрон → цель) в прошлом тике; по её повороту работает пропорциональная навигация */
    private var prevLos: Vec3? = null

    /** Центр круга облёта и его высота (null — облёт ещё не начат или цель только что потеряна) */
    private var loiterCenter: Vec3? = null
    private var loiterY = Double.NaN
    private var patrolTicks = 0
    private var timedOut = false
    private var searchStartAge = 0L
    private var departureYaw = 0.0
    private var departurePitch = 0.0

    private var carryX = 0.0
    private var carryZ = 0.0

    fun prepareDeparture(yaw: Float, pitch: Float) {
        // Keep the launcher's horizontal motion for the first few ticks.
        val shooter = owner
        if (shooter != null) {
            carryX = (shooter.x - shooter.xo).coerceIn(-0.3, 0.3)
            carryZ = (shooter.z - shooter.zo).coerceIn(-0.3, 0.3)
        }
        departureYaw = Math.toRadians(yaw.toDouble() + 90.0)
        departurePitch = Math.toRadians((8.0 - pitch.toDouble() * 0.75).coerceIn(6.0, 76.0))
        loiterY = minOf(y + SEARCH_RADIUS_V, level().maxBuildHeight - 2.0)
        deltaMovement = climbStep(0, loiterY - y)
    }

    // Shared by the short obstruction check and real movement. No extra network state.
    fun clearDeparture(): Boolean {
        var start = position()
        for (age in 0..6) {
            val end = start.add(climbStep(age, loiterY - start.y))
            val hit = level().clip(ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
            if (hit.type != net.minecraft.world.phys.HitResult.Type.MISS) return false
            start = end
        }
        return true
    }

    private fun climbStep(age: Int, remaining: Double): Vec3 {
        val t = ((age - 3) / 17.0).coerceIn(0.0, 1.0)
        val lift = t * t * (3.0 - 2.0 * t)
        // Quadratic take-off, matched to a linear climb at tick 16.
        val ramp = minOf(age, 16).toDouble()
        val speed = minOf(CRUISE_SPEED, 0.085 + 0.018 * ramp + 0.0031875 * ramp * ramp +
            ACCELERATION * maxOf(0, age - 16))
        val vertical = Math.PI * 0.5
        val pitch = departurePitch + (vertical - departurePitch) * lift
        val margin = (remaining / (speed * 6.0)).coerceIn(0.0, 1.0)
        val angle = minOf(pitch, vertical * Math.sqrt(margin))
        if (angle >= vertical) return Vec3(0.0, speed, 0.0)
        val up = minOf(remaining.coerceAtLeast(0.0), speed * sin(angle))
        val forward = Math.sqrt(maxOf(0.0, speed * speed - up * up))
        val fade = (1.0 - age / 10.0).coerceIn(0.0, 1.0)
        val carry = fade * fade * (3.0 - 2.0 * fade)
        val dx = cos(departureYaw)
        val dz = sin(departureYaw)
        // Do not let a backwards step reverse the model during the slow release.
        val inherited = (carryX * dx + carryZ * dz) * carry
        val adjusted = forward + maxOf(0.0, -0.5 * forward - inherited)
        return Vec3(adjusted * dx + carryX * carry, up, adjusted * dz + carryZ * carry)
    }
    val isClimbing: Boolean get() = entityData.get(CLIMBING)

    /** Дистанция до цели в прошлом тике (для подрыва в точке наибольшего сближения); MAX_VALUE — ещё не измерялась */
    private var prevDist: Double = Double.MAX_VALUE

    /** Цель не найдена: дрон падает без тяги (синхронизируется с клиентом — нужно для звука мотора) */
    private var falling: Boolean
        get() = entityData.get(FALLING)
        set(value) = entityData.set(FALLING, value)

    override fun defineSynchedData() {
        super.defineSynchedData()
        entityData.define(FALLING, false)
        entityData.define(CLIMBING, true)
        entityData.define(LOCK_TARGET_ID, -1)
        entityData.define(OWNER_ID, -1)
        entityData.define(TARGET_MODE_DATA, TARGET_MODE_ALL)
    }

    /** Entity id захваченной цели (-1 — цели нет, дрон ищет). Нужен клиенту для HUD владельца */
    val lockTargetId: Int get() = entityData.get(LOCK_TARGET_ID)

    /** Entity id владельца (-1 — неизвестен). Клиент по нему понимает, чей это дрон */
    val ownerEntityId: Int get() = entityData.get(OWNER_ID)

    /** Мотор заглох и дрон падает (для HUD) */
    val isOutOfFuel: Boolean get() = falling

    private fun setLockTargetId(id: Int) {
        if (entityData.get(LOCK_TARGET_ID) != id) entityData.set(LOCK_TARGET_ID, id)
    }

    init {
        this.noCulling = true
        this.damageValue = 1f
        // Свои настройки взрыва; по умолчанию совпадают с гранатой M67
        this.explosionDamageValue = InterceptorConfig.EXPLOSION_DAMAGE.get().toFloat()
        this.explosionRadiusValue = InterceptorConfig.EXPLOSION_RADIUS.get().toFloat()
        this.gravityValue = 0f
        this.lifeValue = if (level().isClientSide) Int.MAX_VALUE else 400
    }

    override val maxHealth: Float
        get() = MAX_HEALTH

    /**
     * Хитбокс по размеру модели (~0.64 x 0.64 x 1.34 блока, длинная ось — вдоль полёта).
     * AABB не поворачивается, поэтому каждый тик пересчитываем коробку, описанную вокруг повёрнутой по курсу модели.
     */
    override fun tick() {
        if (isRemoved) return
        if (!level().isClientSide) {
            if (health <= 0f) {
                causeExplode(position())
                discard()
                return
            }
            // FastThrowableProjectile traces deltaMovement before projectileMove.
            guide()
            if (isRemoved || exploded) return
        }
        super.tick()
        if (isRemoved) return
        if (level().isClientSide) {
            updateVisualDirection()
            com.atsuishio.superbwarfare.client.overlay.InterceptorLockOverlay.observe(this)
            InterceptorEngineSoundClient.tick(this)
            com.atsuishio.superbwarfare.client.InterceptorEffects.pass(this)
        } else {
            val ownerId = this.owner?.id ?: -1
            if (entityData.get(OWNER_ID) != ownerId) entityData.set(OWNER_ID, ownerId)
        }
        updateHitbox()
    }

    // ---------------------------------------------------------------- визуальное направление (клиент)

    /** Направление модели в текущем и прошлом тике: рендер интерполирует между ними по partialTick */
    @JvmField
    var visualDir: Vec3 = Vec3.ZERO

    @JvmField
    var visualDirO: Vec3 = Vec3.ZERO

    private var bank = 0f
    private var lastBank = 0f

    fun renderBank(t: Float): Float = lastBank + (bank - lastBank) * t

    private fun updateVisualDirection() {
        val m = this.deltaMovement
        val target = when {
            m.lengthSqr() > 1.0E-6 -> m.normalize()
            visualDir != Vec3.ZERO -> visualDir
            else -> this.lookAngle
        }
        // Preserve the last azimuth at the vertical pole, where atan2(0,0) loses it.
        val display = if (isClimbing && target.y > 0.99999 && visualDir.horizontalDistanceSqr() > 1.0E-10) {
            val scale = 0.0005 / visualDir.horizontalDistance()
            Vec3(visualDir.x * scale, 1.0, visualDir.z * scale)
        } else target
        visualDirO = if (visualDir == Vec3.ZERO) display else visualDir
        visualDir = if (visualDir == Vec3.ZERO || visualDir.dot(display) < -0.95) display
            else visualDir.lerp(display, 0.68).normalize()
        // Client only. The horizontal cross product stays continuous across ±180°.
        lastBank = bank
        val bend = visualDirO.z * visualDir.x - visualDirO.x * visualDir.z
        val desired = if (falling) {
            (if (id % 2 == 0) 48f else -48f) + 8f * kotlin.math.sin(tickCount * 0.32f)
        } else (bend * 145.0).coerceIn(-26.0, 26.0).toFloat()
        bank += (desired - bank) * 0.32f
    }

    /** Направление для рендера с интерполяцией между тиками (без ступенек на высоком FPS) */
    fun getRenderDirection(partialTick: Float): Vec3 {
        if (visualDir == Vec3.ZERO) return this.lookAngle
        val d = visualDirO.lerp(visualDir, partialTick.toDouble())
        return if (d.lengthSqr() < 1.0E-6) visualDir else d.normalize()
    }

    private fun updateHitbox() {
        // Same orthogonal basis as up × forward, without temporary vectors.
        val velocity = deltaMovement
        val v = if (velocity.lengthSqr() < 1.0E-6) lookAngle else velocity
        val inv = 1.0 / v.length().coerceAtLeast(1.0E-9)
        val fx = v.x * inv
        val fy = v.y * inv
        val fz = v.z * inv
        val horizontal = fx * fx + fz * fz
        val side = if (horizontal < 1.0E-6) 0.0 else 1.0 / Math.sqrt(horizontal)
        val rx = if (side == 0.0) 1.0 else fz * side
        val rz = -fx * side
        val hx = (Math.abs(rx) + Math.abs(fy * rz)) * HALF_WIDTH + Math.abs(fx) * HALF_LENGTH
        val hy = Math.abs(fz * rx - fx * rz) * HALF_WIDTH + Math.abs(fy) * HALF_LENGTH
        val hz = (Math.abs(rz) + Math.abs(fy * rx)) * HALF_WIDTH + Math.abs(fz) * HALF_LENGTH
        // центр модели при рендере — на половине высоты хитбокса сущности (см. BasicProjectileRenderer)
        val cy = this.y + this.bbHeight / 2.0
        this.boundingBox = AABB(x - hx, cy - hy, z - hz, x + hx, cy + hy, z + hz)
    }

    // ---------------------------------------------------------------- аварийное удаление зависшего дрона

    /** Игровое время добавления в мир (только сервер) */
    @JvmField
    var spawnGameTime: Long = -1L

    /**
     * Максимальный возраст дрона в тиках по игровому времени: подъём и поиск с запасом.
     * Если дрон улетел в чанк, который сервер не тикает, его собственный таймер замирает, а клиент
     * считает дрон живым (HUD вечно «ПОИСК ЦЕЛИ»). Watchdog удаляет такой дрон по игровому времени.
     */
    val maxLifeTicks: Long get() = searchStartAge + SEARCH_TIMEOUT + 200L

    override fun onAddedToWorld() {
        super.onAddedToWorld()
        if (!level().isClientSide) {
            spawnGameTime = level().gameTime
            if (loiterY.isNaN()) loiterY = y + SEARCH_RADIUS_V
            loiterY = minOf(loiterY, level().maxBuildHeight - 2.0)
            val climbBudget = if (isClimbing)
                kotlin.math.ceil((loiterY - y).coerceAtLeast(0.0) / CRUISE_SPEED).toInt() + 40 else 0
            searchStartAge = climbBudget.toLong()
            lifeValue = maxOf(lifeValue, tickCount + climbBudget + SEARCH_TIMEOUT + 220)
            InterceptorDroneWatchdog.register(this)
        }
    }

    override fun onRemovedFromWorld() {
        super.onRemovedFromWorld()
        if (!level().isClientSide) InterceptorDroneWatchdog.unregister(this)
    }

    override fun getDefaultItem(): Item = ModItems.INTERCEPTOR_DRONE.get()

    override fun getHiddenTicks(): Int {
        val cutoff = com.atsuishio.superbwarfare.item.misc.InterceptorItem.DRONE_GONE_TICKS.toInt()
        // World and hand renderers must switch together even if syncedTick stalls.
        return if (level().isClientSide && tickCount > cutoff + 2) -1 else cutoff - 1
    }

    override fun getNoHitTicks(): Int = 0

    override fun isNoGravity(): Boolean = true

    /** Клиент: звук мотора (InterceptorEngineSoundInstance); тип Any, чтобы сервер не грузил клиентский класс */
    @JvmField
    var engineSound: Any? = null

    // Звук полёта играет свой экземпляр (тон и громкость от скорости, как у крылатого дрона), а не стандартный FlySound снарядов
    override fun getSound(): SoundEvent = SoundEvents.EMPTY

    /** Без тяги мотор не звучит: петля полёта гаснет, когда дрон падает */
    override fun isFastMoving(): Boolean = !falling && super.isFastMoving()

    /** Гравитация включается только когда дрон падает без цели */
    override fun getCustomGravity(): Float = if (falling) FALL_GRAVITY else 0f

    // Vanilla position updates and the mod's motion packets can arrive on
    // different frames. Correct the prediction once, without an extra full step.
    private var networkPoint: Vec3? = null
    private var missedUpdates = 0

    override fun lerpTo(x: Double, y: Double, z: Double, yaw: Float, pitch: Float,
                        interpolationSteps: Int, interpolate: Boolean) {
        if (!level().isClientSide || distanceToSqr(x, y, z) > 256.0) {
            networkPoint = null
            missedUpdates = 0
            super.lerpTo(x, y, z, yaw, pitch, interpolationSteps, interpolate)
            if (level().isClientSide) missedUpdates = 2
            return
        }
        networkPoint = Vec3(x, y, z)
    }

    override fun projectileMove(level: Level) {
        if (isRemoved || exploded) return
        if (!level.isClientSide) {
            super.projectileMove(level)
            return
        }
        val point = networkPoint
        networkPoint = null
        if (point == null && missedUpdates >= 2) return
        val predicted = position().add(deltaMovement)
        if (point == null) {
            missedUpdates++
            setPos(predicted.x, predicted.y, predicted.z)
        } else {
            missedUpdates = 0
            val next = predicted.lerp(point, 0.38)
            setPos(next.x, next.y, next.z)
        }
        updateRotation()
    }

    // ---------------------------------------------------------------- наведение

    private fun guide() {
        // Migrate old saves where the drone had already run out of time.
        if (falling || (!isClimbing && targetUuid.isEmpty() && patrolTicks > SEARCH_TIMEOUT)) {
            expireSearch()
            return
        }
        if (isClimbing) {
            val remaining = loiterY - y
            if (remaining > 0.001) {
                deltaMovement = climbStep(syncedTick, remaining)
                return
            }
            entityData.set(CLIMBING, false)
            deltaMovement = Vec3(deltaMovement.x, 0.0, deltaMovement.z)
        }

        val previous = targetUuid
        var target = currentTarget()
        if (target == null && previous.isNotEmpty()) {
            // Transition once per lost lock, never once per unsuccessful scan.
            patrolTicks = 0
            loiterCenter = null
            resetLock()
            setLockTargetId(-1)
            searchStartAge = level().gameTime - spawnGameTime
            lifeValue = maxOf(lifeValue, tickCount + SEARCH_TIMEOUT + 220)
        }
        // The last scheduled scan can be up to one interval before expiry.
        // Check once at the deadline, without adding a tick of patrol.
        val deadline = target == null && patrolTicks >= SEARCH_TIMEOUT
        if (target == null && (deadline || patrolTicks % SEARCH_INTERVAL == 0)) {
            target = findTarget(previous)
            targetUuid = target?.stringUUID ?: ""
        }

        // The ascent does not consume any of the search timeout.
        if (target == null) {
            if (deadline) {
                expireSearch()
                return
            }
            // был захват, а цель пропала (сбита / вышла из зоны) — тихий сигнал владельцу
            if (previous.isNotEmpty()) notifyOwner(ModSounds.RADAR_SEARCH_END.get(), 0.6f, 1.2f)
            if (patrolTicks > 0 && patrolTicks % SEARCH_BLIP_INTERVAL == 0) {
                notifyOwner(ModSounds.MISSILE_LOCKED.get(), SEARCH_BLIP_VOLUME, SEARCH_BLIP_PITCH)
            }
            searchFlight()
            patrolTicks++
            return
        }

        // Новая цель — новая дуга: сначала широкий разворот, потом всё круче
        if (lockedUuid != targetUuid) {
            lockedUuid = targetUuid
            lockTicks = 0
            prevLos = null
            prevDist = Double.MAX_VALUE
            onLockOn()
        }

        setLockTargetId(target.id)
        loiterCenter = null // следующий облёт (если цель потеряется) начнётся заново от текущего курса

        val pos = position()
        val dist = target.boundingBox.center.distanceTo(pos)
        closingBeep(dist)
        if (dist < FUSE_DISTANCE) {
            detonate()
            return
        }
        // Неконтактный взрыватель: если дистанция начала расти, а дрон был близко — самая близкая точка пройдена.
        // Подрываемся сразу, а не улетаем мимо цели на крейсерской скорости.
        if (dist > prevDist && prevDist < PROXIMITY_FUSE_DISTANCE) {
            detonate()
            return
        }
        prevDist = dist

        // Скорость плавно растёт до крейсерской
        val speed = (this.deltaMovement.length() + ACCELERATION).coerceAtMost(CRUISE_SPEED)

        // Упреждение: целимся туда, где цель будет к моменту подлёта (с ограничением, чтобы
        // шум скорости цели не уводил точку прицеливания далеко)
        var lead = target.deltaMovement.scale(dist / speed * LEAD_FACTOR)
        if (lead.length() > MAX_LEAD) lead = lead.normalize().scale(MAX_LEAD)
        val aim = target.boundingBox.center.add(lead)
        val wanted = aim.subtract(pos).normalize()

        // Пропорциональная навигация: добавляем к упреждению поправку по скорости поворота линии визирования.
        // Если цель «уходит вбок» относительно дрона, он опережает её, а не гонится за хвостом.
        val los = target.boundingBox.center.subtract(pos).normalize()
        val rate = prevLos?.let { los.subtract(it) } ?: Vec3.ZERO
        prevLos = los
        var cmd = wanted.add(rate.scale(PN_GAIN))
        cmd = if (cmd.lengthSqr() < 1.0E-8) wanted else cmd.normalize()

        // Манёвренность нарастает с разгоном: широкая дуга в начале, круто — к концу сближения
        lockTicks++
        val ramp = (lockTicks.toDouble() / TURN_RAMP_TICKS).coerceAtMost(1.0)
        val turnDeg = START_TURN_DEG + (MAX_TURN_DEG - START_TURN_DEG) * ramp

        val current = this.deltaMovement
        val currentDir = if (current.lengthSqr() < 1.0E-6) cmd else current.normalize()
        // Поворот с ограничением угловой скорости: не больше turnDeg за тик
        val dir = rotateToward(currentDir, cmd, Math.toRadians(turnDeg))
        this.deltaMovement = dir.scale(speed)
    }

    /**
     * Сопровождение цели: писк владельцу тем чаще и выше, чем ближе дрон к цели
     * (дальше [BEEP_FAR_DISTANCE] — раз в [BEEP_MAX_INTERVAL] тиков, у самой цели — каждые [BEEP_MIN_INTERVAL])
     */
    private fun closingBeep(dist: Double) {
        val k = (1.0 - dist / BEEP_FAR_DISTANCE).coerceIn(0.0, 1.0)
        val interval = (BEEP_MAX_INTERVAL - (BEEP_MAX_INTERVAL - BEEP_MIN_INTERVAL) * k).toInt()
        if (lockTicks > 0 && lockTicks % interval == 0) {
            notifyOwner(ModSounds.MISSILE_LOCKED.get(), 0.5f, (1.0 + 0.8 * k).toFloat())
        }
    }

    /** Захват цели: писк только владельцу и вспышка частиц вокруг дрона */
    private fun onLockOn() {
        notifyOwner(ModSounds.MISSILE_LOCKED.get(), 0.8f, 1.0f)
        (level() as? ServerLevel)?.sendParticles(
            ParticleTypes.END_ROD, x, y + bbHeight / 2.0, z, LOCK_PARTICLES, 0.15, 0.15, 0.15, 0.08
        )
    }

    /** Звук слышит только владелец дрона (если он игрок) */
    private fun notifyOwner(sound: SoundEvent, volume: Float, pitch: Float) {
        (this.owner as? ServerPlayer)?.playNotifySound(sound, SoundSource.PLAYERS, volume, pitch)
    }

    private fun resetLock() {
        lockedUuid = ""
        lockTicks = 0
        prevLos = null
        prevDist = Double.MAX_VALUE
    }

    private fun searchFlight() {
        val current = this.deltaMovement
        val heading = if (current.lengthSqr() < 1.0E-6) Vec3(0.0, 0.0, 1.0) else current.normalize()
        val dir = loiterDirection(heading)
        val speed = (current.length() + ACCELERATION).coerceAtMost(CRUISE_SPEED)
        this.deltaMovement = dir.scale(speed)
    }

    /**
     * Облёт по кругу в поиске цели. Радиус круга — [loiterRadius]: половина горизонтального радиуса поиска, поэтому любая
     * точка внутри круга всегда лежит в зоне поиска дрона (расстояние до неё не больше 2R = радиус поиска).
     * Центр круга ставится сбоку от курса в момент начала облёта (дрон входит в круг по касательной), высота задаётся при старте. Наведение: целимся в точку круга чуть впереди по ходу, поворот ограничен [MAX_TURN_DEG].
     */
    private fun loiterDirection(heading: Vec3): Vec3 {
        val radius = loiterRadius()
        var center = loiterCenter
        if (center == null) {
            var h = Vec3(heading.x, 0.0, heading.z)
            if (h.lengthSqr() < 1.0E-6) h = Vec3(lookAngle.x, 0.0, lookAngle.z)
            h = if (h.lengthSqr() < 1.0E-6) Vec3(0.0, 0.0, 1.0) else h.normalize()
            // центр сбоку: поворот курса на +90° в плоскости XZ ((x, z) -> (-z, x))
            center = Vec3(x - h.z * radius, y, z + h.x * radius)
            loiterCenter = center
            // Keep the original patrol height after a lost lock.
        }
        // радиус-вектор от центра до дрона (горизонтально)
        var rx = x - center.x
        var rz = z - center.z
        val len = Math.sqrt(rx * rx + rz * rz)
        if (len < 1.0E-6) {
            rx = 1.0; rz = 0.0
        } else {
            rx /= len; rz /= len
        }
        // точка на круге чуть впереди по ходу (поворот на +LOITER_LEAD рад, это то же направление, что и при входе)
        val c = cos(LOITER_LEAD)
        val sn = sin(LOITER_LEAD)
        val tx = center.x + (rx * c - rz * sn) * radius
        val tz = center.z + (rx * sn + rz * c) * radius
        var hx = tx - x
        var hz = tz - z
        val hl = Math.sqrt(hx * hx + hz * hz)
        if (hl < 1.0E-6) return heading
        hx /= hl; hz /= hl
        val vy = ((loiterY - y) * LOITER_CLIMB_GAIN).coerceIn(-LOITER_MAX_VERTICAL, LOITER_MAX_VERTICAL)
        val wanted = Vec3(hx, vy, hz).normalize()
        return rotateToward(heading, wanted, Math.toRadians(MAX_TURN_DEG))
    }

    /** Радиус облёта: половина радиуса поиска, но не меньше минимального радиуса разворота на крейсерской скорости (с запасом) */
    private fun loiterRadius(): Double {
        val minTurnRadius = CRUISE_SPEED / Math.toRadians(MAX_TURN_DEG)
        return (SEARCH_RADIUS_H * LOITER_RADIUS_FACTOR).coerceAtLeast(minTurnRadius * 1.5).coerceAtLeast(LOITER_MIN_RADIUS)
    }

    /** Поворачивает единичный вектор [from] к [to] не более чем на [maxAngle] радиан (по дуге большого круга) */
    private fun rotateToward(from: Vec3, to: Vec3, maxAngle: Double): Vec3 {
        val angle = acos(from.dot(to).coerceIn(-1.0, 1.0))
        if (angle <= maxAngle) return to
        var axis = from.cross(to)
        if (axis.lengthSqr() < 1.0E-8) {
            // векторы противоположны: ось поворота выбираем любую, перпендикулярную from
            axis = from.cross(Vec3(0.0, 1.0, 0.0))
            if (axis.lengthSqr() < 1.0E-8) axis = from.cross(Vec3(1.0, 0.0, 0.0))
        }
        axis = axis.normalize()
        return from.scale(cos(maxAngle)).add(axis.cross(from).scale(sin(maxAngle))).normalize()
    }

    private fun currentTarget(): Entity? {
        if (targetUuid.isEmpty()) return null
        // The synced ID is already available. Verify UUID in case of entity ID reuse.
        // A UUID restored from a save has no live ID yet. Recheck cover before steering.
        val known = if (lockTargetId >= 0) level().getEntity(lockTargetId) else null
        val e = if (known != null && known.stringUUID == targetUuid) known
            else EntityFindUtil.findEntity(level(), targetUuid)
        if (e == null || !isValidTarget(e) ||
            ((known !== e || lockTicks % SEARCH_INTERVAL == 0) && !visibleForLock(e))) {
            targetUuid = ""
            return null
        }
        return e
    }

    // Check solid cover on scan ticks only. Avoid loading terrain for visibility checks.
    private fun visibleForLock(candidate: Entity): Boolean {
        val end = candidate.boundingBox.center
        val world = level()
        val a = blockPosition()
        val b = net.minecraft.core.BlockPos.containing(end.x, end.y, end.z)
        if (!world.hasChunksAt(minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z),
                maxOf(a.x, b.x), maxOf(a.y, b.y), maxOf(a.z, b.z))) return false
        return world.clip(ClipContext(position(), end, ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE, this)).type == net.minecraft.world.phys.HitResult.Type.MISS
    }

    private fun searchBox(): AABB {
        val p = position()
        return AABB(
            p.x - SEARCH_RADIUS_H, p.y - SEARCH_RADIUS_V, p.z - SEARCH_RADIUS_H,
            p.x + SEARCH_RADIUS_H, p.y + SEARCH_RADIUS_V, p.z + SEARCH_RADIUS_H
        )
    }

    private fun inSearchZone(e: Entity): Boolean {
        val p = position()
        return Math.abs(e.x - p.x) <= SEARCH_RADIUS_H &&
                Math.abs(e.z - p.z) <= SEARCH_RADIUS_H &&
                Math.abs(e.y - p.y) <= SEARCH_RADIUS_V
    }

    /**
     * Лучшая цель в зоне поиска: не просто ближайшая, а до которой быстрее долететь.
     * Меньше оценка — лучше (см. [targetScore]).
     */
    private fun findTarget(excluded: String): Entity? {
        val box = searchBox()
        // Restricted modes never query the other class, including on the last scan.
        val fpv: List<DroneEntity> = if (targetMode == TARGET_MODE_WING_ONLY) emptyList()
            else level().getEntitiesOfClass(DroneEntity::class.java, box) { isValidTarget(it) }
        val wings: List<WingDroneEntity> = if (targetMode == TARGET_MODE_FPV_ONLY) emptyList()
            else level().getEntitiesOfClass(WingDroneEntity::class.java, box) { isValidTarget(it) }
        if (fpv.isEmpty() && wings.isEmpty()) return null

        // Keep the original iteration and tie order, without copying both result lists.
        val heading = currentHeading()
        var best: Entity? = null
        var bestScore = Double.POSITIVE_INFINITY
        for (i in 0 until (fpv.size + wings.size)) {
            val candidate: Entity = if (i < fpv.size) fpv[i] else wings[i - fpv.size]
            if (excluded.isNotEmpty() && candidate.stringUUID == excluded) continue
            val score = when (targetMode) {
                TARGET_MODE_NEAREST -> candidate.boundingBox.center.distanceToSqr(position())
                TARGET_MODE_FASTEST -> -candidate.deltaMovement.lengthSqr()
                else -> targetScore(candidate, heading)
            }
            if ((best == null || score < bestScore) && visibleForLock(candidate)) {
                best = candidate
                bestScore = score
            }
        }
        return best
    }

    /** Текущий курс дрона (единичный вектор): по скорости, а пока она нулевая — по направлению взгляда */
    private fun currentHeading(): Vec3 {
        val m = this.deltaMovement
        return if (m.lengthSqr() < 1.0E-6) this.lookAngle.normalize() else m.normalize()
    }

    /**
     * Оценка цели — «эффективная дистанция»:
     *  - растёт с углом разворота от текущего курса (цель сзади «дороже» цели впереди на [ANGLE_WEIGHT]·дистанцию),
     *  - снижается, если цель летит навстречу (сближение быстрее): бонус [CLOSING_WEIGHT] блоков за блок/тик сближения,
     *    и растёт, если цель улетает.
     * Единственная видимая цель выбирается независимо от направления — хоть справа, хоть слева, хоть сзади.
     */
    private fun targetScore(e: Entity, heading: Vec3): Double {
        val to = e.boundingBox.center.subtract(position())
        val dist = to.length()
        if (dist < 1.0E-6) return 0.0
        val dirToTarget = to.scale(1.0 / dist)
        val turn = acos(heading.dot(dirToTarget).coerceIn(-1.0, 1.0)) // 0..π
        // скорость сближения: проекция скорости цели на направление «цель → дрон»
        val closing = e.deltaMovement.dot(dirToTarget.scale(-1.0))
        return dist * (1.0 + ANGLE_WEIGHT * turn / Math.PI) - closing * CLOSING_WEIGHT
    }

    private fun isValidTarget(e: Entity): Boolean {
        if (e === this || !e.isAlive || e.isRemoved) return false
        if (e is InterceptorDroneEntity) return false // другой перехватчик — не цель
        if (e !is DroneEntity && e !is WingDroneEntity) return false
        // Revalidate saved locks too. DroneEntity is open, so check the mod's exact type.
        if (targetMode == TARGET_MODE_FPV_ONLY && e.type !== ModEntities.DRONE.get()) return false
        if (targetMode == TARGET_MODE_WING_ONLY && e.type !== ModEntities.WING_DRONE.get()) return false
        if (e !is VehicleEntity || e.isWreck || e.health <= 0f || !inSearchZone(e)) return false
        return !isFriendly(e)
    }

    /** Свои дроны и дроны союзников по команде не трогаем */
    private fun isFriendly(e: Entity): Boolean {
        val shooter = this.owner ?: return false
        if (SeekTool.IS_FRIENDLY.test(shooter, e)) return true
        when (e) {
            is DroneEntity -> {
                val c = e.getController()
                if (c != null && (c === shooter || SeekTool.IN_SAME_TEAM.test(shooter, c))) return true
            }

            is WingDroneEntity -> {
                val controllerUuid = e.getController()
                if (controllerUuid == shooter.stringUUID) return true
                // Контроллер крылатого БПЛА хранится UUID-строкой: учитываем и союзников.
                if (controllerUuid.isNotEmpty()) {
                    val controller = EntityFindUtil.findEntity(level(), controllerUuid)
                    if (controller != null && SeekTool.IN_SAME_TEAM.test(shooter, controller)) return true
                }
            }
        }
        if (e is VehicleEntity && e.lastDriverUUID == shooter.stringUUID) return true
        return false
    }

    private fun expireSearch() {
        timedOut = true
        targetUuid = ""
        setLockTargetId(-1)
        detonate()
    }

    /**
     * Взрыв как у гранаты M67: тот же урон и радиус (см. init) и та же защита редстоун-блоков
     * (граната из мода не ломает редстоун-пыль, репитеры и т. п. слабым взрывом; перехватчик ведёт себя так же).
     * Действует и на взрыв при сбитии дрона.
     */
    override fun buildExplosion(vec3: Vec3): CustomExplosion.Builder =
        super.buildExplosion(vec3)
            .protectRedstone(true)
            // Звук и частицы взрыва — ровно как у гранаты M67 (независимо от радиуса взрыва перехватчика в конфиге)
            .withParticleType(
                ParticleTool.particleTypeForRadius(ExplosionConfig.M67_GRENADE_EXPLOSION_RADIUS.get().toFloat())
            )

    // One vanilla entity event at detonation. Removal, chunk unload and
    // watchdog expiry are not explosions and must not yield a confirmation.
    override fun causeExplode(vec3: Vec3) {
        if (exploded || level().isClientSide) {
            super.causeExplode(vec3)
            return
        }
        val shotDown = health <= 0f
        val victim = if (lockTargetId >= 0) level().getEntity(lockTargetId) as? VehicleEntity else null
        val live = victim != null && victim.isAlive && victim.health > 0f && victim.stringUUID == targetUuid
        super.causeExplode(vec3)
        val result = when {
            live && victim != null && (victim.health <= 0f || !victim.isAlive) -> 101
            shotDown -> 102
            timedOut || falling -> 103
            else -> 104
        }
        level().broadcastEntityEvent(this, result.toByte())
    }

    override fun handleEntityEvent(id: Byte) {
        if (id.toInt() in 101..104 && level().isClientSide) {
            com.atsuishio.superbwarfare.client.InterceptorEffects.burst(this, id.toInt())
        } else super.handleEntityEvent(id)
    }

    private fun detonate() {
        causeExplode(position())
        causeRangedEffects(position())
        this.discard()
    }

    // ---------------------------------------------------------------- NBT

    override fun addAdditionalSaveData(compound: CompoundTag) {
        super.addAdditionalSaveData(compound)
        compound.putDouble("CarryX", carryX)
        compound.putDouble("CarryZ", carryZ)
        compound.putDouble("DepartureYaw", departureYaw)
        compound.putDouble("DeparturePitch", departurePitch)
        compound.putBoolean("Climbing", isClimbing)
        compound.putDouble("PatrolHeight", loiterY)
        compound.putInt("PatrolTicks", patrolTicks)
        loiterCenter?.let {
            compound.putDouble("PatrolX", it.x)
            compound.putDouble("PatrolZ", it.z)
        }
        compound.putString("TargetUuid", targetUuid)
        compound.putInt("TargetMode", targetMode)
        compound.putBoolean("Falling", falling)
        // состояние захвата: после загрузки мира звук захвата не повторяется, а разворот не начинается заново
        compound.putString("LockedUuid", lockedUuid)
        compound.putInt("LockTicks", lockTicks)
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        super.readAdditionalSaveData(compound)
        carryX = compound.getDouble("CarryX").coerceIn(-0.3, 0.3)
        carryZ = compound.getDouble("CarryZ").coerceIn(-0.3, 0.3)
        departureYaw = if (compound.contains("DepartureYaw")) compound.getDouble("DepartureYaw")
            else Math.toRadians(yRot.toDouble() + 90.0)
        departurePitch = if (compound.contains("DeparturePitch")) compound.getDouble("DeparturePitch")
            else Math.PI * 0.5
        entityData.set(CLIMBING, compound.getBoolean("Climbing"))
        loiterY = if (compound.contains("PatrolHeight")) compound.getDouble("PatrolHeight") else y
        patrolTicks = compound.getInt("PatrolTicks").coerceAtLeast(0)
        if (compound.contains("PatrolX")) loiterCenter = Vec3(compound.getDouble("PatrolX"), loiterY, compound.getDouble("PatrolZ"))
        if (compound.contains("TargetUuid")) targetUuid = compound.getString("TargetUuid")
        if (compound.contains("TargetMode")) setTargetMode(compound.getInt("TargetMode"))
        if (compound.contains("Falling")) falling = compound.getBoolean("Falling")
        if (compound.contains("LockedUuid")) lockedUuid = compound.getString("LockedUuid")
        if (compound.contains("LockTicks")) lockTicks = compound.getInt("LockTicks")
    }

    companion object {
        @JvmField
        val CLIMBING: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(InterceptorDroneEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val FALLING: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(InterceptorDroneEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val LOCK_TARGET_ID: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(InterceptorDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val OWNER_ID: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(InterceptorDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val TARGET_MODE_DATA: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(InterceptorDroneEntity::class.java, EntityDataSerializers.INT)

        /** Режимы выбора целей, сохраняются в NBT перехватчика. */
        const val TARGET_MODE_ALL = 0
        const val TARGET_MODE_NEAREST = 1
        const val TARGET_MODE_FASTEST = 2
        const val TARGET_MODE_FPV_ONLY = 3
        const val TARGET_MODE_WING_ONLY = 4

        /** Последний (по номеру) допустимый режим */
        const val TARGET_MODE_LAST = TARGET_MODE_WING_ONLY

        /** Ключ локализации названия режима выбора цели */
        @JvmStatic
        fun targetModeKey(mode: Int): String = when (mode) {
            TARGET_MODE_NEAREST -> "tooltip.superbwarfare.interceptor.mode.nearest"
            TARGET_MODE_FASTEST -> "tooltip.superbwarfare.interceptor.mode.fastest"
            TARGET_MODE_FPV_ONLY -> "tooltip.superbwarfare.interceptor.mode.fpv_only"
            TARGET_MODE_WING_ONLY -> "tooltip.superbwarfare.interceptor.mode.wing_only"
            else -> "tooltip.superbwarfare.interceptor.mode.all"
        }

        /** Поиск цели: раз в сколько тиков звучит тихий «пинг», его громкость и тон */
        const val SEARCH_BLIP_INTERVAL = 16
        const val SEARCH_BLIP_VOLUME = 0.25f
        const val SEARCH_BLIP_PITCH = 0.6f

        /** Сопровождение цели: интервал писка (тики) у дальней и у ближней границы и дистанция «далеко» (блоки) */
        const val BEEP_MAX_INTERVAL = 10.0
        const val BEEP_MIN_INTERVAL = 2.0
        const val BEEP_FAR_DISTANCE = 40.0

        /** Здоровье дрона-перехватчика (сбивается оружием мода) */
        val MAX_HEALTH: Float get() = InterceptorConfig.MAX_HEALTH.get().toFloat()

        /** Размер модели: ширина/высота ~0.64, длина ~1.34 блока (полуразмеры для хитбокса) */
        const val HALF_WIDTH = 0.32
        const val HALF_LENGTH = 0.67

        /** Зона поиска: по длине и ширине (радиус от дрона), в блоках */
        val SEARCH_RADIUS_H: Double get() = InterceptorConfig.SEARCH_RADIUS_H.get()

        /** Зона поиска по высоте (вверх и вниз от дрона), в блоках */
        val SEARCH_RADIUS_V: Double get() = InterceptorConfig.SEARCH_RADIUS_V.get()

        /** Как часто искать цель (тики) */
        val SEARCH_INTERVAL: Int get() = InterceptorConfig.SEARCH_INTERVAL.get()

        /** Тики поиска после подъёма до самоподрыва */
        val SEARCH_TIMEOUT: Int get() = InterceptorConfig.SEARCH_TIMEOUT.get()

        /** Штраф за угол разворота: цель строго позади «стоит» на ANGLE_WEIGHT·дистанцию дороже цели строго впереди */
        const val ANGLE_WEIGHT = 1.5

        /** Бонус за сближение: блоков эффективной дистанции за 1 блок/тик скорости цели навстречу дрону */
        const val CLOSING_WEIGHT = 10.0

        /** Радиус облёта = доля горизонтального радиуса поиска (0.5: вся площадь круга всегда в зоне поиска) */
        const val LOITER_RADIUS_FACTOR = 0.5

        /** Радиус облёта не меньше этого (блоки) */
        const val LOITER_MIN_RADIUS = 12.0

        const val LOITER_CLIMB_GAIN = 0.05
        const val LOITER_MAX_VERTICAL = 0.25

        /** Насколько вперёд по кругу (радианы) целится дрон при облёте */
        const val LOITER_LEAD = 0.3

        val CRUISE_SPEED: Double get() = InterceptorConfig.CRUISE_SPEED.get()
        const val ACCELERATION = 0.12

        /** Максимальный поворот курса за тик (градусы): 14°/тик ≈ 280°/с, радиус разворота ≈ 7 блоков */
        val MAX_TURN_DEG: Double get() = InterceptorConfig.MAX_TURN_DEG.get()

        /** Максимальный поворот за тик в момент захвата (градусы): дальше растёт до [MAX_TURN_DEG] */
        const val START_TURN_DEG = 5.0

        /** За сколько тиков после захвата манёвренность вырастает от [START_TURN_DEG] до [MAX_TURN_DEG] */
        const val TURN_RAMP_TICKS = 14

        /** Коэффициент пропорциональной навигации (поправка за поворот линии визирования) */
        const val PN_GAIN = 3.0
        const val LEAD_FACTOR = 0.8

        /** Максимальная длина упреждения (блоки) */
        const val MAX_LEAD = 12.0

        /** Дистанция до цели, с которой срабатывает взрыватель (блоки) */
        const val FUSE_DISTANCE = 1.6

        /** Частиц во вспышке при захвате цели */
        const val LOCK_PARTICLES = 10

        /**
         * Неконтактный взрыватель: если дрон ближе этой дистанции (блоки) и расстояние до цели
         * начало расти — он подрывается в точке наибольшего сближения
         */
        const val PROXIMITY_FUSE_DISTANCE = 4.5

        const val FALL_GRAVITY = 0.06f
    }
}
