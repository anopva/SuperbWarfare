package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.tools.VectorTool.calculateY
import kotlin.math.min
import kotlin.math.sqrt
import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.WingDroneFlybyClient
import com.atsuishio.superbwarfare.client.WingDroneStallClient
import com.atsuishio.superbwarfare.config.server.WingDroneConfig
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.SoundTool
import com.atsuishio.superbwarfare.tools.CustomExplosion
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherPart
import com.atsuishio.superbwarfare.init.ModTags
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.TicketType
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.MoverType
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Explosion
import net.minecraft.world.level.ExplosionDamageCalculator
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import net.minecraftforge.event.ForgeEventFactory
import net.minecraftforge.network.NetworkHooks
import software.bernie.geckolib.animatable.GeoEntity
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache
import software.bernie.geckolib.core.animation.AnimatableManager
import software.bernie.geckolib.core.animation.AnimationController
import software.bernie.geckolib.core.animation.RawAnimation
import software.bernie.geckolib.util.GeckoLibUtil
import java.util.Optional
import kotlin.math.abs
import kotlin.math.max

/**
 * Отдельная игровая сущность аппарата. Не наследуется от DroneEntity:
 * механика FPV и его монитор остаются независимыми.
 *
 * Фазы полёта (всё моделируется только на сервере, клиент получает позицию пакетами):
 *  1. Разбег: равноускоренное движение по линии направляющей за [RUN_TICKS] тиков до скорости полёта на выбранной мощности,
 *     без столкновений и без управления.
 *  2. Взлёт: после схода с рельсы аппарат уже на установившейся скорости A-10 при выбранной мощности.
 *  3. Обычный полёт с управлением с монитора.
 *
 * Полёт здесь аркадный и предназначен только для игрового мира Minecraft.
 */
class WingDroneEntity(type: EntityType<out WingDroneEntity>, level: Level) : Entity(type, level), GeoEntity {
    private val cache: AnimatableInstanceCache = GeckoLibUtil.createInstanceCache(this)

    private var propellerAngle = 0f
    private var previousPropellerAngle = 0f
    /** Крен для рендера: на сервере равен [roll], клиент плавно догоняет значение сервера. */
    private var bank = 0f
    private var previousBank = 0f
    /** Клиент: курс/тангаж уже синхронизированы с сервером (первый тик и телепорт привязываются без сглаживания). */
    private var rotationSynced = false
    /** Положение рулей: -1..1, плавно следует за вводом. yaw: +1 поворот влево, pitch: +1 нос вверх. */
    private var yawSurface = 0f
    private var previousYawSurface = 0f
    private var pitchSurface = 0f
    private var previousPitchSurface = 0f
    /** Сглаженные углы подвеса камеры (для модели). */
    private var gimbalYaw = 0f
    private var previousGimbalYaw = 0f
    private var gimbalPitch = 0f
    private var previousGimbalPitch = 0f
    private var flightTicks = 0

    /** Сглаженная мощность винта (клиент и сервер). */
    private var propellerPower = 1f

    // Состояние модели полёта A-10 (VehicleEngineUtils.aircraftEngine), только сервер. Скорости внутри формул хранятся в
    // «единицах самолёта»; в мире аппарат движется на SPEED_SCALE от них (см. tickFlight).
    /** Тяга: -0,1..1 (предел 100%). Со старта продолжает положение рычага пусковой (0,4..1). */
    private var power = 1.0
    /** Крен корпуса, градусы (плюс = правый крен), как VehicleEntity.roll у самолёта. */
    private var roll = 0f
    private var deltaRot = 0f
    private var holdTick = 0
    private var liftOffset = 0.0
    private var destroyRot = 0f
    /** Положение закрылков (градусы), как flap*Rot у самолёта: только они задают подъёмную силу от рулей. */
    private var flap1L = 0f
    private var flap1R = 0f
    private var flap1L2 = 0f
    private var flap1R2 = 0f
    /** Движение мыши оператора (как MOUSE_SPEED_X/Y у самолёта): приходит пакетом, затухает на 5% за тик. */
    private var mouseX = 0f
    private var mouseY = 0f

    /** Клиент: предыдущее состояние двигателя, чтобы заметить смену и сыграть звук. */
    private var lastEngineState = 0
    private var controllerId: String = "none"
    private var steeringInput: Short = 0
    private var lastInputTime = 0L

    // Клиент: состояние звука пролёта (см. WingDroneFlybyClient)
    @JvmField
    var flybyCooldown = 0

    @JvmField
    var lastPlayerDistance = -1.0

    // Связь с оператором (только сервер): сколько тиков подряд монитора нет, был ли он вообще, потеряна ли связь насовсем.
    private var noSignalTicks = 0
    private var everConnected = false
    private var signalLost = false
    private var signalLostTicks = 0

    // Здоровье (только сервер): у FPV 5, у этого аппарата по умолчанию 10, см. WingDroneConfig.MAX_HEALTH.
    // Значение хранится как «полученный урон», чтобы смена max_health в конфиге не лечила и не убивала аппарат.
    private var damageTaken = 0f
    private var detonated = false

    // Фаза разбега: railTicks == runTicks означает, что разбег закончен (или аппарат появился без пусковой).
    private var runTicks = RUN_TICKS
    private var railTicks = RUN_TICKS
    /** Ускорение разбега (блоков за тик за тик): конечная скорость разбега равна скорости полёта на этой мощности. */
    private var runAccel = 0.0
    /** Звук схода с направляющей уже сыгран. */
    private var railReleaseSounded = false
    private var railStart: Vec3 = Vec3.ZERO
    private var railYaw = 0f
    private var railElevation = 0f

    init {
        setNoGravity(true)
    }

    override fun defineSynchedData() {
        entityData.define(FLIGHT_TICKS, 0)
        entityData.define(SIGNAL_STATE, 0)
        entityData.define(CONTROL_RANGE, 0)
        entityData.define(STEERING, 0)
        entityData.define(TURN_RATE, 0f)
        entityData.define(BANK, 0f)
        entityData.define(ENGINE_STATE, 0)
        entityData.define(ENGINE_POWER, 0)
        entityData.define(CAMERA_YAW, 0f)
        entityData.define(CAMERA_PITCH, 0f)
        entityData.define(LAUNCH_POS, Optional.empty())
        entityData.define(BODY_YAW, 0f)
        entityData.define(BODY_PITCH, 0f)
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        tag.putInt("FlightTicks", flightTicks)
        tag.putDouble("Power", power)
        tag.putFloat("Roll", roll)
        tag.putFloat("DestroyRot", destroyRot)
        tag.putDouble("LiftOffset", liftOffset)
        tag.putFloat("PropellerAngle", propellerAngle)
        tag.putString("Controller", controllerId)
        tag.putInt("NoSignalTicks", noSignalTicks)
        tag.putBoolean("EverConnected", everConnected)
        tag.putBoolean("SignalLost", signalLost)
        entityData.get(LAUNCH_POS).ifPresent {
            tag.putDouble("LaunchX", it.x.toDouble())
            tag.putDouble("LaunchY", it.y.toDouble())
            tag.putDouble("LaunchZ", it.z.toDouble())
        }
        tag.putFloat("DamageTaken", damageTaken)
        tag.putInt("RailTicks", railTicks)
        tag.putInt("RunTicks", runTicks)
        tag.putDouble("RunAccel", runAccel)
        tag.putBoolean("RailReleaseSounded", railReleaseSounded)
        tag.putDouble("RailStartX", railStart.x)
        tag.putDouble("RailStartY", railStart.y)
        tag.putDouble("RailStartZ", railStart.z)
        tag.putFloat("RailYaw", railYaw)
        tag.putFloat("RailElevation", railElevation)
    }

