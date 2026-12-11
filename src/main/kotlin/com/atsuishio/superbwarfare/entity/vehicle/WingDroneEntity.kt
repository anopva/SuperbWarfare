package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.client.WingDroneFlybyClient
import com.atsuishio.superbwarfare.client.WingDroneStallClient
import com.atsuishio.superbwarfare.config.server.WingDroneConfig
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.network.message.receive.ExplosionParticleMessage
import com.atsuishio.superbwarfare.network.message.receive.ShakeClientMessage
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.CustomExplosion
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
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
 *  2. Взлёт: первые [TAKEOFF_TICKS] тиков после схода с рельсы аппарат плавно выходит на набор высоты.
 *  3. Обычный полёт с управлением с монитора.
 *
 * Полёт здесь аркадный и предназначен только для игрового мира Minecraft.
 */
class WingDroneEntity(type: EntityType<out WingDroneEntity>, level: Level) : Entity(type, level), GeoEntity {
    private val cache: AnimatableInstanceCache = GeckoLibUtil.createInstanceCache(this)

    private var propellerAngle = 0f
    private var previousPropellerAngle = 0f
    private var bank = 0f
    private var previousBank = 0f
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

    /** Состояние двигателя в полёте: сглаженная мощность винта (клиент и сервер) и таймер фазы (сервер). */
    private var propellerPower = 1f
    private var stallTimer = 0

    /** Рычаг мощности двигателя оператора: доля от разгонной скорости, от [THROTTLE_MIN] до 1 (только сервер). */
    private var throttle = 1.0

    /** Сглаженная угловая скорость рыскания (градусы за тик); физика обновляется только сервером. */
    private var yawVelocity = 0f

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

    // Целевой тангаж хранится отдельно от фактического угла (только сервер).
    private var desiredPitch = 0f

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
        tag.putDouble("Throttle", throttle)
        tag.putFloat("PropellerAngle", propellerAngle)
        tag.putFloat("Bank", bank)
        tag.putFloat("DesiredPitch", desiredPitch)
        tag.putFloat("YawVelocity", yawVelocity)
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
        if (tag.contains("Throttle")) throttle = tag.getDouble("Throttle").coerceIn(THROTTLE_MIN, 1.0)
        if (tag.contains("PropellerAngle")) propellerAngle = tag.getFloat("PropellerAngle")
        if (tag.contains("Bank")) bank = tag.getFloat("Bank")
        if (tag.contains("DesiredPitch")) desiredPitch = tag.getFloat("DesiredPitch")
        if (tag.contains("YawVelocity")) yawVelocity = tag.getFloat("YawVelocity").coerceIn(-MAX_YAW_RATE, MAX_YAW_RATE)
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
        propellerPower += (enginePower - propellerPower) * 0.1f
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
            yRot = entityData.get(BODY_YAW)
            xRot = entityData.get(BODY_PITCH)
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

    /** Состояние двигателя: 0 работает, 1 заглох, 2 запускается снова (синхронизируется всем клиентам). */
    fun getEngineState(): Int = entityData.get(ENGINE_STATE)

    /**
     * Фактическое направление носа. Геометрия модели смотрит локальной осью -Z;
     * GeoEntityRenderer разворачивает её на 180° и тем самым совмещает нос с look-вектором Minecraft.
     * Вектор один для физики, выхлопа и ориентации модели — никаких отдельных знаков/осей.
     */
    fun getForwardVector(): Vec3 = Vec3.directionFromRotation(xRot, yRot).normalize()

    /** Выхлоп направлен строго от носа к хвосту, включая вертикальную составляющую тангажа. */
    fun getExhaustBack(): Vec3 = getForwardVector().scale(-1.0)

    /** Позиция трубы: назад вдоль фюзеляжа и вверх по локальной оси корпуса. */
    fun getExhaustMuzzle(): Vec3 {
        val forward = getForwardVector()
        val right = Vec3(Mth.cos(yRot * Mth.DEG_TO_RAD).toDouble(), 0.0,
            Mth.sin(yRot * Mth.DEG_TO_RAD).toDouble()).normalize()
        val up = forward.cross(right).normalize()
        val back = forward.scale(-1.0)
        return position().add(back.scale(WingDroneExhaustClient.BACK)).add(up.scale(WingDroneExhaustClient.UP))
    }