    override fun readAdditionalSaveData(tag: CompoundTag) {
        if (tag.contains("FlightTicks")) flightTicks = tag.getInt("FlightTicks")
        if (tag.contains("Power")) power = tag.getDouble("Power").coerceIn(-0.1, 3.0)
        if (tag.contains("Roll")) roll = Mth.wrapDegrees(tag.getFloat("Roll"))
        if (tag.contains("DestroyRot")) destroyRot = tag.getFloat("DestroyRot").coerceAtLeast(0f)
        if (tag.contains("LiftOffset")) liftOffset = tag.getDouble("LiftOffset")
        if (tag.contains("PropellerAngle")) propellerAngle = tag.getFloat("PropellerAngle")
        bank = roll
        if (tag.contains("Controller")) controllerId = tag.getString("Controller")
        noSignalTicks = tag.getInt("NoSignalTicks")
        everConnected = tag.getBoolean("EverConnected")
        signalLost = tag.getBoolean("SignalLost")
        if (tag.contains("LaunchX")) {
            entityData.set(
                LAUNCH_POS,
                Optional.of(BlockPos.containing(tag.getDouble("LaunchX"), tag.getDouble("LaunchY"), tag.getDouble("LaunchZ")))
            )
        }
        if (tag.contains("DamageTaken")) damageTaken = tag.getFloat("DamageTaken").coerceAtLeast(0f)
        if (tag.contains("RailTicks")) railTicks = tag.getInt("RailTicks")
        if (tag.contains("RunTicks")) runTicks = tag.getInt("RunTicks").coerceAtLeast(1)
        if (tag.contains("RunAccel")) runAccel = tag.getDouble("RunAccel")
        if (tag.contains("RailReleaseSounded")) railReleaseSounded = tag.getBoolean("RailReleaseSounded")
        if (tag.contains("RailStartX")) {
            railStart = Vec3(tag.getDouble("RailStartX"), tag.getDouble("RailStartY"), tag.getDouble("RailStartZ"))
        }
        if (tag.contains("RailYaw")) railYaw = tag.getFloat("RailYaw")
        if (tag.contains("RailElevation")) railElevation = tag.getFloat("RailElevation")
        previousPropellerAngle = propellerAngle
        previousBank = bank
        lastInputTime = level().gameTime
        yRot = Mth.wrapDegrees(yRot)
        entityData.set(BODY_YAW, yRot)
        entityData.set(BODY_PITCH, xRot)
        // Клиентские анимации (взлёт, падение) читают синхронизируемые поля, а не серверные счётчики
        entityData.set(FLIGHT_TICKS, flightTicks)
        if (signalLost) entityData.set(SIGNAL_STATE, -1)
    }

    override fun tick() {
        super.tick()
        if (level().isClientSide) applyPendingPosition()
        previousPropellerAngle = propellerAngle
        previousBank = bank
        previousYawSurface = yawSurface
        previousPitchSurface = pitchSurface
        previousGimbalYaw = gimbalYaw
        previousGimbalPitch = gimbalPitch
        // Мощность винта плавно следует за состоянием двигателя: при остановке винт затухает, при запуске раскручивается
        val enginePower = when (entityData.get(ENGINE_STATE)) {
            ENGINE_STALLED -> 0.05f
            ENGINE_RESTARTING -> 0.4f
            // Работающий двигатель: чем меньше мощность (рычаг), тем медленнее винт; на рельсе та же шкала, что на пусковой
            else -> WingDroneLauncherEntity.propellerSpeedFactor(entityData.get(ENGINE_POWER))
        }
        propellerPower += (enginePower - propellerPower) * 0.15f
        propellerAngle = (propellerAngle + PROPELLER_STEP * propellerPower) % 360f

        // Физика только на сервере: клиент не симулирует полёт, иначе он расходится с сервером.
        if (!level().isClientSide) {
            if (railTicks < runTicks) tickRail() else tickFlight()
            if (isRemoved) return
            // Точный курс и тангаж для клиентов. Пакет движения квантует углы до 360/256 = 1,4 градуса,
            // из-за чего бортовая камера и модель вращались ступеньками на плавных поворотах.
            entityData.set(BODY_YAW, yRot)
            entityData.set(BODY_PITCH, xRot)
        } else {
            // Клиент: углы берём из точных синхронизируемых полей. yRotO/xRotO уже сохранены до tick(),
            // поэтому рендер и камера интерполируют между двумя точными значениями.
            smoothClientRotation()
        }
        updateBank()
        updateControlSurfaces()
        if (level().isClientSide) {
            WingDroneFlybyClient.tick(this)
            val engineState = entityData.get(ENGINE_STATE)
            if (engineState != lastEngineState) {
                WingDroneStallClient.onStateChange(this, lastEngineState, engineState)
                lastEngineState = engineState
            }
            if (isCrashing()) spawnCrashSmoke() else spawnExhaustSmoke(engineState)
        }
    }

    /**
     * Вектор «вверх» корпуса с учётом курса, тангажа и крена: та же матрица, что у самолётов мода
     * (поворот Y на -yRot, затем X на xRot, затем Z на roll), нужен для подъёмной силы.
     */
    private fun upVector(): Vec3 {
        val y = yRot * Mth.DEG_TO_RAD
        val p = xRot * Mth.DEG_TO_RAD
        val r = roll * Mth.DEG_TO_RAD
        val sr = Mth.sin(r).toDouble(); val cr = Mth.cos(r).toDouble()
        val sp = Mth.sin(p).toDouble(); val cp = Mth.cos(p).toDouble()
        val sy = Mth.sin(y).toDouble(); val cy = Mth.cos(y).toDouble()
        return Vec3(-sr * cy - cr * sp * sy, cr * cp, -sr * sy + cr * sp * cy)
    }

    /** Состояние двигателя: 0 работает, 1 заглох, 2 запускается снова (синхронизируется всем клиентам). */
    fun getEngineState(): Int = entityData.get(ENGINE_STATE)

    /**
     * Фактическое направление носа. Геометрия модели смотрит локальной осью -Z;
     * GeoEntityRenderer разворачивает её на 180° и тем самым совмещает нос с look-вектором Minecraft.
     * Вектор один для физики, выхлопа и ориентации модели — никаких отдельных знаков/осей.
     */
    fun getForwardVector(): Vec3 = Vec3.directionFromRotation(xRot, yRot).normalize()

    /** Положение трубы относительно сущности, снятое с реальной отрисовки модели (только клиент), и тик снимка. */
    private var renderedExhaustOffset: Vec3? = null
    private var renderedExhaustBack: Vec3? = null
    private var renderedExhaustTick = Int.MIN_VALUE

    /** Тик, в котором дым уже создан при отрисовке (чтобы не дублировать его в tick()). */
    private var emittedExhaustTick = Int.MIN_VALUE

    /**
     * Дым прямо в момент отрисовки: частица рождается ровно там, где в этом кадре нарисован срез трубы
     * (позиция сущности с интерполяцией + смещение трубы), поэтому на скорости, в вираже и при крене он не отстаёт.
     * Раз в тик; tick() создаёт дым сам, только если сущность давно не рисовалась.
     */
    fun emitExhaustFromRender(partialTick: Float) {
        if (emittedExhaustTick == tickCount) return
        val offset = renderedExhaustOffset ?: return
        val back = renderedExhaustBack ?: return
        if (isCrashing() || entityData.get(ENGINE_STATE) == ENGINE_STALLED) return
        emittedExhaustTick = tickCount
        val pos = Vec3(
            Mth.lerp(partialTick.toDouble(), xOld, x),
            Mth.lerp(partialTick.toDouble(), yOld, y),
            Mth.lerp(partialTick.toDouble(), zOld, z)
        )
        WingDroneExhaustClient.emit(
            level(), pos.add(offset), back, deltaMovement,
            entityData.get(ENGINE_STATE) == ENGINE_RESTARTING, tickCount
        )
    }

    /** Вызывается рендерером: где в мире (относительно сущности) труба нарисована и куда она смотрит. */
    fun setRenderedExhaust(offset: Vec3, back: Vec3) {
        renderedExhaustOffset = offset
        renderedExhaustBack = back
        renderedExhaustTick = tickCount
    }

    private fun hasFreshRenderedExhaust(): Boolean =
        renderedExhaustOffset != null && tickCount - renderedExhaustTick <= WingDroneExhaustClient.RENDERED_MAX_AGE

    /** Выхлоп направлен строго от носа к хвосту (как нарисована модель, включая тангаж и крен). */
    fun getExhaustBack(): Vec3 =
        if (hasFreshRenderedExhaust()) renderedExhaustBack!! else getForwardVector().scale(-1.0)

    /** Позиция трубы: берём с отрисовки модели, иначе считаем по углам корпуса. */
    fun getExhaustMuzzle(): Vec3 {
        if (hasFreshRenderedExhaust()) return position().add(renderedExhaustOffset!!)
        val forward = getForwardVector()
        val right = Vec3(Mth.cos(yRot * Mth.DEG_TO_RAD).toDouble(), 0.0,
            Mth.sin(yRot * Mth.DEG_TO_RAD).toDouble()).normalize()
        val up = forward.cross(right).normalize()
        val back = forward.scale(-1.0)
        return position().add(back.scale(WingDroneExhaustClient.BACK)).add(up.scale(WingDroneExhaustClient.UP))
    }

    /** Дым из выхлопной трубы (только клиент): обычный в полёте, усиленный при запуске после остановки, нет при заглохшем. */
    private fun spawnExhaustSmoke(engineState: Int) {
        if (engineState == ENGINE_STALLED) return
        // Если сущность рисуется, дым создаёт рендерер в точке трубы текущего кадра
        if (tickCount - emittedExhaustTick <= 2) return
        WingDroneExhaustClient.emit(
            level(), getExhaustMuzzle(), getExhaustBack(), deltaMovement,
            engineState == ENGINE_RESTARTING, tickCount
        )
    }

    /** Дымный след у падающего аппарата (только клиент). */
    private fun spawnCrashSmoke() {
        if (tickCount % 2 != 0) return
        val random = level().random
        level().addParticle(
            ParticleTypes.LARGE_SMOKE,
            x + (random.nextDouble() - 0.5) * 0.3, y + 0.1, z + (random.nextDouble() - 0.5) * 0.3,
            0.0, 0.02, 0.0
        )
        if (tickCount % 6 == 0) {
            level().addParticle(ParticleTypes.FLAME, x, y, z, 0.0, 0.0, 0.0)
        }
    }

    /**
     * Разгон по направляющей и прямолинейный разбег: равноускоренно вдоль оси рельсы, без столкновений и без управления.
     * Аппарат не взлетает сразу: сначала он разгоняется и идёт строго по линии направляющей (нос не поднимается, скорость
     * растёт с нуля), и только когда скорость дошла до скорости полёта на выбранной мощности, управление переходит
     * к обычному полёту и начинается набор высоты. Чем ниже мощность, тем медленнее и короче разбег.
     */
    private fun tickRail() {
        if (railStart == Vec3.ZERO && railTicks == 0) railStart = position()
        railTicks++
        val t = railTicks.toDouble()
        // Мощность на разбеге: та, с которой аппарат взлетел (рычаг переходит в полёт без сброса)
        entityData.set(ENGINE_POWER, (power * 100.0).toInt().coerceIn(0, 100))
        val direction = Vec3.directionFromRotation(-railElevation, railYaw).normalize()
        val distance = 0.5 * runAccel * t * t
        val pos = railStart.add(direction.scale(distance))
        setPos(pos.x, pos.y, pos.z)
        deltaMovement = direction.scale(runAccel * t)
        roll = 0f
        entityData.set(TURN_RATE, 0f)
        yRot = railYaw
        xRot = -railElevation
        // Звук схода играет в момент, когда аппарат проехал рельсу целиком
        if (!railReleaseSounded && distance >= RAIL_LENGTH) {
            railReleaseSounded = true
            level().playSound(null, x, y, z, ModSounds.WING_DRONE_LAUNCHER_RELEASE.get(), SoundSource.NEUTRAL, 1.2f, 1.1f)
        }
        if (railTicks >= runTicks) {
            // Конец разбега: дальше обычный полёт, скорость плавно нарастает с текущей (она равна целевой скорости на этой мощности).
            flightTicks = 0
            lastInputTime = level().gameTime
        }
    }