    /**
     * Случайная остановка двигателя в полёте (только сервер): заглох (тишина и падение скорости), затем стартёр
     * и двигатель снова схватывает. Звуки играет клиент по смене состояния.
     */
    private fun tickEngineStall() {
        val state = entityData.get(ENGINE_STATE)
        if (signalLost) {
            if (state != ENGINE_RUNNING) entityData.set(ENGINE_STATE, ENGINE_RUNNING)
            stallTimer = 0
            return
        }
        if (state == ENGINE_RUNNING) {
            val chance = WingDroneConfig.ENGINE_STALL_CHANCE.get() / 20.0
            if (chance > 0.0 && flightTicks > STALL_MIN_FLIGHT_TICKS && random.nextDouble() < chance) {
                stallTimer = STALL_DEAD_MIN_TICKS + random.nextInt(STALL_DEAD_EXTRA_TICKS)
                entityData.set(ENGINE_STATE, ENGINE_STALLED)
            }
        } else if (--stallTimer <= 0) {
            if (state == ENGINE_STALLED) {
                stallTimer = STALL_RESTART_TICKS
                entityData.set(ENGINE_STATE, ENGINE_RESTARTING)
            } else {
                entityData.set(ENGINE_STATE, ENGINE_RUNNING)
            }
        }
    }