    /**
     * Полёт по модели A-10: VehicleEngineUtils.aircraftEngine перенесён сюда с теми же формулами и порядком операций
     * (сопротивление, выравнивание по носу, тяга, подъёмная сила, рыскание и тангаж от мыши, крен от A/D, «флюгер»,
     * автовыравнивание, гравитация 0,06). Шасси, экипаж, энергия и земля не нужны: удар о землю взрывает аппарат.
     * Отличие одно: скорости внутри формул считаются в «единицах самолёта», а в мире аппарат движется на speed_scale
     * от них (deltaMovement = v * speed_scale). Так управляемость остаётся как у A-10, а скорость во столько же раз ниже.
     * Потеря связи включает ветку «подбит» самолёта: управление выключено, нос уходит вниз, аппарат кувыркается и падает.
     */
    private fun tickFlight() {
        keepChunkTicking()
        updateSignal()

        // Нет свежих команд с монитора (вышел, умер, сменил слот): сбрасываем ввод, чтобы он не залипал.
        if ((steeringInput != 0.toShort() || mouseX != 0f || mouseY != 0f) &&
            level().gameTime - lastInputTime > INPUT_TIMEOUT_TICKS
        ) {
            steeringInput = 0
            mouseX = 0f
            mouseY = 0f
        }
        if (signalLost) {
            steeringInput = 0
            mouseX = 0f
            mouseY = 0f
        }
        val keys = steeringInput.toInt()
        val rollLeft = (keys and 0b1) != 0
        val rollRight = (keys and 0b10) != 0
        val pitchUpKey = (keys and 0b100) != 0
        val pitchDownKey = (keys and 0b1000) != 0
        val powerUpKey = (keys and 0b10000) != 0
        val powerDownKey = (keys and 0b100000) != 0

        val scale = SPEED_SCALE
        var vel = deltaMovement.scale(1.0 / scale)
        val speedSqr = vel.lengthSqr()
        val speed = sqrt(speedSqr)
        val view0 = getForwardVector()
        val dotView = vel.dot(view0)
        val normalizedDot = if (speed > 1.0e-6) dotView / speed else 0.0
        val drag = (0.96 - 0.0017 * RESISTANCE * speedSqr - 0.00001 * (1.0 - abs(normalizedDot))).coerceIn(0.01, 0.99)
        vel = vel.add(view0.scale((if (dotView > 0) 0.04 else -0.04) * dotView))
        vel = vel.scale(drag)

        val powerAdd = POWER_INCREMENT
        val powerReduce = POWER_DECREMENT
        if (!signalLost) {
            if (powerUpKey) power = (power + 0.006 * powerAdd).coerceIn(-0.1, MAX_POWER)
            if (powerDownKey) power = max(power - 0.006 * powerReduce, 0.025)
            if (rollRight) {
                holdTick++
                deltaRot -= 0.05f * min(holdTick, 12)
            } else if (rollLeft) {
                holdTick++
                deltaRot += 0.05f * min(holdTick, 12)
            } else {
                holdTick = 0
            }

            // Мыши у оператора нет (она двигает только камеру): клавиши дают «виртуальную мышь» тех же осей, что у A-10.
            // W - нос вверх, S - нос вниз (ось Y, вверх отрицательная), A/D - крен (deltaRot) и небольшой руль курса (ось X).
            val pitchCmd = (if (pitchDownKey) 1f else 0f) - (if (pitchUpKey) 1f else 0f)
            val yawCmd = (if (rollRight) 1f else 0f) - (if (rollLeft) 1f else 0f)
            mouseY = Mth.lerp(KEY_RESPONSE, mouseY, pitchCmd * KEY_PITCH_STICK)
            mouseX = Mth.lerp(KEY_RESPONSE, mouseX, yawCmd * KEY_YAW_STICK)

            val rotSpeed = 0.3f + 3.2f * abs(calculateY(roll))
            val addY = (max(0.24f * speed.toFloat(), 0f) * mouseX).coerceIn(-rotSpeed, rotSpeed)
            val addX = ((dotView - 0.24).coerceIn(0.1, 0.2).toFloat() * mouseY).coerceIn(-3.5f, 3.5f)
            val addZ = deltaRot - (if (abs(roll) > 60) 0f else 0.02f * (60 - abs(roll)) / 60) * mouseX * dotView.toFloat()
            yRot += YAW_SPEED * addY
            xRot += PITCH_SPEED * addX
            if (tickCount > 5) {
                // Нос тянется за вектором скорости (VehicleEngineUtils.updateRotation)
                val d0 = vel.add(0.0, -AIRCRAFT_GRAVITY, 0.0)
                if (abs(xRot) < 60) {
                    val diffY = Mth.wrapDegrees(-(Mth.atan2(d0.x, d0.z) * (180.0 / Math.PI)).toFloat() - yRot)
                    yRot += 0.002f * diffY
                }
                if (abs(xRot) < 90) {
                    val diffX = Mth.wrapDegrees(-(Mth.atan2(d0.y, d0.horizontalDistance()) * (180.0 / Math.PI)).toFloat() - xRot)
                    xRot += 0.01f * diffX
                }
            }
            roll -= ROLL_SPEED * addZ
            // Автовыравнивание крена и притяжение носа к горизонту при малом тангаже
            val xSpeed = 1 - ((abs(xRot) - 60) / 90).coerceIn(0f, 1f)
            val zSpeed = (abs(roll) / 90).coerceIn(0f, 1f)
            if (roll > 0) roll -= min(zSpeed, roll) else if (roll < 0) roll += min(zSpeed, -roll)
            roll *= xSpeed
            if (abs(xRot) < 20 && abs(mouseY) < 0.001) {
                xRot += 0.2f * vel.y.toFloat()
                xRot *= 0.98f
            }

            val flapX = (1 - abs(roll) / 90) * (mouseY * 3).coerceIn(-15f, 15f) -
                    calculateY(roll) * (mouseX * 3).coerceIn(-15f, 15f)
            flap1L = (-flapX - 15 * addZ).coerceIn(-15f, 15f)
            flap1R = (-flapX + 15 * addZ).coerceIn(-15f, 15f)
            flap1L2 = flap1L
            flap1R2 = flap1R
        } else {
            // Связи нет: ветка «подбит» самолёта (управление выключено, нос вниз, кувырок, падение)
            power = max(power - 0.0003, 0.02)
            destroyRot += 0.1f
            xRot += (90 - xRot) * 0.001f * destroyRot
            roll -= destroyRot
            vel = vel.add(0.0, -0.03, 0.0)
            vel = vel.add(0.0, -destroyRot * 0.005, 0.0)
        }
        deltaRot *= 0.9f
        // Жёсткий предел мощности: не выше 100% (1.0) ни при каких настройках
        power = power.coerceIn(-0.1, MAX_POWER)

        val flapAngle = ((flap1L + flap1R + flap1L2 + flap1R2) / 50).toDouble()
        if (xRot > 0 && vel.y > 0) liftOffset -= 0.0005 else liftOffset *= 0.95
        val up = upVector()
        val velLen = vel.length()
        if (velLen > 1.0e-6) {
            vel = vel.add(
                up.scale(
                    (1 - abs(vel.scale(1.0 / velLen).dot(up))) * speed * (0.008 + liftOffset) * LIFT_SPEED *
                            (flapAngle + (4 - 0.25 * abs(dotView)).coerceIn(1.0, 4.0))
                )
            )
        }
        val view = getForwardVector()
        vel = vel.add(view.scale(0.047 * power * SPEED_RATE))
        val vd = 0.05 * vel.dot(up.scale(-1.0))
        if (tickCount > 10 && vd > 0.05 && abs(xRot) < 25) vel = vel.add(view.scale(vd))

        // Гравитация модели A-10 (в самолёте она идёт после двигателя) и перевод в мировые блоки за тик
        vel = vel.add(0.0, -AIRCRAFT_GRAVITY, 0.0)
        deltaMovement = vel.scale(scale)

        // Углы держим в -180..180 (иначе float теряет точность в долгом полёте)
        yRot = Mth.wrapDegrees(yRot)
        xRot = Mth.wrapDegrees(xRot)
        roll = Mth.wrapDegrees(roll)
        entityData.set(TURN_RATE, 0f)
        entityData.set(STEERING, packSurfaces())
        entityData.set(ENGINE_POWER, (power * 100.0).toInt().coerceIn(0, 100))
        flightTicks++
        entityData.set(FLIGHT_TICKS, flightTicks)

        if (WingDroneConfig.PASS_THROUGH_LEAVES.get()) moveIgnoringLeaves(deltaMovement) else move(MoverType.SELF, deltaMovement)

        // Первые тики после схода с рельсы столкновения не взрывают аппарат (старт рядом с препятствием).
        // Вода и пустота не дают столкновения, но снижающийся без связи аппарат не должен улетать в них бесконечно.
        val fellInFluid = signalLost && (isInWater || isInLava || y < level().minBuildHeight)
        if (fellInFluid) {
            shotDown()
            return
        }
        if (flightTicks <= COLLISION_GRACE_TICKS) return
        if (handleFluidContact()) return
        // Любое столкновение на любой скорости (блок, земля, существо, техника, другой аппарат) отнимает всё здоровье
        val other = findCollidingEntity()
        if (other != null || onGround() || horizontalCollision || verticalCollision) {
            if (other is WingDroneEntity) other.shotDown()
            shotDown()
        }
    }