    /** Дым из выхлопной трубы (только клиент): обычный в полёте, усиленный при запуске после остановки, нет при заглохшем. */
    private fun spawnExhaustSmoke(engineState: Int) {
        if (engineState == ENGINE_STALLED) return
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
        entityData.set(ENGINE_POWER, (throttle * 100.0).toInt().coerceIn(0, 100))
        val direction = Vec3.directionFromRotation(-railElevation, railYaw).normalize()
        val distance = 0.5 * runAccel * t * t
        val pos = railStart.add(direction.scale(distance))
        setPos(pos.x, pos.y, pos.z)
        deltaMovement = direction.scale(runAccel * t)
        yawVelocity = 0f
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

    private fun tickFlight() {
        keepChunkTicking()
        updateSignal()
        tickEngineStall()

        // Нет свежих команд с монитора (вышел, умер, сменил слот): сбрасываем ввод, чтобы он не залипал.
        if (steeringInput != 0.toShort() && level().gameTime - lastInputTime > INPUT_TIMEOUT_TICKS) {
            steeringInput = 0
        }

        if (signalLost) steeringInput = 0
        // Ввод синхронизируется с клиентами, чтобы рули и элевоны двигались так же, как у оператора
        entityData.set(STEERING, steeringInput.toInt() and 0b1111)
        val steerLeft = (steeringInput.toInt() and 0b1) != 0
        val steerRight = (steeringInput.toInt() and 0b10) != 0
        // Непрерывное руление с ограничением углового ускорения.
        // Это убирает скачок рыскания в первый тик, а также резкий щелчок при
        // перекладке руля с полного левого на полный правый. Максимальная скорость
        // поворота остаётся высокой, поэтому аппарат быстро меняет курс.
        // Положительный yRot в Minecraft = поворот ВПРАВО (по часовой при виде сверху; так же мышь вправо
        // увеличивает yRot игрока). Поэтому «влево» уменьшает курс, «вправо» увеличивает.
        // Знак согласован с креном (положительный bank = правый крен в WingDroneRenderer) и с подъёмной силой ниже.
        val turnInput = when {
            steerLeft && !steerRight -> -1f
            steerRight && !steerLeft -> 1f
            else -> 0f
        }
        // Управляемость адаптируется к воздушной скорости: на малой скорости аппарат
        // сохраняет отзывчивость, но не получает чрезмерный рычажный момент; на высокой
        // скорость поворота ограничена, чтобы не возникали резкие перегрузочные виражи.
        val controlAirspeed = deltaMovement.length()
        val turnAuthority = (controlAirspeed / AERO_REFERENCE_SPEED)
            .coerceIn(MIN_TURN_AUTHORITY, MAX_TURN_AUTHORITY)
        // Предел бокового ускорения: чем выше скорость, тем шире дуга виража (см. loadLimitedYawRate)
        val maxTurnRate = minOf(MAX_YAW_RATE * turnAuthority.toFloat(), loadLimitedYawRate(controlAirspeed))
        val targetYawVelocity = turnInput * maxTurnRate
        val yawAcceleration = if (turnInput == 0f) YAW_RATE_BRAKE else YAW_RATE_ACCEL * turnAuthority.toFloat()
        val yawDelta = (targetYawVelocity - yawVelocity)
            .coerceIn(-yawAcceleration, yawAcceleration)
        yawVelocity = (yawVelocity + yawDelta).coerceIn(-MAX_YAW_RATE, MAX_YAW_RATE)
        entityData.set(TURN_RATE, yawVelocity)
        // Курс держим в -180..180: без этого yRot растёт бесконечно и теряет точность float в долгом полёте.
        yRot = Mth.wrapDegrees(yRot + yawVelocity)
        val pitchUp = (steeringInput.toInt() and 0b100) != 0
        val pitchDown = (steeringInput.toInt() and 0b1000) != 0
        if (signalLost) {
            // Связи нет: нос быстро, но постепенно опускается (фиксированная скорость наклона), траектория
            // изгибается дугой, потому что вектор скорости отстаёт от направления корпуса
            desiredPitch = (desiredPitch + LOST_SIGNAL_PITCH_RATE).coerceAtMost(LOST_SIGNAL_MAX_PITCH)
        } else if (pitchUp xor pitchDown) {
            desiredPitch = (desiredPitch + if (pitchUp) -PITCH_RATE else PITCH_RATE).coerceIn(-32f, 32f)
        } else if (flightTicks < TAKEOFF_TICKS) {
            // Взлёт: без ввода тангаж плавно уходит к умеренному набору высоты.
            desiredPitch = Mth.lerp(0.05f, desiredPitch, TAKEOFF_CLIMB_PITCH)
        } else {
            // После первоначального набора высоты самолёт выравнивается, а не продолжает
            // бесконечно задирать нос и уходить вверх без команды оператора.
            desiredPitch = Mth.lerp(0.025f, desiredPitch, 0f)
        }
        // Корпус следует за заданным тангажом с демпфированием: без резкого snap к углу.
        xRot = Mth.lerp(PITCH_RESPONSE, xRot, desiredPitch)

        val maxSpeed = WingDroneConfig.MAX_SPEED.get()
        val baseSpeed = WingDroneConfig.BASE_SPEED.get()
        val rampTicks = WingDroneConfig.SPEED_RAMP_TICKS.get().coerceAtLeast(1)
        val speedRamp = (maxSpeed - baseSpeed) / rampTicks
        // Ctrl добавляет мощность, Shift убавляет: чуть ниже или выше обычной разгонной скорости
        val throttleUp = (steeringInput.toInt() and 0b10000) != 0
        val throttleDown = (steeringInput.toInt() and 0b100000) != 0
        if (!signalLost && (throttleUp xor throttleDown)) {
            throttle = (throttle + if (throttleUp) THROTTLE_STEP else -THROTTLE_STEP).coerceIn(THROTTLE_MIN, 1.0)
        }
        val speed = (baseSpeed + flightTicks.coerceAtMost(rampTicks) * speedRamp).coerceAtMost(maxSpeed) *
            throttle * (if (entityData.get(ENGINE_STATE) != ENGINE_RUNNING) STALL_SPEED_FACTOR else 1.0)
        // Мощность для HUD: положение рычага в процентах (та же шкала, что на пусковой). Скорость пропорциональна рычагу;
        // при остановке двигателя показывается просевшая мощность.
        val stallFactor = if (entityData.get(ENGINE_STATE) != ENGINE_RUNNING) STALL_SPEED_FACTOR else 1.0
        entityData.set(ENGINE_POWER, (throttle * stallFactor * 100.0).toInt().coerceIn(0, 100))
        // Самолёт всегда сохраняет положительную воздушную скорость: throttle только меняет
        // скорость, но не превращает аппарат в зависающий квадрокоптер и не даёт ему остановиться.
        val direction = getForwardVector()
        // Минимальная целевая скорость действует только при работающем двигателе.
        // При остановленном/перезапускающемся двигателе не подталкиваем аппарат
        // скрытой «поддерживающей тягой»: он должен планировать и терять скорость.
        val engineRunning = entityData.get(ENGINE_STATE) == ENGINE_RUNNING
        val minimumAirspeed = if (engineRunning) baseSpeed * THROTTLE_MIN else 0.0
        val targetAirspeed = speed.coerceAtLeast(minimumAirspeed)
        // Единая самолётная модель: тяга действует вдоль продольной оси, боковой
        // снос затухает аэродинамически, а подъёмная сила зависит от воздушной
        // скорости и угла атаки. Скорость не поворачивается мгновенно вслед за носом.
        val velocity = deltaMovement
        val forwardSpeed = velocity.dot(direction)
        val residualVelocity = velocity.subtract(direction.scale(forwardSpeed))

        // Сопротивление боковому скольжению растёт со скоростью, но не обнуляет
        // инерцию. На малой скорости демпфирование мягче, на высокой — устойчивее.
        val airspeed = velocity.length().coerceAtLeast(0.001)
        val speedRatio = (airspeed / AERO_REFERENCE_SPEED).coerceIn(0.25, 1.8)
        val lateralDamping = (1.0 - (1.0 - LATERAL_AIR_DAMPING) * speedRatio).coerceIn(0.82, 0.985)
        val verticalDamping = (1.0 - (1.0 - VERTICAL_AIR_DAMPING) * speedRatio).coerceIn(0.90, 0.99)
        val lateralVelocity = Vec3(residualVelocity.x, 0.0, residualVelocity.z).scale(lateralDamping)
        val verticalVelocity = Vec3(0.0, residualVelocity.y * verticalDamping, 0.0)

        val speedError = targetAirspeed - forwardSpeed
        val forwardAcceleration = (speedError * FLIGHT_RESPONSE)
            .coerceIn(-MAX_SPEED_CHANGE_PER_TICK, MAX_SPEED_CHANGE_PER_TICK)
        // Не зажимаем продольную скорость: при резком развороте проекция на новый
        // курс может быть отрицательной. Это нормальная инерция, а не ошибка.
        val nextForwardSpeed = forwardSpeed + forwardAcceleration
        var nextVelocity = direction.scale(nextForwardSpeed).add(lateralVelocity).add(verticalVelocity)

        // Подъёмная сила крыла зависит от угла атаки — разницы между направлением
        // носа и фактической траекторией. Небольшой угол установки крыла поддерживает
        // горизонтальный крейсерский полёт; ограничение AoA предотвращает «лифт».
        val horizontalAirspeed = velocity.horizontalDistance().coerceAtLeast(0.001)
        val flightPathPitch = Math.toDegrees(kotlin.math.atan2(velocity.y, horizontalAirspeed))
        val nosePitch = -xRot.toDouble()
        val forwardAirspeed = nextForwardSpeed.coerceAtLeast(0.0)
        // Плавная кривая подъёма на малой скорости без резкого порога.
        val speedLiftRatio = (forwardAirspeed / AERO_STALL_SPEED).coerceIn(0.0, 1.0)
        val lowSpeedLiftFactor = speedLiftRatio * speedLiftRatio * (3.0 - 2.0 * speedLiftRatio)
        // Автоматическая аэродинамическая триммировка: на высокой скорости нужен
        // меньший угол атаки, а в вираже — больший, чтобы компенсировать наклон крыла.
        // На малой скорости требуемый AoA ограничен MAX_AOA_DEGREES: аппарат не получает
        // бесплатную подъёмную силу и естественно проседает при недостатке скорости.
        val bankRadians = Math.toRadians(bank.toDouble())
        val verticalLiftFactor = kotlin.math.cos(bankRadians).coerceAtLeast(MIN_BANK_LIFT_FACTOR)
        val liftDenominator = forwardAirspeed * forwardAirspeed * LIFT_COEFFICIENT *
            lowSpeedLiftFactor * verticalLiftFactor
        val requiredLiftRatio = if (liftDenominator > 1.0e-8) {
            (AERO_GRAVITY / liftDenominator).coerceIn(0.0, kotlin.math.sin(Math.toRadians(MAX_AOA_DEGREES)))
        } else 0.0
        val trimmedAoaDegrees = Math.toDegrees(kotlin.math.asin(requiredLiftRatio))
        val trimCorrection = trimmedAoaDegrees - WING_INCIDENCE_DEGREES
        val rawAoaDegrees = nosePitch - flightPathPitch + WING_INCIDENCE_DEGREES + trimCorrection
        val angleOfAttack = Math.toRadians(rawAoaDegrees.coerceIn(MIN_AOA_DEGREES, MAX_AOA_DEGREES))
        // За критическим углом атаки подъёмная сила постепенно падает — крыло не
        // продолжает бесконечно создавать максимальный подъём при задранном носе.
        val aoaExcess = ((abs(rawAoaDegrees) - AOA_STALL_ONSET_DEGREES) /
            AOA_STALL_FADE_DEGREES).coerceIn(0.0, AOA_STALL_MAX_LOSS)
        val aoaLiftFactor = 1.0 - aoaExcess
        val liftMagnitude = (forwardAirspeed * forwardAirspeed * LIFT_COEFFICIENT *
            kotlin.math.sin(angleOfAttack) * lowSpeedLiftFactor * aoaLiftFactor)
            .coerceIn(-MAX_LIFT_ACCELERATION, MAX_LIFT_ACCELERATION)
        // Базовый вектор подъёмной силы перпендикулярен продольной оси в вертикальной
        // плоскости. Затем он наклоняется вместе с крылом: крен превращает часть
        // подъёмной силы в боковое ускорение, поэтому вираж становится согласованным,
        // а не сводится к вращению носа вокруг вертикальной оси.
        val baseLiftDirection = Vec3(
            -direction.x * direction.y,
            1.0 - direction.y * direction.y,
            -direction.z * direction.y
        ).normalize()
        val liftDirection = baseLiftDirection.scale(kotlin.math.cos(bankRadians))
            .add(direction.cross(baseLiftDirection).scale(kotlin.math.sin(bankRadians)))
            .normalize()
        nextVelocity = nextVelocity.add(liftDirection.scale(liftMagnitude))

        // Небольшое дополнительное сопротивление при большом угле атаки имитирует
        // рост профильного сопротивления. Оно ограничено и не может вызвать резкий
        // обрыв скорости при кратковременном манёвре.
        val aoaDrag = (abs(rawAoaDegrees) / MAX_AOA_DEGREES.toDouble())
            .coerceIn(0.0, 1.5) * AOA_DRAG_COEFFICIENT
        // Паразитное сопротивление растёт с квадратом скорости, но имеет небольшой
        // предел: оно стабилизирует быстрый полёт, не превращая его в резкое торможение.
        val speedDrag = (airspeed * airspeed * SPEED_DRAG_COEFFICIENT)
            .coerceAtMost(MAX_SPEED_DRAG)
        // Паразитное сопротивление направлено против фактического вектора воздушной
        // скорости, а не против носа. Иначе при скольжении/отрицательной проекции
        // оно могло случайно добавлять энергию движению.
        val velocityDrag = if (airspeed > 1.0e-6) velocity.scale(speedDrag / airspeed) else Vec3.ZERO
        // Индуктивное сопротивление связано с фактически создаваемой подъёмной силой:
        // при большом крене/подъёме аппарат теряет немного скорости естественно,
        // вместо искусственного постоянного штрафа за любое руление.
        val inducedDrag = liftMagnitude * liftMagnitude * INDUCED_DRAG_COEFFICIENT
        nextVelocity = nextVelocity
            .subtract(direction.scale(aoaDrag * forwardAirspeed + inducedDrag * forwardAirspeed))
            .subtract(velocityDrag)

        // Мягкая игровая гравитация: на крейсерской скорости крыло её компенсирует,
        // а при потере скорости аппарат постепенно проседает вместо зависания.
        nextVelocity = nextVelocity.add(0.0, -AERO_GRAVITY, 0.0)
        deltaMovement = nextVelocity
        // При потере связи двигатель/управление больше не поддерживают аппарат: он постепенно снижается.
        if (signalLost) deltaMovement = deltaMovement.add(0.0, -LOST_SIGNAL_GRAVITY, 0.0)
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
        // Любое столкновение на любой скорости (блок, земля, существо, техника, другой аппарат) отнимает всё здоровье
        val other = findCollidingEntity()
        if (other != null || onGround() || horizontalCollision || verticalCollision) {
            if (other is WingDroneEntity) other.shotDown()
            shotDown()
        }
    }

    /**
     * Скорость поворота с учётом предела бокового ускорения (градусы за тик): не больше max_yaw_rate и не больше
     * max_lateral_acceleration / скорость. Ниже 0,2 блока в тик скорость считается равной 0,2, чтобы не делить на ноль.
     */
    private fun loadLimitedYawRate(speed: Double): Float {
        val lateral = WingDroneConfig.MAX_LATERAL_ACCELERATION.get()
        if (lateral <= 0.0) return MAX_YAW_RATE
        return minOf(MAX_YAW_RATE, Math.toDegrees(lateral / speed.coerceAtLeast(0.2)).toFloat())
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
            e.isAlive && !e.isSpectator && e !is WingDroneLauncherEntity &&
                (e is WingDroneEntity || e is LivingEntity || e.canBeCollidedWith())
        }.firstOrNull()
    }

    private enum class Link { OK, NO_MONITOR, OUT_OF_RANGE }

    /**
     * Состояние связи (только сервер). Связь есть, если подключённый игрок онлайн в том же измерении, держит в основной
     * руке свой монитор в режиме управления и находится в пределах [controlRange]. Не зависит от пакетов клавиш.
     */
    private fun checkLink(): Link {
        val player = EntityFindUtil.findPlayer(level(), controllerId) ?: return Link.NO_MONITOR
        val stack = player.mainHandItem
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return Link.NO_MONITOR
        val tag = stack.tag ?: return Link.NO_MONITOR
        val using = tag.getBoolean(WingDroneMonitorItem.USING) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
        if (!using) return Link.NO_MONITOR
        if (max(abs(player.x - x), abs(player.z - z)) > currentControlRange()) return Link.OUT_OF_RANGE
        return Link.OK
    }

    /** Дальность управления сейчас, исходя из настроек сервера. */
    private fun currentControlRange(): Double {
        val auto = controlRange((level() as? ServerLevel)?.server?.playerList?.viewDistance ?: 10)
        val cap = WingDroneConfig.MAX_CONTROL_RANGE.get()
        return if (cap > 0) minOf(auto, cap.toDouble()) else auto
    }

    /**
     * Обычный дрон замирает за дистанцией симуляции, а этот продолжает лететь: пока он в воздухе, чанк под ним
     * удерживается обрабатывающим сущности (как у летящей жемчужины Края). Видимость для оператора ограничена
     * дальностью трекинга сущностей сервера, поэтому предел управления ставится на неё, см. [controlRange].
     */
    private fun keepChunkTicking() {
        val serverLevel = level() as? ServerLevel ?: return
        if (WingDroneConfig.KEEP_CHUNK_LOADED.get()) {
            serverLevel.chunkSource.addRegionTicket(CHUNK_TICKET, chunkPosition(), 2, id)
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

    /** Крен следует за фактической угловой скоростью и затухает вместе с поворотом. */
    private fun updateBank() {
        // TURN_RATE синхронизируется сервером: оператор и наблюдатели видят одинаковый
        // крен, в том числе во время плавного торможения и перекладки руля.
        val turnFraction = (entityData.get(TURN_RATE) / loadLimitedYawRate(deltaMovement.length())).coerceIn(-1f, 1f)
        val targetBank = turnFraction * MAX_BANK_ANGLE
        bank = Mth.lerp(BANK_RESPONSE, bank, targetBank)
    }

    /**
     * Рули следуют за вводом оператора (клавиши синхронизируются в STEERING), поэтому работают и у наблюдателей.
     * Без управления (рельса, потеря связи) команды плавно возвращаются к нулю.
     */
    private fun updateControlSurfaces() {
        val keys = entityData.get(STEERING)
        val left = (keys and 0b1) != 0
        val right = (keys and 0b10) != 0
        val up = (keys and 0b100) != 0
        val down = (keys and 0b1000) != 0
        val targetYaw = if (left xor right) (if (left) 1f else -1f) else 0f
        val targetPitch = if (up xor down) (if (up) 1f else -1f) else 0f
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

    fun getBank(partialTick: Float): Float = Mth.lerp(partialTick, previousBank, bank)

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
        throttle = (powerPercent / 100.0).coerceIn(THROTTLE_MIN, 1.0)
        // Разбег заканчивается на скорости полёта при этой мощности: чем ниже мощность, тем он короче и медленнее
        runTicks = RUN_TICKS
        runAccel = WingDroneConfig.BASE_SPEED.get() * throttle / RUN_TICKS
        railReleaseSounded = false
        railStart = position()
        railYaw = yaw
        railElevation = elevation
        railTicks = 0
        yRot = yaw
        yRotO = yaw
        xRot = -elevation
        xRotO = -elevation
        desiredPitch = (-elevation).coerceIn(-28f, 28f)
        entityData.set(BODY_YAW, yaw)
        entityData.set(BODY_PITCH, -elevation)
        deltaMovement = Vec3.ZERO
        lastInputTime = level().gameTime
    }

    /** Другие сущности (игроки, мобы, другой аппарат) упираются в корпус, а не проходят сквозь него. */
    override fun canBeCollidedWith(): Boolean = !isRemoved

    /** Сам аппарат проходит сквозь пусковые (они стали твёрдыми для остальных), иначе он застревал бы на собственной установке при взлёте. */
    override fun canCollideWith(other: Entity): Boolean =
        other !is WingDroneLauncherEntity && super.canCollideWith(other)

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
        // Красные блоки редстоуна защищены только от взрыва этой сущности; общие настройки взрывов не меняются.
        val calculator = object : ExplosionDamageCalculator() {
            override fun shouldBlockExplode(
                explosion: Explosion,
                level: BlockGetter,
                pos: BlockPos,
                state: BlockState,
                power: Float
            ): Boolean {
                if (state.`is`(Blocks.REDSTONE_BLOCK)) return false
                return super.shouldBlockExplode(explosion, level, pos, state, power)
            }
        }
        level().playSound(null, x, y, z, ModSounds.WING_DRONE_EXPLOSION.get(), SoundSource.BLOCKS, 4f, 1f)
        val damage = WingDroneConfig.EXPLOSION_DAMAGE.get().toFloat()
        val radius = WingDroneConfig.EXPLOSION_RADIUS.get().toFloat()
        val blockInteraction = if (WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get()) {
            Explosion.BlockInteraction.DESTROY
        } else Explosion.BlockInteraction.KEEP
        val explosion = CustomExplosion(
            level(), this, null, calculator,
            damage, x, y, z, radius, blockInteraction
        )
        explosion.explode()
        ForgeEventFactory.onExplosionStart(level(), explosion)
        explosion.finalizeExplosion(false)

        val serverLevel = level() as? ServerLevel ?: return
        // Тряска экрана: те же значения, что у взрывов мода с таким радиусом (конструкторы CustomExplosion)
        val shakeRadius = radius.coerceAtMost(50f)
        ShakeClientMessage.sendToNearbyPlayers(
            serverLevel, x, y, z,
            (4 * shakeRadius).toDouble(), 20 + 0.2 * shakeRadius, 50 + 0.5 * shakeRadius
        )
        // Частицы взрыва без стандартных звуков мода: звук уже играет wing_drone_explosion
        ExplosionParticleMessage.sendToNearbyPlayers(
            serverLevel, ParticleTool.particleTypeForRadius(radius), position()
        )
    }

    /**
     * ПКМ монитором «Wing Drone» по самому аппарату подключает монитор к нему (иконка монитора меняется).
     * Отключить вручную нельзя. Чужой аппарат подключить нельзя.
     */
    override fun interact(player: net.minecraft.world.entity.player.Player, hand: net.minecraft.world.InteractionHand): net.minecraft.world.InteractionResult {
        val stack = player.getItemInHand(hand)
        if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return net.minecraft.world.InteractionResult.PASS
        if (level().isClientSide) return net.minecraft.world.InteractionResult.SUCCESS
        val tag = stack.getOrCreateTag()
        val linkedHere = tag.getBoolean(WingDroneMonitorItem.LINKED) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
        if (player.isShiftKeyDown) {
            // Монитор не отключается вручную: только при потере связи или уничтожении аппарата
            return net.minecraft.world.InteractionResult.PASS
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
     * Клиент: позиция из пакетов движения ставится сразу (как у базового Entity), а квантованный поворот из того же
     * пакета игнорируется: точный курс и тангаж приходят через BODY_YAW/BODY_PITCH и применяются в tick().
     */
    override fun lerpTo(x: Double, y: Double, z: Double, yRot: Float, xRot: Float, steps: Int, teleport: Boolean) {
        // Позиция применяется не здесь, а в tick() после super.tick(). Пакет приходит до тика, а движок в начале тика
        // выполняет setOldPosAndRot(): если поставить позицию сразу, xo станет равным x и рендер не интерполирует
        // между тиками, то есть аппарат движется рывками с частотой 20 Гц. Отложенная позиция даёт линейную
        // интерполяцию между предыдущим и новым положением (задержка один тик, без дополнительного сглаживания).
        pendingX = x
        pendingY = y
        pendingZ = z
        hasPendingPosition = true
        if (teleport) snapPendingPosition = true
    }

    private var pendingX = 0.0
    private var pendingY = 0.0
    private var pendingZ = 0.0
    private var hasPendingPosition = false
    private var snapPendingPosition = false

    /** Клиент: применяет позицию из последнего пакета движения, сохраняя предыдущую как базу интерполяции рендера. */
    private fun applyPendingPosition() {
        if (!hasPendingPosition) return
        hasPendingPosition = false
        val far = snapPendingPosition || distanceToSqr(pendingX, pendingY, pendingZ) > TELEPORT_SNAP_DISTANCE_SQR
        snapPendingPosition = false
        setPos(pendingX, pendingY, pendingZ)
        if (far) {
            // Телепорт или большой скачок: без пролёта через всё расстояние
            xo = pendingX; yo = pendingY; zo = pendingZ
            xOld = pendingX; yOld = pendingY; zOld = pendingZ
        }
    }

    override fun getAddEntityPacket(): Packet<ClientGamePacketListener> =
        NetworkHooks.getEntitySpawningPacket(this)

    companion object {
        /** Скачок позиции больше 16 блоков за пакет считается телепортом и не интерполируется. */
        private const val TELEPORT_SNAP_DISTANCE_SQR = 256.0

        /** Сколько тиков после потери связи показывается шум, прежде чем монитор отключится (3 с). */
        const val SIGNAL_LOST_SHUTDOWN_TICKS = 60

        // Скорость, взрыв, связь и дальность настраиваются в серверном конфиге, см. WingDroneConfig.

        /** Скорость изменения заданного тангажа при удержании клавиши. */
        private val PITCH_RATE: Float get() = WingDroneConfig.PITCH_RATE.get().toFloat()
        private val PITCH_RESPONSE: Float get() = WingDroneConfig.PITCH_RESPONSE.get().toFloat()
        /** Быстрый, но контролируемый разворот без скачка курса в один тик. */
        private val MAX_YAW_RATE: Float get() = WingDroneConfig.MAX_YAW_RATE.get().toFloat()
        /** Максимальное угловое ускорение рыскания (градусов/тик за тик). */
        private val YAW_RATE_ACCEL: Float get() = WingDroneConfig.YAW_RATE_ACCEL.get().toFloat()
        /** Более сильное, но всё ещё плавное торможение после отпускания руля. */
        private val YAW_RATE_BRAKE: Float get() = WingDroneConfig.YAW_RATE_BRAKE.get().toFloat()
        private const val MIN_TURN_AUTHORITY = 0.82
        private const val MAX_TURN_AUTHORITY = 1.12
        private val MAX_BANK_ANGLE: Float get() = WingDroneConfig.MAX_BANK_ANGLE.get().toFloat()
        /** Минимальная вертикальная доля подъёмной силы в очень крутом крене. */
        private const val MIN_BANK_LIFT_FACTOR = 0.35
        /** Ограниченное сопротивление при большом угле атаки, блоков/тик за тик. */
        private val AOA_DRAG_COEFFICIENT: Double get() = WingDroneConfig.AOA_DRAG_COEFFICIENT.get()
        private const val AOA_STALL_ONSET_DEGREES = 14.0
        private const val AOA_STALL_FADE_DEGREES = 14.0
        private const val AOA_STALL_MAX_LOSS = 0.65
        private val SPEED_DRAG_COEFFICIENT: Double get() = WingDroneConfig.SPEED_DRAG_COEFFICIENT.get()
        private val MAX_SPEED_DRAG: Double get() = WingDroneConfig.MAX_SPEED_DRAG.get()
        /** Базовое сохранение боковой/вертикальной инерции; адаптируется к воздушной скорости. */
        private val LATERAL_AIR_DAMPING: Double get() = WingDroneConfig.LATERAL_AIR_DAMPING.get()
        private val VERTICAL_AIR_DAMPING: Double get() = WingDroneConfig.VERTICAL_AIR_DAMPING.get()
        /** Скорость, относительно которой нормируется действие аэродинамических сил. */
        private const val AERO_REFERENCE_SPEED = 0.70
        /** Ниже этой скорости подъёмная сила постепенно ослабевает (срыв не мгновенный). */
        private val AERO_STALL_SPEED: Double get() = WingDroneConfig.AERO_STALL_SPEED.get()
        /** Небольшой угол установки крыла обеспечивает подъём в крейсерском режиме. */
        private val WING_INCIDENCE_DEGREES: Double get() = WingDroneConfig.WING_INCIDENCE_DEGREES.get()
        private const val MIN_AOA_DEGREES = -10.0
        private val MAX_AOA_DEGREES: Double get() = WingDroneConfig.MAX_AOA_DEGREES.get()
        /** Коэффициент подъёмной силы и её безопасный предел, блоков/тик². */
        private val LIFT_COEFFICIENT: Double get() = WingDroneConfig.LIFT_COEFFICIENT.get()
        private val MAX_LIFT_ACCELERATION: Double get() = WingDroneConfig.MAX_LIFT_ACCELERATION.get()
        /** Коэффициент индуктивного сопротивления от квадрата создаваемой подъёмной силы. */
        private val INDUCED_DRAG_COEFFICIENT: Double get() = WingDroneConfig.INDUCED_DRAG_COEFFICIENT.get()
        /** Мягкая игровая гравитация: крыло компенсирует её на рабочей скорости. */
        private val AERO_GRAVITY: Double get() = WingDroneConfig.AERO_GRAVITY.get()
        /** Мягкая коррекция продольной скорости без заметных толчков от двигателя. */
        private val FLIGHT_RESPONSE: Double get() = WingDroneConfig.FLIGHT_RESPONSE.get()
        private val MAX_SPEED_CHANGE_PER_TICK: Double get() = WingDroneConfig.MAX_SPEED_CHANGE_PER_TICK.get()
        private const val BANK_RESPONSE = 0.18f
        private const val PROPELLER_STEP = 120f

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
            0.5 * WingDroneConfig.BASE_SPEED.get() * (powerPercent / 100.0).coerceIn(THROTTLE_MIN, 1.0) * RUN_TICKS

        /** Длительность фазы взлёта и целевой тангаж набора высоты (минус = вверх). */
        private const val TAKEOFF_TICKS = 40
        private const val TAKEOFF_CLIMB_PITCH = -12f

        /** Сколько тиков после схода с рельсы столкновения не приводят к взрыву. */
        private const val COLLISION_GRACE_TICKS = 8

        /** Через сколько тиков без пакетов с монитора ввод считается отпущенным (клиент шлёт раз в 5 тиков). */
        private const val INPUT_TIMEOUT_TICKS = 20L

        /** Потеря связи: нос опускается на 2,2 градуса в тик до 70 градусов вниз, плюс небольшое ускорение вниз. */
        private val LOST_SIGNAL_PITCH_RATE: Float get() = WingDroneConfig.LOST_SIGNAL_PITCH_RATE.get().toFloat()
        private const val LOST_SIGNAL_MAX_PITCH = 70f
        private val LOST_SIGNAL_GRAVITY: Double get() = WingDroneConfig.LOST_SIGNAL_GRAVITY.get()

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

        /** Мощность двигателя для HUD, проценты 0..100. */
        @JvmField
        val ENGINE_POWER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Рычаг мощности: минимум 60% (порог взлёта с пусковой), изменение за тик при зажатой клавише (около 1,5 секунды от максимума до минимума). */
        private const val THROTTLE_MIN = 0.60
        private const val THROTTLE_STEP = 0.0125

        @JvmField
        val ENGINE_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        const val ENGINE_RUNNING = 0
        const val ENGINE_STALLED = 1
        const val ENGINE_RESTARTING = 2

        /** Остановки двигателя не раньше, чем через 5 секунд полёта. */
        private const val STALL_MIN_FLIGHT_TICKS = 100

        /** Фаза «заглох»: 25–40 тиков тишины, затем стартёр 50 тиков (звук запуска 3 секунды), затем двигатель схватывает. */
        private const val STALL_DEAD_MIN_TICKS = 25
        private const val STALL_DEAD_EXTRA_TICKS = 16
        private const val STALL_RESTART_TICKS = 50

        /** Во время остановки целевая скорость падает до этой доли, потом плавно возвращается. */
        private val STALL_SPEED_FACTOR: Double get() = WingDroneConfig.STALL_SPEED_FACTOR.get()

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
         * Максимальное удаление от оператора по горизонтали. Сервер перестаёт передавать клиенту сущность дальше
         * (view-distance - 1) чанков, тогда пропадает камера, поэтому предел ставится ровно на эту границу. Обычный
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
            ((viewDistanceChunks - 1) * 16.0 - 1.0).coerceAtLeast(48.0)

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