    /**
     * Контакт с жидкостью (только сервер): вода и лава на любой скорости взрывают аппарат, как жёсткий удар.
     * Лава дополнительно даёт всплеск лавы и шипение. Возвращает true, если аппарат уничтожен.
     */
    private fun handleFluidContact(): Boolean {
        val serverLevel = level() as? ServerLevel ?: return false
        if (isInLava) {
            serverLevel.sendParticles(ParticleTypes.LAVA, x, y, z, 12, 0.3, 0.2, 0.3, 0.1)
            serverLevel.playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.LAVA_EXTINGUISH, SoundSource.NEUTRAL, 1f, 1f)
            shotDown()
            return true
        }
        if (!isInWater) return false
        shotDown()
        return true
    }

    /**
     * Движение с теми же правилами столкновений с блоками, что у [move] (порядок осей и остановка у поверхности как у ванили),
     * но листва (тег minecraft:leaves) не мешает: аппарат проходит сквозь неё и не взрывается.
     * Флаги столкновений выставляются так же, как это делает [move], поэтому остальной код реагирует на них одинаково.
     */
    private fun moveIgnoringLeaves(movement: Vec3) {
        var box = boundingBox
        val shapes = collectSolidShapes(level(), this, box.expandTowards(movement))
        var dx = movement.x
        var dy = movement.y
        var dz = movement.z
        if (dy != 0.0) {
            dy = Shapes.collide(Direction.Axis.Y, box, shapes, dy)
            if (dy != 0.0) box = box.move(0.0, dy, 0.0)
        }
        val zFirst = abs(dx) < abs(dz)
        if (zFirst && dz != 0.0) {
            dz = Shapes.collide(Direction.Axis.Z, box, shapes, dz)
            if (dz != 0.0) box = box.move(0.0, 0.0, dz)
        }
        if (dx != 0.0) {
            dx = Shapes.collide(Direction.Axis.X, box, shapes, dx)
            if (!zFirst && dx != 0.0) box = box.move(dx, 0.0, 0.0)
        }
        if (!zFirst && dz != 0.0) dz = Shapes.collide(Direction.Axis.Z, box, shapes, dz)

        var horizontalHit = !Mth.equal(movement.x, dx) || !Mth.equal(movement.z, dz)
        // Граница мира останавливает аппарат, как и обычное движение
        if (!level().worldBorder.isWithinBounds(boundingBox.move(dx, dy, dz))) {
            dx = 0.0
            dz = 0.0
            horizontalHit = true
        }
        horizontalCollision = horizontalHit
        verticalCollision = !Mth.equal(movement.y, dy)
        verticalCollisionBelow = verticalCollision && movement.y < 0.0
        setOnGround(verticalCollisionBelow)
        setPos(x + dx, y + dy, z + dz)
    }

    /**
     * Сущность на пути аппарата: другой аппарат, живое существо, техника мода, лодка и т.п. Пули, предметы, пусковая
     * и наблюдатели не считаются. Рамка чуть шире корпуса и вытянута по движению: на скорости до 1 блока в тик
     * встроенные коллизии движка не всегда успевают сработать.
     */
    private fun findCollidingEntity(): Entity? {
        val box = boundingBox.inflate(0.1).expandTowards(deltaMovement)
        return level().getEntities(this, box) { e ->
            e.isAlive && !e.isSpectator && e !is WingDroneLauncherEntity && e !is WingDroneLauncherPart &&
                (e is WingDroneEntity || e is LivingEntity || e.canBeCollidedWith())
        }.firstOrNull()
    }

    private enum class Link { OK, NO_MONITOR, OUT_OF_RANGE }

    /**
     * Состояние связи (только сервер). Как у FPV, связь определяется привязкой: подключённый игрок онлайн в том же измерении
     * и носит в инвентаре (или во второй руке) монитор, привязанный к этому аппарату. Держать монитор в руке и включать
     * режим управления для связи не нужно (спрятанный монитор не рвёт связь, аппарат летит без команд).
     * Дополнительно, в отличие от FPV, связь ограничена дальностью [currentControlRange]: за ней она обрывается.
     */
    private fun checkLink(): Link {
        val player = EntityFindUtil.findPlayer(level(), controllerId) ?: return Link.NO_MONITOR
        val linked = (player.inventory.items + player.inventory.offhand).any { stack ->
            if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return@any false
            val tag = stack.tag ?: return@any false
            tag.getBoolean(WingDroneMonitorItem.LINKED) &&
                    tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
        }
        if (!linked) return Link.NO_MONITOR
        if (max(abs(player.x - x), abs(player.z - z)) > currentControlRange()) return Link.OUT_OF_RANGE
        return Link.OK
    }

    /** Дальность управления сейчас, исходя из настроек сервера. */
    private fun currentControlRange(): Double {
        val cap = WingDroneConfig.MAX_CONTROL_RANGE.get()
        if (cap > 0) return cap.toDouble()
        val view = (level() as? ServerLevel)?.server?.playerList?.viewDistance ?: 10
        return controlRange(view) * WingDroneConfig.CONTROL_RANGE_MULTIPLIER.get()
    }

    /**
     * Обычный дрон замирает за дистанцией симуляции, а этот продолжает лететь: пока он в воздухе, чанк под ним
     * удерживается обрабатывающим сущности (как у летящей жемчужины Края). Видимость для оператора ограничена
     * дальностью трекинга сущностей сервера, поэтому предел управления ставится на неё, см. [controlRange].
     */
    private fun keepChunkTicking() {
        val serverLevel = level() as? ServerLevel ?: return
        if (WingDroneConfig.KEEP_CHUNK_LOADED.get()) {
            // Радиус 3: уровень билета 30 в своём чанке и 31 (тикают сущности) в соседних. С радиусом 2 соседние чанки получали
            // уровень 32, и на скорости аппарат при пересечении границы чанка за дистанцией симуляции попадал в чанк без
            // тика сущностей: сервер переставал его обновлять, билет в новом чанке больше не продлевался и аппарат застывал.
            // forceTicks = true обязателен: без него билет только держит чанки загруженными, а сущности в них тикают лишь
            // в дистанции симуляции игроков (DistanceManager.inEntityTickingRange). Аппарат дальше неё замирал в воздухе
            // (сервер не тикал и не рассылал его позицию), а когда оператор подходил ближе, связь уже была потеряна.
            serverLevel.chunkSource.addRegionTicket(CHUNK_TICKET, chunkPosition(), 3, id, true)
        }
        val range = currentControlRange().toInt()
        if (entityData.get(CONTROL_RANGE) != range) entityData.set(CONTROL_RANGE, range)
    }

    private fun setSignalState(value: Int) {
        if (entityData.get(SIGNAL_STATE) != value) entityData.set(SIGNAL_STATE, value)
    }

    /**
     * Обратный отсчёт потери связи. Если связи нет дольше signal_loss_seconds конфига (по умолчанию 3 с), она теряется насовсем:
     * аппарат снижается и взрывается при ударе. Пока оператор ни разу не подключался (игрок после запуска ещё берёт
     * монитор в руку), запас увеличен до first_connect_seconds (по умолчанию 10 с). Возврат в зону или монитора в руку до конца отсчёта
     * сбрасывает его. Предупреждение рисует HUD монитора (см. WingDroneHudOverlay), сообщений над хотбаром нет.
     */
    private fun updateSignal() {
        if (signalLost) {
            // Несколько секунд оператор видит шум и «связь потеряна», затем монитор отключается (см. isMonitorShutdown)
            if (signalLostTicks < SIGNAL_LOST_SHUTDOWN_TICKS) signalLostTicks++
            return
        }
        val link = checkLink()
        if (link == Link.OK) {
            everConnected = true
            noSignalTicks = 0
            setSignalState(0)
            return
        }
        noSignalTicks++
        val seconds = if (everConnected) WingDroneConfig.SIGNAL_LOSS_SECONDS.get() else WingDroneConfig.FIRST_CONNECT_SECONDS.get()
        val limit = (seconds * 20.0).toInt()
        val left = limit - noSignalTicks
        if (left < 0) {
            signalLost = true
            steeringInput = 0
            setSignalState(-1)
            level().playSound(null, x, y, z, ModSounds.WING_DRONE_ENGINE_STOP.get(), SoundSource.NEUTRAL, 2f, 0.9f)
            return
        }
        setSignalState(left + 1)
    }

    /** Потеряна ли связь с оператором (аппарат снижается). Только сервер: на клиенте используйте [isCrashing]. */
    fun isSignalLost(): Boolean = signalLost

    /** Связь потеряна достаточно давно: монитор оператора должен выключиться и отключиться (читает WingDroneMonitorItem). */
    fun isMonitorShutdown(): Boolean = signalLost && signalLostTicks >= SIGNAL_LOST_SHUTDOWN_TICKS

    /** Падает ли аппарат без связи. Работает и на клиенте (берётся из синхронизируемого SIGNAL_STATE). */
    fun isCrashing(): Boolean = entityData.get(SIGNAL_STATE) < 0

    /** Крен считает сервер (физика A-10, поле [roll]); клиент плавно догоняет синхронизируемое значение по кратчайшей дуге. */
    private fun updateBank() {
        if (level().isClientSide) {
            bank = Mth.wrapDegrees(bank + Mth.wrapDegrees(entityData.get(BANK) - bank) * BANK_CLIENT_SMOOTHING)
            return
        }
        bank = roll
        entityData.set(BANK, roll)
    }

    /**
     * Клиент, раз в тик: курс и тангаж так же, как у FPV (VehicleEntity.handleClientSync): значение сервера приходит в точных
     * синхронизируемых полях, а клиент проходит 10% оставшейся разницы за тик (yRot += 0.1 * diff, xRot += 0.1 * diff).
     * Первый тик, пусковая и телепорт привязываются сразу.
     */
    private fun smoothClientRotation() {
        val targetYaw = entityData.get(BODY_YAW)
        val targetPitch = entityData.get(BODY_PITCH)
        if (!rotationSynced || abs(Mth.wrapDegrees(targetYaw - yRot)) > ROTATION_SNAP_DEGREES ||
            abs(Mth.wrapDegrees(targetPitch - xRot)) > ROTATION_SNAP_DEGREES
        ) {
            yRot = targetYaw
            xRot = targetPitch
            rotationSynced = true
            return
        }
        yRot += 0.1f * Mth.wrapDegrees(targetYaw - yRot)
        xRot += 0.1f * Mth.wrapDegrees(targetPitch - xRot)
    }

    /**
     * Рули следуют за вводом оператора (клавиши синхронизируются в STEERING), поэтому работают и у наблюдателей.
     * Без управления (рельса, потеря связи) команды плавно возвращаются к нулю.
     */
    /** Упаковка команд рулей в Int: байт 0 - тангаж (+1 нос вверх), байт 1 - крен (+1 влево), по ±[SURFACE_FULL_DEFLECTION] градусов. */
    private fun packSurfaces(): Int {
        val pitchCmd = ((flap1L + flap1R) / 2f / SURFACE_FULL_DEFLECTION).coerceIn(-1f, 1f)
        val rollCmd = ((flap1R - flap1L) / 2f / SURFACE_FULL_DEFLECTION).coerceIn(-1f, 1f)
        val p = Math.round(pitchCmd * 127f) and 0xFF
        val r = Math.round(rollCmd * 127f) and 0xFF
        return p or (r shl 8)
    }

    private fun updateControlSurfaces() {
        // Команды рулей берутся из углов закрылков A-10 (flap1L/flap1R, ±15 градусов), упакованных в STEERING
        val packed = entityData.get(STEERING)
        val targetPitch = (packed and 0xFF).toByte() / 127f
        val targetYaw = ((packed shr 8) and 0xFF).toByte() / 127f
        yawSurface = Mth.lerp(SURFACE_SMOOTHING, yawSurface, targetYaw)
        pitchSurface = Mth.lerp(SURFACE_SMOOTHING, pitchSurface, targetPitch)
        gimbalYaw = Mth.lerp(GIMBAL_SMOOTHING, gimbalYaw, entityData.get(CAMERA_YAW))
        gimbalPitch = Mth.lerp(GIMBAL_SMOOTHING, gimbalPitch, entityData.get(CAMERA_PITCH))
    }

    /** Угол подвеса камеры относительно корпуса, градусы: yaw положительный вправо, pitch положительный вниз. */
    fun getGimbalYaw(partialTick: Float): Float = Mth.lerp(partialTick, previousGimbalYaw, gimbalYaw)

    fun getGimbalPitch(partialTick: Float): Float = Mth.lerp(partialTick, previousGimbalPitch, gimbalPitch)

    /** Команда курса для руля направления и элевонов: +1 влево, -1 вправо. */
    fun getYawSurface(partialTick: Float): Float = Mth.lerp(partialTick, previousYawSurface, yawSurface)

    /** Команда тангажа для элевонов: +1 нос вверх, -1 нос вниз. */
    fun getPitchSurface(partialTick: Float): Float = Mth.lerp(partialTick, previousPitchSurface, pitchSurface)

    fun getPropellerAngle(partialTick: Float): Float =
        Mth.rotLerp(partialTick, previousPropellerAngle, propellerAngle)

    fun getBank(partialTick: Float): Float = Mth.rotLerp(partialTick, previousBank, bank)

    /** Идёт ли ещё разгон по направляющей. */
    fun isOnRail(): Boolean = railTicks < runTicks

    fun getFlightDistance(): Double = position().distanceTo(getLaunchPosition())

    /** Точка запуска синхронизируется с клиентом (нужна HUD). Если не задана, расстояние считается от самого аппарата. */
    fun setLaunchPosition(pos: Vec3) {
        entityData.set(LAUNCH_POS, Optional.of(BlockPos.containing(pos)))
    }

    fun getLaunchPosition(): Vec3 =
        entityData.get(LAUNCH_POS).map { Vec3.atBottomCenterOf(it) }.orElseGet { position() }

    /**
     * Подготовка к запуску с пусковой: аппарат стоит в начале рельсы (текущая позиция),
     * направление задаётся углом поворота платформы и углом возвышения направляющей.
     */
    fun prepareForLaunch(yaw: Float, elevation: Float, powerPercent: Int = 100) {
        // Рычаг мощности продолжается с пусковой: чем выше мощность при взлёте, тем выше скорость полёта
        power = (powerPercent / 100.0).coerceIn(THROTTLE_MIN, 1.0)
        roll = 0f
        bank = 0f
        previousBank = 0f
        deltaRot = 0f
        holdTick = 0
        liftOffset = 0.0
        destroyRot = 0f
        mouseX = 0f
        mouseY = 0f
        // Разбег заканчивается на установившейся скорости A-10 при этой мощности (в мире: умноженной на speed_scale):
        // аппарат сходит с рельсы сразу на крейсерской скорости, подъёмная сила держит его, а не проваливает вниз
        runTicks = RUN_TICKS
        runAccel = launchSpeed(power) / RUN_TICKS
        railReleaseSounded = false
        railStart = position()
        railYaw = yaw
        railElevation = elevation
        railTicks = 0
        yRot = yaw
        yRotO = yaw
        xRot = -elevation
        xRotO = -elevation
        entityData.set(BODY_YAW, yaw)
        entityData.set(BODY_PITCH, -elevation)
        deltaMovement = Vec3.ZERO
        lastInputTime = level().gameTime
    }

    /** Другие сущности (игроки, мобы, другой аппарат) упираются в корпус, а не проходят сквозь него. */
    override fun canBeCollidedWith(): Boolean = !isRemoved

    /** Сам аппарат проходит сквозь пусковые (они стали твёрдыми для остальных), иначе он застревал бы на собственной установке при взлёте. */
    override fun canCollideWith(other: Entity): Boolean =
        other !is WingDroneLauncherEntity && other !is WingDroneLauncherPart && super.canCollideWith(other)

    /** Пули мода находят цель только среди сущностей с isPickable, поэтому аппарат должен быть «твёрдым» для них. */
    override fun isPickable(): Boolean = !isRemoved

    /** Максимальное и текущее здоровье (сервер и клиент знают только максимум из конфига, текущее считает сервер). */
    fun getMaxHealth(): Float = WingDroneConfig.MAX_HEALTH.get().toFloat()

    fun getHealth(): Float = (getMaxHealth() - damageTaken).coerceAtLeast(0f)

    /**
     * Урон по аппарату (только сервер): любой урон (пули, взрывы, стрелы и т.д.) отнимает реальное значение от
     * здоровья [WingDroneConfig.MAX_HEALTH]. Когда здоровье кончается, аппарат взрывается на месте тем же взрывом,
     * что и при ударе о землю.
     */
    override fun hurt(source: DamageSource, amount: Float): Boolean {
        if (level().isClientSide || isRemoved || detonated) return false
        if (isInvulnerableTo(source) || source.`is`(ModTags.DamageTypes.VEHICLE_IMMUNE)) return false
        if (amount <= 0f) return false
        // Лом (удар в ближнем бою) ломает аппарат вдвое сильнее обычного урона
        val melee = source.directEntity as? net.minecraft.world.entity.player.Player
        val crowbar = melee != null && melee.mainHandItem.`is`(ModTags.Items.TOOLS_CROWBAR)
        damageTaken += if (crowbar) amount * CROWBAR_DAMAGE_MULTIPLIER else amount
        if (damageTaken >= getMaxHealth()) {
            shotDown()
        } else {
            level().playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, 0.4f, 1.8f)
            (level() as? ServerLevel)?.sendParticles(ParticleTypes.CRIT, x, y, z, 6, 0.2, 0.2, 0.2, 0.15)
        }
        return true
    }

    /** Сбит: взрыв на месте, как при ударе, и удаление сущности (повторный вызов невозможен). */
    fun shotDown() {
        if (detonated) return
        detonated = true
        detonateOnImpact()
        discard()
    }

    private fun detonateOnImpact() {
        detonated = true
        detonate(level(), this, x, y, z, EntityFindUtil.findPlayer(level(), controllerId))
    }

    /**
     * ПКМ монитором «Wing Drone» по самому аппарату подключает монитор к нему (иконка монитора меняется).
     * Shift+ПКМ отключает (как у FPV). Чужой аппарат подключить нельзя.
     */
    override fun interact(player: net.minecraft.world.entity.player.Player, hand: net.minecraft.world.InteractionHand): net.minecraft.world.InteractionResult {
        val stack = player.getItemInHand(hand)
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return net.minecraft.world.InteractionResult.PASS
        if (level().isClientSide) return net.minecraft.world.InteractionResult.SUCCESS
        val tag = stack.getOrCreateTag()
        val linkedHere = tag.getBoolean(WingDroneMonitorItem.LINKED) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
        if (player.isShiftKeyDown) {
            // Как у FPV: Shift+ПКМ отключает монитор. Без привязки связи нет: аппарат теряет её и падает.
            if (!linkedHere) return net.minecraft.world.InteractionResult.PASS
            WingDroneMonitorItem.disLink(stack)
            if (controllerId == player.stringUUID) controllerId = "none"
            steeringInput = 0
            player.displayClientMessage(
                net.minecraft.network.chat.Component.translatable("tips.superbwarfare.monitor.unlinked")
                    .withStyle(net.minecraft.ChatFormatting.RED), true
            )
        } else {
            if (linkedHere) return net.minecraft.world.InteractionResult.CONSUME
            // Монитор уже привязан к другому аппарату (или пусковой): подключить его ещё и к этому нельзя
            if (tag.getBoolean(WingDroneMonitorItem.LINKED)) {
                player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("tips.superbwarfare.monitor.already_linked")
                        .withStyle(net.minecraft.ChatFormatting.RED), true
                )
                return net.minecraft.world.InteractionResult.CONSUME
            }
            if (controllerId != "none" && controllerId != player.stringUUID) {
                player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("tips.superbwarfare.wing_drone_monitor.launcher_busy")
                        .withStyle(net.minecraft.ChatFormatting.RED), true
                )
                return net.minecraft.world.InteractionResult.CONSUME
            }
            WingDroneMonitorItem.linkToWingDrone(stack, this, player)
        }
        level().playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.ARROW_HIT_PLAYER,
            net.minecraft.sounds.SoundSource.PLAYERS, 0.5f, 1f)
        return net.minecraft.world.InteractionResult.CONSUME
    }

    fun setController(playerId: String) {
        controllerId = playerId
    }

    fun getController(): String = controllerId

    /** Углы камеры оператора относительно корпуса (клиент шлёт их при повороте мыши). */
    fun acceptCamera(playerId: String, yaw: Float, pitch: Float) {
        if (controllerId != playerId) return
        if (!yaw.isFinite() || !pitch.isFinite()) return
        entityData.set(CAMERA_YAW, yaw.coerceIn(-CAMERA_MAX_YAW, CAMERA_MAX_YAW))
        entityData.set(CAMERA_PITCH, pitch.coerceIn(CAMERA_MIN_PITCH, CAMERA_MAX_PITCH))
    }

    fun acceptInput(playerId: String, keys: Short) {
        if (controllerId != playerId) return
        steeringInput = keys
        lastInputTime = level().gameTime
    }

    fun clearInput() {
        steeringInput = 0
        mouseX = 0f
        mouseY = 0f
    }

    override fun registerControllers(controllers: AnimatableManager.ControllerRegistrar) {
        // Выбор анимации по синхронизируемому состоянию, поэтому одинаково работает на клиенте оператора и наблюдателей.
        // Переход в 6 тиков смягчает смену поз: взлёт заканчивается в нейтральной позе, падение начинается из любой.
        controllers.add(AnimationController<WingDroneEntity>(this, "flight", 6) { state ->
            when {
                isCrashing() -> state.setAndContinue(CRASH)
                entityData.get(FLIGHT_TICKS) < TAKEOFF_ANIM_TICKS -> state.setAndContinue(TAKEOFF)
                else -> state.setAndContinue(FLY)
            }
        })
    }

    override fun getAnimatableInstanceCache(): AnimatableInstanceCache = cache

    /**
     * Клиент: позиция из пакетов движения не ставится сразу, а запоминается и применяется в tick() после super.tick()
     * (иначе setOldPosAndRot() обнуляет интерполяцию кадров). Схема точно как у FPV (VehicleEntity.lerpTo/handleClientSync):
     * каждый пакет задаёт цель и число шагов 10, а за тик аппарат проходит 1/шагов оставшегося пути. Квантованный поворот из пакета
     * игнорируется: точный курс и тангаж приходят через BODY_YAW/BODY_PITCH.
     */
    override fun lerpTo(x: Double, y: Double, z: Double, yRot: Float, xRot: Float, steps: Int, teleport: Boolean) {
        pendingX = x
        pendingY = y
        pendingZ = z
        interpolationSteps = FPV_INTERPOLATION_STEPS
        if (teleport) snapPendingPosition = true
    }

    private var pendingX = 0.0
    private var pendingY = 0.0
    private var pendingZ = 0.0
    private var interpolationSteps = 0
    private var snapPendingPosition = false

    /**
     * Клиент, раз в тик: шаг интерполяции FPV. Телепорт и скачок больше 16 блоков (появление, смена измерения) применяются без
     * пролёта: у FPV их нет, но без этого аппарат «ехал» бы через полкарты.
     */
    private fun applyPendingPosition() {
        if (interpolationSteps <= 0) return
        if (snapPendingPosition || distanceToSqr(pendingX, pendingY, pendingZ) > TELEPORT_SNAP_DISTANCE_SQR) {
            snapPendingPosition = false
            setPos(pendingX, pendingY, pendingZ)
            xo = pendingX; yo = pendingY; zo = pendingZ
            xOld = pendingX; yOld = pendingY; zOld = pendingZ
            interpolationSteps = 0
            return
        }
        val steps = interpolationSteps.toDouble()
        setPos(x + (pendingX - x) / steps, y + (pendingY - y) / steps, z + (pendingZ - z) / steps)
        interpolationSteps--
    }

    override fun getAddEntityPacket(): Packet<ClientGamePacketListener> =
        NetworkHooks.getEntitySpawningPacket(this)

    companion object {
        /**
         * Взрыв «Wing Drone» в точке (сервер): в точности взрыв снаряда РПГ (RpgRocketStandardEntity -> FastThrowableProjectile.buildExplosion).
         * Тот же CustomExplosion.Builder: тип урона CUSTOM_EXPLOSION с виновником [attacker] (оператор), тот же расчёт урона и блоков
         * (в том числе общий конфиг взрывов мода), и тот же набор частиц, звуков и тряски экрана по радиусу (ParticleTool.spawnExplosionParticles).
         * Отличаются только числа: урон и радиус берутся из конфига (по умолчанию 80 и 5, как у РПГ). Один взрыв для удара, сбитого
         * аппарата, аппарата на пусковой и сломанной пусковой. [source] нужен взрыву как прямой источник: сам аппарат или пусковая.
         */
        @JvmStatic
        @JvmOverloads
        fun detonate(level: Level, source: Entity, x: Double, y: Double, z: Double, attacker: Entity? = null) {
            if (level.isClientSide) return
            CustomExplosion.Builder(source)
                .attacker(attacker)
                .damage(WingDroneConfig.EXPLOSION_DAMAGE.get().toFloat())
                .radius(WingDroneConfig.EXPLOSION_RADIUS.get().toFloat())
                .position(Vec3(x, y, z))
                .beast(false)
                .destroyBlock(WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get())
                .explode()
        }

        /** Скачок позиции больше 16 блоков за пакет считается телепортом и не интерполируется. */
        private const val TELEPORT_SNAP_DISTANCE_SQR = 256.0

        /** Число шагов интерполяции позиции: как у FPV (VehicleEntity.lerpTo). */
        private const val FPV_INTERPOLATION_STEPS = 10

        /** Сколько тиков после потери связи показывается шум, прежде чем монитор отключится (3 с). */
        const val SIGNAL_LOST_SHUTDOWN_TICKS = 60

        // Параметры полёта (аналог EngineInfo у A-10, все множители по умолчанию равны 1) и масштаб скорости: см. WingDroneConfig.
        private val SPEED_SCALE: Double get() = WingDroneConfig.SPEED_SCALE.get()
        private val POWER_INCREMENT: Float get() = WingDroneConfig.INCREMENT.get().toFloat()
        private val POWER_DECREMENT: Float get() = WingDroneConfig.DECREMENT.get().toFloat()
        private val PITCH_SPEED: Float get() = WingDroneConfig.PITCH_SPEED.get().toFloat()
        private val YAW_SPEED: Float get() = WingDroneConfig.YAW_SPEED.get().toFloat()
        private val ROLL_SPEED: Float get() = WingDroneConfig.ROLL_SPEED.get().toFloat()
        private val LIFT_SPEED: Double get() = WingDroneConfig.LIFT_SPEED.get()
        private val SPEED_RATE: Double get() = WingDroneConfig.SPEED_RATE.get()
        private val RESISTANCE: Double get() = WingDroneConfig.RESISTANCE.get()

        /** Гравитация модели A-10 (VehicleEntity, «единицы самолёта» за тик). */
        private const val AIRCRAFT_GRAVITY = 0.06

        /** Отклик «виртуальной мыши» от клавиш за тик (0..1) и её размах по осям тангажа и курса (как мышь у A-10). */
        private const val KEY_RESPONSE = 0.25f
        private const val KEY_PITCH_STICK = 8f
        private const val KEY_YAW_STICK = 1.5f

        /** Угол закрылка (градусы), при котором руль на модели отклонён полностью. */
        private const val SURFACE_FULL_DEFLECTION = 10f

        /** Предельная мощность: 100%. */
        private const val MAX_POWER = 1.0

        /** Доля расхождения с крена сервера, которую клиент выбирает за тик. */
        private const val BANK_CLIENT_SMOOTHING = 0.35f
        /** Порог привязки курса и тангажа без сглаживания, градусы. */
        private const val ROTATION_SNAP_DEGREES = 60f
        private const val PROPELLER_STEP = 120f

        /**
         * Установившаяся скорость A-10 на постоянной тяге [power] в прямолинейном полёте («единицы самолёта»: умножьте на speed_scale
         * для мира). Те же формулы, что в tickFlight: выравнивание по носу, сопротивление, тяга.
         */
        @JvmStatic
        fun equilibriumSpeed(power: Double): Double {
            val resistance = WingDroneConfig.RESISTANCE.get()
            val rate = WingDroneConfig.SPEED_RATE.get()
            var v = 0.0
            repeat(800) {
                val drag = (0.96 - 0.0017 * resistance * v * v).coerceIn(0.01, 0.99)
                v = (v + 0.04 * v) * drag + 0.047 * power * rate
            }
            return v
        }

        /** Скорость схода с рельсы в мире (блоков за тик) при тяге [power]. */
        @JvmStatic
        fun launchSpeed(power: Double): Double = equilibriumSpeed(power) * WingDroneConfig.SPEED_SCALE.get()

        /** Во сколько раз удар ломом сильнее по аппарату, чем обычный урон. */
        private const val CROWBAR_DAMAGE_MULTIPLIER = 2f

        /** Скорость, с которой рули догоняют команду (доля за тик): серво не двигается мгновенно. */
        private const val SURFACE_SMOOTHING = 0.22f
        private const val GIMBAL_SMOOTHING = 0.4f

        /** Пределы поворота камеры относительно корпуса, градусы (pitch положительный вниз). */
        const val CAMERA_MAX_YAW = 135f
        const val CAMERA_MIN_PITCH = -25f
        const val CAMERA_MAX_PITCH = 90f

        /** Разбег по линии направляющей: длительность (тиков) и длина самой рельсы (блоков), после неё аппарат идёт по инерции строго прямо. */
        const val RUN_TICKS = 20
        const val RAIL_LENGTH = 1.0

        /** Длина разбега в блоках при заданной мощности (для проверки свободного пути): 0.5 * v * T, v = скорость полёта на этой мощности. */
        @JvmStatic
        fun runDistance(powerPercent: Int): Double =
            0.5 * launchSpeed((powerPercent / 100.0).coerceIn(THROTTLE_MIN, 1.0)) * RUN_TICKS

        /** Сколько тиков после схода с рельсы столкновения не приводят к взрыву. */
        private const val COLLISION_GRACE_TICKS = 8

        /** Через сколько тиков без пакетов с монитора ввод считается отпущенным (клиент шлёт раз в 5 тиков). */
        private const val INPUT_TIMEOUT_TICKS = 20L

        private val FLY = RawAnimation.begin().thenLoop("animation.wing_drone.fly")

        /**
         * Взлёт: 1,4 с на месте (дрожь на рельсе, отделение, упругий изгиб крыльев), потом обычный полёт.
         * Пока FLIGHT_TICKS меньше [TAKEOFF_ANIM_TICKS] (рельса и первая секунда после неё), играет она.
         */
        private val TAKEOFF = RawAnimation.begin()
            .thenPlay("animation.wing_drone.takeoff")
            .thenLoop("animation.wing_drone.fly")
        private const val TAKEOFF_ANIM_TICKS = 20

        /** Падение без связи: секунда кувырка (crash), затем бесконечное вращение с дрожью крыльев (crash_loop). */
        private val CRASH = RawAnimation.begin()
            .thenPlay("animation.wing_drone.crash")
            .thenLoop("animation.wing_drone.crash_loop")

        @JvmField
        val FLIGHT_TICKS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Для HUD: 0 связь есть, больше 0 идёт отсчёт потери (оставшиеся тики + 1), -1 связь потеряна. */
        @JvmField
        val SIGNAL_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Клавиши оператора (биты: 1 влево, 2 вправо, 4 нос вверх, 8 нос вниз) для анимации рулей. */
        @JvmField
        val STEERING: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Фактическая угловая скорость рыскания для синхронного крена модели на клиентах. */
        @JvmField
        val TURN_RATE: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        /** Крен корпуса, градусы (сервер считает, клиент плавно догоняет). */
        @JvmField
        val BANK: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        /** Мощность двигателя для HUD, проценты 0..100. */
        @JvmField
        val ENGINE_POWER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Минимальная тяга на пусковой: 40% (ниже подъёмная сила A-10 не держит аппарат). */
        private const val THROTTLE_MIN = 0.40

        @JvmField
        val ENGINE_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        const val ENGINE_RUNNING = 0
        const val ENGINE_STALLED = 1
        const val ENGINE_RESTARTING = 2

        @JvmField
        val CAMERA_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val CAMERA_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        /** Для HUD: предел управления в блоках, который сервер вычислил для этого аппарата. */
        @JvmField
        val CONTROL_RANGE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val CHUNK_TICKET: TicketType<Int> = TicketType.create("superbwarfare_wing_drone", Comparator<Int> { a, b -> a.compareTo(b) }, 20)

        /**
         * Базовая дальность = дальность FPV: ваниль не передаёт клиенту сущность дальше (view-distance - 1) чанков.
         * Для Wing Drone этот потолок снят миксином ChunkMapTrackedEntityMixin, и дальность управления умножается на
         * control_range_multiplier конфига (по умолчанию 2.5). Если миксин не применился, действует обычный потолок. Обычный
         * дрон ограничен ещё и дистанцией симуляции, а этот остаётся в игре за счёт тикета чанка, так что при
         * view-distance больше simulation-distance дальность заметно больше.
         */
        /**
         * Формы столкновений блоков в области [box], кроме листвы (если включено в конфиге).
         * Используется и движением аппарата, и проверкой свободного пути пусковой.
         */
        @JvmStatic
        fun collectSolidShapes(level: Level, entity: Entity, box: AABB): List<VoxelShape> {
            val ignoreLeaves = WingDroneConfig.PASS_THROUGH_LEAVES.get()
            val context = CollisionContext.of(entity)
            val shapes = ArrayList<VoxelShape>()
            val eps = 1.0E-7
            val pos = BlockPos.MutableBlockPos()
            for (bx in Mth.floor(box.minX - eps)..Mth.floor(box.maxX + eps)) {
                for (bz in Mth.floor(box.minZ - eps)..Mth.floor(box.maxZ + eps)) {
                    if (!level.hasChunkAt(BlockPos(bx, level.minBuildHeight, bz))) continue
                    for (by in Mth.floor(box.minY - eps)..Mth.floor(box.maxY + eps)) {
                        pos.set(bx, by, bz)
                        val state = level.getBlockState(pos)
                        if (state.isAir) continue
                        if (ignoreLeaves && state.`is`(BlockTags.LEAVES)) continue
                        val shape = state.getCollisionShape(level, pos, context)
                        if (!shape.isEmpty) shapes.add(shape.move(bx.toDouble(), by.toDouble(), bz.toDouble()))
                    }
                }
            }
            return shapes
        }

        /** Свободен ли объём [box] от блоков (листва не считается препятствием, если включено в конфиге) и твёрдых сущностей. */
        @JvmStatic
        fun isVolumeFree(level: Level, entity: Entity, box: AABB): Boolean {
            if (level.getEntityCollisions(entity, box).isNotEmpty()) return false
            val boxShape = Shapes.create(box)
            return collectSolidShapes(level, entity, box).none { Shapes.joinIsNotEmpty(it, boxShape, net.minecraft.world.phys.shapes.BooleanOp.AND) }
        }

        @JvmStatic
        fun controlRange(viewDistanceChunks: Int): Double =
            ((viewDistanceChunks - 1) * 16.0).coerceAtLeast(48.0)

        /** Точные курс и тангаж корпуса (пакет движения передаёт их с шагом 1,4 градуса). */
        @JvmField
        val BODY_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val BODY_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val LAUNCH_POS: EntityDataAccessor<Optional<BlockPos>> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.OPTIONAL_BLOCK_POS)
    }
}
