package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.tools.VectorTool.calculateY
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import com.atsuishio.superbwarfare.client.WingDroneEngineSoundClient
import com.atsuishio.superbwarfare.client.WingDroneExhaustClient
import com.atsuishio.superbwarfare.entity.vehicle.base.GeoVehicleEntity
import net.minecraft.tags.FluidTags
import net.minecraft.world.item.ItemStack
import com.atsuishio.superbwarfare.client.WingDroneFlybyClient
import com.atsuishio.superbwarfare.client.WingDroneStallClient
import com.atsuishio.superbwarfare.config.server.WingDroneConfig
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.misc.WingDroneMonitorItem
import com.atsuishio.superbwarfare.tools.EntityFindUtil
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
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec2
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import com.atsuishio.superbwarfare.client.WingDroneCameraClient
import net.minecraft.nbt.Tag
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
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
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.SoundType
import net.minecraft.world.level.block.Block
import net.minecraft.tags.TagKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.core.registries.Registries
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.phys.Vec3
import software.bernie.geckolib.core.animation.AnimatableManager
import software.bernie.geckolib.core.animation.AnimationController
import software.bernie.geckolib.core.animation.RawAnimation
import java.util.Optional
import kotlin.math.abs
import kotlin.math.max

/**
 * Отдельная игровая сущность аппарата. Наследуется от [GeoVehicleEntity], как FPV [DroneEntity], но не от него самого:
 * механика FPV и его монитор остаются независимыми. Полёт ([travel]) свой; здоровье, урон, сохранение, синхронизация курса и звук
 * двигателя идут через базу.
 *
 * Фазы полёта (всё моделируется только на сервере, клиент получает позицию пакетами):
 *  1. Разбег: равноускоренное движение по линии направляющей за [RUN_TICKS] тиков до скорости полёта на выбранной мощности,
 *     без столкновений и без управления.
 *  2. Взлёт: после схода с рельсы аппарат уже на установившейся скорости A-10 при выбранной мощности.
 *  3. Обычный полёт с управлением с монитора.
 *
 * Полёт здесь аркадный и предназначен только для игрового мира Minecraft.
 */
class WingDroneEntity(type: EntityType<out WingDroneEntity>, level: Level) : GeoVehicleEntity(type, level) {
    private var propellerAngle = 0f
    private var previousPropellerAngle = 0f
    /** Крен для рендера: на сервере равен [roll], клиент плавно догоняет значение сервера. */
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

    /** Сглаженная мощность винта (клиент и сервер). */
    private var propellerPower = 1f
    private var propellerPowerInitialized = false

    /** Неровность работы двигателя 0..1 для дрожания модели: плавно следует за состоянием (запуск, остановка, повреждение). */
    private var engineRough = 0f

    /**
     * Громкость двигателя 0..1 (клиент и сервер считают одинаково из ENGINE_STATE и SIGNAL_STATE): падает при потере связи
     * и остановке двигателя, нарастает при запуске. По ней база решает, играть ли звук ([engineRunning]), и берёт громкость
     * ([getEngineSoundVolume]).
     */
    private var engineFade = 1f

    // Состояние модели полёта A-10 (VehicleEngineUtils.aircraftEngine), только сервер. Скорости внутри формул хранятся в
    // «единицах самолёта»; в мире аппарат движется на SPEED_SCALE от них (см. tickFlight).
    /** Тяга: -0,1..1 (предел 100%). Со старта продолжает положение рычага пусковой (0,4..1). */
    private var throttle = 1.0
    /** Энергия (топливо) уже выставлена: при запуске, из сохранения или первым тиком (только сервер). */
    private var energyInitialized = false
    /** Крен корпуса, градусы (плюс = правый крен), как VehicleEntity.roll у самолёта. */
    private var bodyRoll = 0f
    private var rollDelta = 0f
    /** Оси виртуального джойстика от мыши оператора, -1..1 (плюс: нос вниз / крен вправо). */
    private var stickPitch = 0f
    private var stickRoll = 0f
    private var liftBias = 0.0
    private var crashSpin = 0f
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
    /** Клиент: рули были повреждены в прошлом тике (для одноразового отклика в момент повреждения). */
    private var lastControlsDamaged = false
    private var controllerId: String = "none"
    private var lastInputTime = 0L

    // Клиент: состояние звука пролёта (см. WingDroneFlybyClient)
    @JvmField
    var flybyCooldown = 0

    @JvmField
    var lastPlayerDistance = -1.0

    // Связь с оператором (только сервер): сколько тиков подряд монитора нет, был ли он вообще, потеряна ли связь насовсем.
    private var noSignalTicks = 0
    private var everConnected = false

    /** Оператор хотя бы раз смотрел через камеру этого аппарата, и сколько тиков он уже вне режима монитора. */
    private var everViewed = false
    private var monitorOffTicks = 0
    private var signalLost = false

    /** Низкая мощность: сколько тиков подряд мощность ниже порога (сервер) и упал ли аппарат из-за неё (необратимо, как «подбит»). */
    private var lowPowerTicks = 0
    private var lowPowerFalling = false

    /** Сервер: сколько тиков ещё работает стартёр при перезапуске двигателя (0 = не запускается). */
    private var restartTicks = 0

    /** Сервер: после запуска мощность плавно растёт до [LOW_POWER_RESTART_THROTTLE]. */
    private var restartRamp = false

    /** Клиент и сервер: после запуска громкость цикла двигателя нарастает медленно, а не за 7 тиков. */
    private var slowFadeIn = false
    private var fadeLastState = 0

    /** Глубина аэродинамического срыва: 0 нет, 1 полный (только сервер, на HUD и звук пока не передаётся). */
    private var stallDepthValue = 0.0
    /** Модель aero_lift: текущий угол атаки, градусы (NaN = взять из положения носа), и идёт ли выход из срыва. */
    private var wingAoa = Double.NaN
    private var stallRecovery = false

    /** Сторона увода с повреждёнными рулями: 0 пока рули целы, потом 1 или -1 (случайно, один раз). */
    private var controlsDriftSign = 0f

    /** Начальный увод в момент повреждения рулей (доля полного крена, плавно затухает до постоянного увода). Только сервер. */
    private var controlsKick = 0f

    /** Оператор выключил авто-выравнивание клавишей (бит 128 ввода). По умолчанию выравнивание выключено. Не сохраняется. */
    private var autoLevelOff = true

    /** Автопилот включён (бит 256 ввода): держит высоту и курс, взятые в момент включения. Не сохраняется. */
    private var autopilotOn = false
    private var holdAltitude = 0.0
    private var holdYaw = 0f
    private var autopilotLastY = Double.NaN

    /** Глубина срыва для клиента (HUD, зуммер, тряска камеры), проценты 0..100. */
    fun getStallPercent(): Int = entityData.get(STALL_STATE)

    /** Приборы модели aero_lift для клиента: близость срыва, скорость срыва (м/с, 0 = нет данных) и перегрузка. */
    fun isStallNear(): Boolean = entityData.get(STALL_NEAR)
    fun getStallSpeed(): Double = entityData.get(STALL_SPEED_DMS) / 10.0
    fun getLoadFactor(): Double = entityData.get(LOAD_TENTHS) / 10.0
    private var signalLostTicks = 0

    // Взрыв уже произошёл: повторный и любой урон после него игнорируются. Здоровье хранит база (MaxHealth в wing_drone.json).
    private var detonated = false

    /** Истина, пока идёт свой полёт: только тогда принимается move(SELF), см. [move]. */
    private var flightMove = false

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
        super.defineSynchedData()
        entityData.define(FLIGHT_TICKS, 0)
        entityData.define(SIGNAL_STATE, 0)
        entityData.define(DAMAGE_STATE, 0)
        entityData.define(CONTROLS_DAMAGED, false)
        entityData.define(LOW_POWER_STATE, 0)
        entityData.define(CONTROL_RANGE, 0)
        entityData.define(MAX_ALTITUDE, 0)
        entityData.define(STEERING, 0)
        entityData.define(TURN_RATE, 0f)
        entityData.define(BANK, 0f)
        entityData.define(ENGINE_STATE, 0)
        entityData.define(ENGINE_POWER, 0)
        entityData.define(STALL_STATE, 0)
        entityData.define(STALL_NEAR, false)
        entityData.define(STALL_SPEED_DMS, 0)
        entityData.define(LOAD_TENTHS, 0)
        entityData.define(CAMERA_YAW, 0f)
        entityData.define(CAMERA_PITCH, 0f)
        entityData.define(LAUNCH_POS, Optional.empty())
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        // База сохраняет здоровье (Health), Override/SkinId, последнего атаковавшего и остальные свои данные, как у FPV
        super.addAdditionalSaveData(tag)
        tag.putInt("FlightTicks", flightTicks)
        // Ключ Power занят базой (float, звук двигателя), поэтому тяга хранится под своим именем
        tag.putDouble("WingThrottle", throttle)
        tag.putFloat("Roll", bodyRoll)
        tag.putFloat("DestroyRot", crashSpin)
        tag.putDouble("LiftOffset", liftBias)
        tag.putFloat("PropellerAngle", propellerAngle)
        tag.putString("Controller", controllerId)
        tag.putInt("NoSignalTicks", noSignalTicks)
        tag.putBoolean("EverConnected", everConnected)
        tag.putBoolean("EverViewed", everViewed)
        tag.putInt("MonitorOffTicks", monitorOffTicks)
        tag.putBoolean("SignalLost", signalLost)
        tag.putBoolean("LowPowerFall", lowPowerFalling)
        entityData.get(LAUNCH_POS).ifPresent {
            tag.putDouble("LaunchX", it.x.toDouble())
            tag.putDouble("LaunchY", it.y.toDouble())
            tag.putDouble("LaunchZ", it.z.toDouble())
        }
        tag.putInt("RailTicks", railTicks)
        tag.putInt("RunTicks", runTicks)
        tag.putDouble("RunAccel", runAccel)
        tag.putBoolean("RailReleaseSounded", railReleaseSounded)
        tag.putDouble("RailStartX", railStart.x)
        tag.putDouble("RailStartY", railStart.y)
        tag.putDouble("RailStartZ", railStart.z)
        tag.putFloat("RailYaw", railYaw)
        tag.putFloat("RailElevation", railElevation)
        if (!wingAoa.isNaN()) tag.putDouble("WingAoa", wingAoa)
        tag.putBoolean("StallRecovery", stallRecovery)
        tag.putFloat("ControlsDriftSign", controlsDriftSign)
        tag.putFloat("ControlsKick", controlsKick)
    }

    override fun readAdditionalSaveData(tag: CompoundTag) {
        super.readAdditionalSaveData(tag) // здоровье и прочее базовое
        if (tag.contains("FlightTicks")) flightTicks = tag.getInt("FlightTicks")
        if (tag.contains("WingThrottle")) {
            throttle = tag.getDouble("WingThrottle").coerceIn(-0.1, 3.0)
        } else if (tag.contains("Power", Tag.TAG_DOUBLE.toInt())) {
            // Сохранение до этапа 106: тяга лежала под ключом Power как double (база пишет туда float)
            throttle = tag.getDouble("Power").coerceIn(-0.1, 3.0)
        }
        // Энергию читает база (ключ Energy); если она там была, второй раз бак не наполняем
        if (tag.contains("Energy")) energyInitialized = true
        if (tag.contains("Roll")) bodyRoll = Mth.wrapDegrees(tag.getFloat("Roll"))
        if (tag.contains("DestroyRot")) crashSpin = tag.getFloat("DestroyRot").coerceAtLeast(0f)
        if (tag.contains("LiftOffset")) liftBias = tag.getDouble("LiftOffset")
        if (tag.contains("PropellerAngle")) propellerAngle = tag.getFloat("PropellerAngle")
        bank = bodyRoll
        if (tag.contains("Controller")) controllerId = tag.getString("Controller")
        noSignalTicks = tag.getInt("NoSignalTicks")
        everConnected = tag.getBoolean("EverConnected")
        everViewed = tag.getBoolean("EverViewed")
        monitorOffTicks = tag.getInt("MonitorOffTicks")
        signalLost = tag.getBoolean("SignalLost")
        lowPowerFalling = tag.getBoolean("LowPowerFall")
        if (tag.contains("LaunchX")) {
            entityData.set(
                LAUNCH_POS,
                Optional.of(BlockPos.containing(tag.getDouble("LaunchX"), tag.getDouble("LaunchY"), tag.getDouble("LaunchZ")))
            )
        }
        if (!tag.contains("Health") && tag.contains("DamageTaken")) {
            // Сохранение до этапа 105: там хранился полученный урон (Health читает база)
            health = getMaxHealth() - tag.getFloat("DamageTaken")
        }
        if (tag.contains("RailTicks")) railTicks = tag.getInt("RailTicks")
        if (tag.contains("RunTicks")) runTicks = tag.getInt("RunTicks").coerceAtLeast(1)
        if (tag.contains("RunAccel")) runAccel = tag.getDouble("RunAccel")
        if (tag.contains("RailReleaseSounded")) railReleaseSounded = tag.getBoolean("RailReleaseSounded")
        if (tag.contains("RailStartX")) {
            railStart = Vec3(tag.getDouble("RailStartX"), tag.getDouble("RailStartY"), tag.getDouble("RailStartZ"))
        }
        if (tag.contains("RailYaw")) railYaw = tag.getFloat("RailYaw")
        if (tag.contains("RailElevation")) railElevation = tag.getFloat("RailElevation")
        if (tag.contains("WingAoa")) wingAoa = tag.getDouble("WingAoa")
        stallRecovery = tag.getBoolean("StallRecovery")
        controlsDriftSign = tag.getFloat("ControlsDriftSign")
        controlsKick = tag.getFloat("ControlsKick")
        previousPropellerAngle = propellerAngle
        previousBank = bank
        lastInputTime = level().gameTime
        yRot = Mth.wrapDegrees(yRot)
        serverYaw = yRot
        serverPitch = xRot
        // Клиентские анимации (взлёт, падение) читают синхронизируемые поля, а не серверные счётчики
        entityData.set(FLIGHT_TICKS, flightTicks)
        if (signalLost) entityData.set(SIGNAL_STATE, -1)
    }

    /**
     * Как у FPV и A-10: свой код идёт после super.baseTick(). База вызывает из него travel(), считает синхронизацию клиента
     * и решает, играть ли звук двигателя, поэтому engineFade, рули и дым обновляются уже после её шага в этом же тике.
     */
    override fun baseTick() {
        super.baseTick()
        previousPropellerAngle = propellerAngle
        previousBank = bank
        previousYawSurface = yawSurface
        previousPitchSurface = pitchSurface
        previousGimbalYaw = gimbalYaw
        previousGimbalPitch = gimbalPitch
        // Мощность винта плавно следует за состоянием двигателя: при остановке винт затухает, при запуске раскручивается
        val enginePower = when (entityData.get(ENGINE_STATE)) {
            // Заглох: винт выбегает по инерции (propellerPower плавно идёт к нулю) и останавливается
            ENGINE_STALLED -> 0f
            ENGINE_RESTARTING -> 0.4f
            // Работающий двигатель: чем меньше мощность (рычаг), тем медленнее винт; на рельсе та же шкала, что на пусковой.
            // Пустой бак: винт еле крутится и подёргивается (двигатель кашляет перед остановкой)
            else -> {
                val base = WingDroneLauncherEntity.propellerSpeedFactor(entityData.get(ENGINE_POWER))
                if (isTankEmpty()) base * NO_FUEL_PROP_FACTOR * (0.7f + 0.3f * Mth.sin(tickCount * 0.8f)) else base
            }
        }
        if (!propellerPowerInitialized) {
            // Первый тик: берём целевую мощность сразу (раньше стартовало с 1 и сбрасывалось к целевой, скорость винта прыгала при отрыве от рельсы)
            propellerPower = enginePower
            propellerPowerInitialized = true
        } else {
            propellerPower += (enginePower - propellerPower) * 0.15f
        }
        val roughTarget = when {
            isCrashing() || entityData.get(ENGINE_STATE) == ENGINE_STALLED -> 1f
            entityData.get(ENGINE_STATE) == ENGINE_RESTARTING -> 0.9f
            isTankEmpty() -> 0.6f
            isEngineDamaged() -> 0.7f
            else -> 0f
        }
        engineRough += (roughTarget - engineRough) * 0.1f
        propellerAngle = (propellerAngle + PROPELLER_STEP * propellerPower) % 360f

        // Физика идёт на сервере в travel() (его вызывает super.baseTick()).
        // Клиент: позицию и углы сглаживает база (handleClientSync) внутри super.baseTick().
        if (isRemoved) return
        updateEngineFade()
        updateBank()
        updateControlSurfaces()
        if (level().isClientSide) {
            WingDroneFlybyClient.tick(this)
            val engineState = entityData.get(ENGINE_STATE)
            if (engineState != lastEngineState) {
                WingDroneStallClient.onStateChange(this, lastEngineState, engineState)
                lastEngineState = engineState
            }
            // Повреждённые рули: в момент повреждения хруст и всплеск искр, дальше редкие искры по аппарату
            val controlsDamaged = areControlsDamaged()
            if (controlsDamaged != lastControlsDamaged) {
                lastControlsDamaged = controlsDamaged
                if (controlsDamaged) onControlsDamagedClient()
            }
            if (controlsDamaged && !isCrashing()) spawnControlSparks()
            // Повреждённый двигатель: те же дым и огонь, что при падении, но из двигателя (обычный выхлоп не нужен)
            when {
                isCrashing() -> spawnCrashSmoke(position())
                isEngineDamaged() -> spawnCrashSmoke(getExhaustMuzzle())
                else -> spawnExhaustSmoke(engineState)
            }
        }
    }

    /**
     * Вызывается из baseTick базы. Вместо двигателей техники мода здесь свой полёт: только на сервере,
     * клиент не симулирует, иначе он расходится с сервером.
     */
    override fun travel() {
        if (level().isClientSide || isRemoved) return
        flightMove = true
        try {
            if (railTicks < runTicks) tickRail() else tickFlight()
        } finally {
            flightMove = false
        }
        if (isRemoved) return
        // Точный курс и тангаж для клиентов: пакет движения квантует углы до 360/256 = 1,4 градуса, из-за чего бортовая камера и
        // модель вращались бы ступеньками. Базовые serverYaw/serverPitch синхронизируются точно, а клиент сглаживает их сам
        // (VehicleEntity.handleClientSync, как у FPV).
        serverYaw = yRot
        serverPitch = xRot
        updateEnginePitchPower()
    }

    /**
     * База после travel() сама добавляет гравитацию (в wing_drone.json она 0) и вызывает move(SELF): этот второй вызов
     * отбрасывается. collisionCoolDown отключает урон и отскок базы при ударе: столкновение обрабатывает tickFlight.
     */
    override fun move(movementType: MoverType, movement: Vec3) {
        if (movementType == MoverType.SELF && !flightMove) return
        collisionCoolDown = 2
        super.move(movementType, movement)
    }

    // Поведение базы, которое этому аппарату не нужно
    override fun causeFallDamage(l: Float, d: Float, source: DamageSource): Boolean = false
    override fun shouldSendHitSounds(): Boolean = false
    override fun canCrushEntities(): Boolean = false
    override fun collideBlocks() {}

    /**
     * База (VehicleMotionUtils.supportEntities) выталкивает через setPos любую сущность, чьи коробки пересекаются с OBB аппарата,
     * а если сущность оказалась сверху, ещё и поднимает её. Рядом стоящие пусковые попадали под это при взлёте: их сдвигало
     * вбок, а иногда подбрасывало на блок вверх. Пусковые на время вызова становятся noPhysics: база такие сущности пропускает.
     * Игроки и мобы выталкиваются как раньше.
     */
    override fun supportEntities() {
        val nearby = level().getEntitiesOfClass(WingDroneLauncherEntity::class.java, boundingBox.inflate(8.0))
        if (nearby.isEmpty()) {
            super.supportEntities()
            return
        }
        val saved = nearby.map { it.noPhysics }
        nearby.forEach { it.noPhysics = true }
        try {
            super.supportEntities()
        } finally {
            nearby.forEachIndexed { i, l -> l.noPhysics = saved[i] }
        }
    }
    override fun preventStacking() {}
    override fun moveOnDragonTeeth() {}
    override fun maxRepairCoolDown(): Int = -1 // без самолечения, как у FPV
    override fun generateWreckageLoot() {}
    override fun getPickResult(): ItemStack? = null

    // Звук двигателя: ближний цикл играет сама база (VehicleSoundInstance.EngineSound), пока engineRunning() истинно.
    // Дальний цикл остаётся своим (WingDroneFlightSoundInstance): у базы одного звука на технику.
    override fun getEngineSound(): SoundEvent? = ModSounds.WING_DRONE_ENGINE_LOOP.get()

    /** Двигатель «работает» (для базы), пока звук не затих полностью: плавное затухание при остановке и потере связи. */
    override fun engineRunning(): Boolean = !isRemoved && engineFade > ENGINE_FADE_MIN

    /**
     * Громкость ближнего цикла (только клиент). База умножает её на свой разгон 0..3 (VehicleSoundInstance.tick), поэтому
     * значение делится на 3: в установившемся режиме получается ровно [WingDroneEngineSoundClient.nearVolume].
     */
    override fun getEngineSoundVolume(): Float =
        if (level().isClientSide) WingDroneEngineSoundClient.nearVolume(this) / 3f else 0f

    /**
     * Направление камеры оператора [yaw, pitch] с учётом мыши (клиент). Курс и тангаж корпуса интерполируются по partialTicks,
     * крен на картинку не влияет (подвес стабилизирован).
     */
    @OnlyIn(Dist.CLIENT)
    private fun cameraView(partialTicks: Float): FloatArray =
        WingDroneCameraClient.composeView(Mth.rotLerp(partialTicks, yRotO, yRot), Mth.lerp(partialTicks, xRotO, xRot))

    /**
     * Камера оператора, как у FPV (DroneEntity.getCameraRotation): CameraMixin вызывает её, когда в руке включённый
     * подключённый монитор. Первое лицо и заднее третье смотрят по взгляду подвеса, переднее третье смотрит назад на модель.
     * Движение мыши в углы камеры переводит WingDroneCameraClient.applyMouse (его зовёт миксин перед этим вызовом).
     */
    @OnlyIn(Dist.CLIENT)
    override fun getCameraRotation(partialTicks: Float, player: Player, zoom: Boolean, isFirstPerson: Boolean): Vec2? {
        val view = cameraView(partialTicks)
        // Тряска камеры при срыве потока: размах растёт с глубиной срыва (до 1.2 градуса по курсу и 2 по тангажу)
        val stall = entityData.get(STALL_STATE) / 100f
        if (stall > 0f) {
            val t = tickCount + partialTicks
            view[0] += stall * 1.2f * Mth.sin(t * 2.7f)
            view[1] += stall * 2.0f * Mth.sin(t * 3.1f + 1.0f)
        }
        return if (Minecraft.getInstance().options.cameraType == CameraType.THIRD_PERSON_FRONT) {
            Vec2(view[0] + 180f, -view[1])
        } else {
            Vec2(view[0], view[1])
        }
    }

    /**
     * Положение камеры оператора (клиент): от первого лица в объективе подвеса под носом модели, от третьего за самолётом
     * или перед ним. Позиция интерполируется по partialTicks (сущность двигается раз в тик) и сглаживается только для
     * картинки оператора: физика и хитбокс не меняются. Повторный вызов в том же кадре безопасен: сглаживание отдаёт уже посчитанную позицию.
     */
    @OnlyIn(Dist.CLIENT)
    override fun getCameraPosition(partialTicks: Float, player: Player, zoom: Boolean, isFirstPerson: Boolean): Vec3? {
        var cx = x
        var cy = y
        var cz = z
        val dx = cx - xo
        val dy = cy - yo
        val dz = cz - zo
        // Телепорт или первый кадр после появления: старая позиция недостоверна, не интерполируем
        if (dx * dx + dy * dy + dz * dz < 64.0) {
            cx = Mth.lerp(partialTicks.toDouble(), xo, cx)
            cy = Mth.lerp(partialTicks.toDouble(), yo, cy)
            cz = Mth.lerp(partialTicks.toDouble(), zo, cz)
        }
        val launch = WingDroneCameraClient.launchOffset(
            entityData.get(FLIGHT_TICKS), partialTicks,
            Mth.rotLerp(partialTicks, yRotO, yRot), Mth.lerp(partialTicks, xRotO, xRot)
        )
        val smoothed = WingDroneCameraClient.smoothCameraPosition(this, Vec3(cx, cy, cz)).add(launch)
        val view = cameraView(partialTicks)
        val forward = Vec3.directionFromRotation(view[1], view[0])
        return when (Minecraft.getInstance().options.cameraType) {
            // Бортовая камера стоит в объективе подвеса под носом модели и поворачивается вместе с ним
            CameraType.FIRST_PERSON -> WingDroneCameraClient.onboardCameraPosition(
                smoothed.x, smoothed.y, smoothed.z,
                Mth.rotLerp(partialTicks, yRotO, yRot), Mth.lerp(partialTicks, xRotO, xRot),
                getBank(partialTicks), view[0], view[1]
            )
            // Передний внешний ракурс: камера перед носом и смотрит назад на модель
            // Дистанция меняется Alt + колесо (WingDroneCameraClient.thirdPersonDistance), камера не заходит в блоки (clipCamera)
            CameraType.THIRD_PERSON_FRONT -> {
                val d = WingDroneCameraClient.thirdPersonDistance()
                // Центр модели лежит на линии взгляда камеры (без сглаживания и без смещения вверх): аппарат всегда на прицеле
                val c = Vec3(cx, cy + WingDroneCameraClient.MODEL_CENTER_Y, cz).add(launch)
                WingDroneCameraClient.clipCamera(c, Vec3(c.x + forward.x * d, c.y + forward.y * d, c.z + forward.z * d))
            }
            // Задний внешний ракурс: камера позади самолёта, модель остаётся видимой
            else -> {
                val d = WingDroneCameraClient.thirdPersonDistance()
                val c = Vec3(cx, cy + WingDroneCameraClient.MODEL_CENTER_Y, cz).add(launch)
                WingDroneCameraClient.clipCamera(c, Vec3(c.x - forward.x * d, c.y - forward.y * d, c.z - forward.z * d))
            }
        }
    }

    /** Громкость двигателя 0..1: 1 работает, 0 заглох или связи нет (клиент и сервер). */
    fun getEngineFade(): Float = engineFade

    private fun updateEngineFade() {
        val state = entityData.get(ENGINE_STATE)
        if (fadeLastState == ENGINE_RESTARTING && state == ENGINE_RUNNING) slowFadeIn = true
        fadeLastState = state
        engineFade = when {
            // Без связи двигатель глохнет за секунду
            isCrashing() -> max(0f, engineFade - ENGINE_FADE_CRASH_STEP)
            // Случайная остановка: цикл быстро затихает и снова нарастает, когда двигатель схватил
            entityData.get(ENGINE_STATE) != ENGINE_RUNNING -> max(0f, engineFade - ENGINE_FADE_STALL_STEP)
            // Пустой бак, двигатель ещё кашляет: звук тихий, пока не заглохнет совсем
            isTankEmpty() -> engineFade + (NO_FUEL_ENGINE_FADE - engineFade) * 0.2f
            else -> min(1f, engineFade + if (slowFadeIn) ENGINE_FADE_RESTART_RISE_STEP else ENGINE_FADE_RISE_STEP)
        }
        if (engineFade >= 1f) slowFadeIn = false
    }

    /**
     * Сервер: высота тона звука двигателя. База берёт тон из своего power (VehicleSoundInstance.EngineSound.getPitch):
     * 0,6 + 0,4*power до 1, дальше равен power. Тут power ведёт себя как «обороты»: на ходу тон растёт со скоростью
     * (0,8..1,15, как у прежнего собственного звука), при остановке двигателя уходит вниз, при перезапуске поднимается.
     * Сам по себе power ничего другого у аппарата не делает: полёт использует throttle.
     */
    private fun updateEnginePitchPower() {
        val speedPitch = Mth.clamp(0.82f + deltaMovement.length().toFloat() * 0.28f, 0.8f, 1.15f)
        val running = if (speedPitch <= 1f) (speedPitch - 0.6f) / 0.4f else speedPitch
        val target = when (entityData.get(ENGINE_STATE)) {
            ENGINE_STALLED -> 0f
            ENGINE_RESTARTING -> 0.5f
            else -> if (isTankEmpty()) 0.2f else running
        }
        power += (target - power) * 0.2f
    }

    /** Есть ли в коробке аппарата жидкость. Флаги isInWater/isInLava база обновляет не каждый тик, поэтому проверка своя. */
    private fun touchesFluid(): Boolean {
        val box = boundingBox.deflate(0.001)
        val pos = BlockPos.MutableBlockPos()
        for (bx in Mth.floor(box.minX) until Mth.ceil(box.maxX)) {
            for (by in Mth.floor(box.minY) until Mth.ceil(box.maxY)) {
                for (bz in Mth.floor(box.minZ) until Mth.ceil(box.maxZ)) {
                    pos.set(bx, by, bz)
                    val fluid = level().getFluidState(pos)
                    if ((fluid.`is`(FluidTags.WATER) || fluid.`is`(FluidTags.LAVA)) &&
                        by + fluid.getHeight(level(), pos) >= box.minY
                    ) return true
                }
            }
        }
        return false
    }

    /**
     * Вектор «вверх» корпуса с учётом курса, тангажа и крена: та же матрица, что у самолётов мода
     * (поворот Y на -yRot, затем X на xRot, затем Z на roll), нужен для подъёмной силы.
     */
    private fun upVector(): Vec3 {
        val y = yRot * Mth.DEG_TO_RAD
        val p = xRot * Mth.DEG_TO_RAD
        val r = bodyRoll * Mth.DEG_TO_RAD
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

    /** Дымный след с огнём (только клиент): у падающего аппарата и из повреждённого двигателя. */
    /** Клиент: момент повреждения рулей. Металлический хруст рядом с аппаратом и всплеск искр. */
    private fun onControlsDamagedClient() {
        val random = level().random
        level().playLocalSound(x, y, z, SoundEvents.SHIELD_BREAK, SoundSource.NEUTRAL, 1.2f, 0.7f, false)
        repeat(14) {
            level().addParticle(
                ParticleTypes.ELECTRIC_SPARK,
                x + (random.nextDouble() - 0.5) * 1.2, y + (random.nextDouble() - 0.5) * 0.3, z + (random.nextDouble() - 0.5) * 1.2,
                (random.nextDouble() - 0.5) * 0.2, random.nextDouble() * 0.15, (random.nextDouble() - 0.5) * 0.2
            )
        }
    }

    /** Клиент: редкие искры из мест крыльев при повреждённых рулях (на кадрах не чаще раза в 8 тиков, чтобы не засорять экран). */
    private fun spawnControlSparks() {
        if (tickCount % 8 != 0) return
        val random = level().random
        val side = if (random.nextBoolean()) 1.0 else -1.0
        val yaw = Math.toRadians(yRot.toDouble())
        // Вправо относительно носа (горизонтально): для yRot = 0 нос смотрит на +Z, право на -X
        val wingX = -cos(yaw) * 0.7 * side
        val wingZ = -sin(yaw) * 0.7 * side
        level().addParticle(
            ParticleTypes.ELECTRIC_SPARK,
            x + wingX, y + 0.05, z + wingZ,
            (random.nextDouble() - 0.5) * 0.1, 0.03, (random.nextDouble() - 0.5) * 0.1
        )
    }

    private fun spawnCrashSmoke(at: Vec3) {
        if (tickCount % 2 != 0) return
        val random = level().random
        level().addParticle(
            ParticleTypes.LARGE_SMOKE,
            at.x + (random.nextDouble() - 0.5) * 0.3, at.y + 0.1, at.z + (random.nextDouble() - 0.5) * 0.3,
            0.0, 0.02, 0.0
        )
        if (tickCount % 6 == 0) {
            level().addParticle(ParticleTypes.FLAME, at.x, at.y, at.z, 0.0, 0.0, 0.0)
        }
    }

    /**
     * Разгон по направляющей и прямолинейный разбег: равноускоренно вдоль оси рельсы, без столкновений и без управления.
     * Аппарат не взлетает сразу: сначала он разгоняется и идёт строго по линии направляющей (нос не поднимается, скорость
     * растёт с нуля), и только когда скорость дошла до скорости полёта на выбранной мощности, управление переходит
     * к обычному полёту и начинается набор высоты. Чем ниже мощность, тем медленнее и короче разбег.
     */
    private fun tickRail() {
        keepChunkTicking()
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
        bodyRoll = 0f
        entityData.set(TURN_RATE, 0f)
        yRot = railYaw
        xRot = -railElevation
        // Звук схода играет в момент, когда аппарат проехал рельсу целиком
        if (!railReleaseSounded && distance >= RAIL_LENGTH) {
            railReleaseSounded = true
            // Звук схода с рельсы (WING_DRONE_LAUNCHER_RELEASE) убран вместе со звуком старта
        }
        if (railTicks >= runTicks) {
            // Конец разбега: дальше обычный полёт, скорость плавно нарастает с текущей (она равна целевой скорости на этой мощности).
            flightTicks = 0
            lastInputTime = level().gameTime
        }
    }

    /**
     * Топливо = энергия техники мода, как у A-10 (VehicleEngineUtils.aircraftEngine): MaxEnergy берётся из wing_drone.json,
     * за тик списывается (EnergyCostRate * |тяга|) через consumeEnergy. Когда энергии не хватает на тик, срабатывает та же
     * ветка, что у A-10: рычаг не работает, тяга затухает (power *= 0.996), горизонтальная скорость *= 0.998 (см. tickFlight).
     * Двигатель при этом переходит в ENGINE_STALLED: HUD, звук остановки, затухание цикла и дым уже реагируют на это состояние.
     * MaxEnergy = 0 в json отключает топливо. Возвращает true, если энергии нет.
     */
    private fun burnFuel(): Boolean {
        // Двигатель заглох из-за низкой мощности (updateLowPower): ведёт себя как без топлива, но бак не трогаем.
        // Аппарат не «подбит»: управление остаётся, тяги нет, он плавно снижается и планирует (easy: нос вниз и снижение, aero: планирование).
        if (lowPowerFalling) {
            noFuelTicks = NO_FUEL_STALL_TICKS
            noFuelStalledTicks = min(noFuelStalledTicks + 1, NO_FUEL_STALLED_MAX_TICKS)
            val held = if (restartTicks > 0) ENGINE_RESTARTING else ENGINE_STALLED
            if (entityData.get(ENGINE_STATE) != held) entityData.set(ENGINE_STATE, held)
            return true
        }
        if (!hasEnergyStorage()) return false
        if (!energyInitialized) {
            // Аппарат, который не прошёл prepareForLaunch и не нёс сохранённой энергии (старое сохранение, команда summon): полный бак
            energyInitialized = true
            energy = maxEnergy
        }
        val cost = (WingDroneConfig.ENERGY_COST_RATE.get() * abs(throttle) *
                (if (WingDroneConfig.EASY_FLIGHT.get()) EASY_FUEL_FACTOR else 1.0)).toInt()
        val empty = energy <= cost || energy <= 0
        if (!empty) consumeEnergy(cost)
        // Пустой бак: первые NO_FUEL_STALL_TICKS двигатель ещё «кашляет» (рычаг до 10%, винт еле крутится, звук тихий и низкий),
        // потом глохнет совсем: звук остановки, винт встаёт, тяги нет. С энергией счётчик быстро обнуляется.
        noFuelTicks = if (empty) min(noFuelTicks + 1, NO_FUEL_STALL_TICKS) else max(noFuelTicks - 2, 0)
        // Сколько тиков двигатель уже заглох без топлива: от этого растёт снижение и нос уходит вниз (см. tickEasy)
        noFuelStalledTicks = if (empty && noFuelTicks >= NO_FUEL_STALL_TICKS) min(noFuelStalledTicks + 1, NO_FUEL_STALLED_MAX_TICKS) else 0
        val state = if (empty && noFuelTicks >= NO_FUEL_STALL_TICKS) ENGINE_STALLED else ENGINE_RUNNING
        if (entityData.get(ENGINE_STATE) != state) entityData.set(ENGINE_STATE, state)
        return empty
    }

    /** Сервер: сколько тиков подряд бак пуст (до [NO_FUEL_STALL_TICKS]). */
    private var noFuelTicks = 0

    /** Сервер: сколько тиков двигатель стоит заглохший без топлива (0, пока есть топливо или двигатель ещё кашляет). */
    private var noFuelStalledTicks = 0

    /** Бак пуст (клиент и сервер): топливо включено в json, а энергии нет. */
    fun isTankEmpty(): Boolean = hasEnergyStorage() && energy <= 0

    /** Работает ли рычаг мощности: с топливом всегда, без топлива только пока двигатель ещё не заглох. */
    private fun leverUsable(fuelEmpty: Boolean): Boolean = !fuelEmpty || noFuelTicks < NO_FUEL_STALL_TICKS

    /**
     * Пустой бак: мощность не поднимается выше [NO_FUEL_MAX_POWER] (10%), лишнее быстро убирается; когда двигатель заглох,
     * тяга сходит на нет. Вызывается после обработки рычага.
     */
    private fun applyNoFuelThrottle() {
        if (noFuelTicks >= NO_FUEL_STALL_TICKS) {
            // Двигатель заглох: мощность сбрасывается в ноль, даже если оператор в мониторе держит рычаг.
            // Быстрый спад, а у самого нуля - жёсткий сброс, чтобы мощность не «висела» на 1-2%.
            throttle *= NO_FUEL_STALL_DECAY
            if (throttle < NO_FUEL_ZERO_SNAP) throttle = 0.0
        } else if (throttle > NO_FUEL_MAX_POWER) {
            throttle = if (throttle - NO_FUEL_MAX_POWER <= 0.05) NO_FUEL_MAX_POWER else throttle - 0.04
        }
    }

    /** Остаток энергии в процентах для HUD (клиент и сервер); -1, если у аппарата нет энергии в json (топливо отключено). */
    fun getEnergyPercent(): Int =
        if (!hasEnergyStorage()) -1 else (energy.toLong() * 100L / maxEnergy.toLong()).toInt().coerceIn(0, 100)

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
        // Перезапуск двигателя после остановки из-за низкой мощности: рычаг мощности вверх (при наличии топлива и связи)
        // Сначала работает стартёр (ENGINE_RESTARTING: звук запуска, тяги ещё нет), потом двигатель схватывает и мощность плавно растёт.
        val canRestart = !signalLost && (!hasEnergyStorage() || energy > 0)
        if (lowPowerFalling && restartTicks == 0 && upInputDown && canRestart) {
            restartTicks = RESTART_STARTER_TICKS
            entityData.set(ENGINE_STATE, ENGINE_RESTARTING)
        }
        if (restartTicks > 0) {
            if (!canRestart) {
                restartTicks = 0
            } else if (--restartTicks == 0) {
                lowPowerFalling = false
                lowPowerTicks = 0
                noFuelTicks = 0
                noFuelStalledTicks = 0
                throttle = max(throttle, 0.0)
                restartRamp = true
                entityData.set(ENGINE_STATE, ENGINE_RUNNING)
            }
        }
        val fuelEmpty = burnFuel()
        // После запуска мощность сама плавно растёт до рабочей (не прыжком), рычаг оператора добавляется сверху
        if (restartRamp) {
            if (!fuelEmpty && !lowPowerFalling && throttle < LOW_POWER_RESTART_THROTTLE) {
                throttle = min(throttle + RESTART_RAMP_STEP, LOW_POWER_RESTART_THROTTLE)
            } else restartRamp = false
        }
        updateLowPower(fuelEmpty)
        val damageState = updateDamageState()
        val shotUp = damageState >= 2

        // Нет свежих команд с монитора (вышел, умер, сменил слот): сбрасываем ввод, чтобы он не залипал.
        if ((hasKeyInput() || stickPitch != 0f || stickRoll != 0f || mouseX != 0f || mouseY != 0f) &&
            level().gameTime - lastInputTime > INPUT_TIMEOUT_TICKS
        ) {
            processInput(0)
            stickPitch = 0f
            stickRoll = 0f
            mouseX = 0f
            mouseY = 0f
        }
        if (signalLost || shotUp) {
            processInput(0)
            stickPitch = 0f
            stickRoll = 0f
            mouseX = 0f
            mouseY = 0f
        }
        // Клавиши оператора лежат в базовых полях VehicleEntity (processInput): A/D - крен, W/S - тангаж, Space/Ctrl - мощность.
        val rollLeft = leftInputDown
        val rollRight = rightInputDown
        val pitchUpKey = forwardInputDown
        val pitchDownKey = backInputDown
        val powerUpKey = upInputDown
        val powerDownKey = downInputDown

        val scale = SPEED_SCALE
        var vel = deltaMovement.scale(1.0 / scale)
        // Без связи и подбитый аппарат: баллистическое падение при любой модели полёта
        if (signalLost || shotUp) {
            entityData.set(STALL_SPEED_DMS, 0)
            entityData.set(STALL_NEAR, false)
            applyFlightStep(tickCrash(vel))
            return
        }

        // Упрощённое управление.
        if (!signalLost && !shotUp && WingDroneConfig.EASY_FLIGHT.get()) {
            applyFlightStep(tickEasy(vel, fuelEmpty, damageState))
            return
        }
        // Аэродинамика от угла атаки. Без связи и у подбитого аппарата остаётся прежняя ветка падения ниже.
        if (!signalLost && !shotUp && WingDroneConfig.AERO_LIFT.get()) {
            applyFlightStep(tickAero(vel, fuelEmpty, damageState))
            return
        }
        // Прежняя модель и падение: приборов перегрузки и скорости срыва нет
        entityData.set(STALL_SPEED_DMS, 0)
        entityData.set(STALL_NEAR, false)
        val speedSqr = vel.lengthSqr()
        val speed = sqrt(speedSqr)
        val view0 = getForwardVector()
        val dotView = vel.dot(view0)
        val normalizedDot = if (speed > 1.0e-6) dotView / speed else 0.0
        // Индуктивное сопротивление в вираже: перегрузка n = 1/cos(крен), сопротивление от подъёмной силы растёт как n^2,
        // поэтому в крутом вираже аппарат теряет скорость. Без управления (потеря связи, подбит) не действует.
        val inducedDrag = if (signalLost || shotUp) 0.0 else {
            val k = WingDroneConfig.INDUCED_DRAG.get()
            if (k <= 0.0) 0.0 else {
                val absRoll = abs(bodyRoll)
                val effBank = (if (absRoll <= 90f) absRoll else 180f - absRoll).coerceAtMost(INDUCED_DRAG_MAX_BANK)
                val n = 1.0 / cos(Math.toRadians(effBank.toDouble()))
                k * (n * n - 1.0)
            }
        }
        val dragFull = (0.96 - 0.0017 * RESISTANCE * speedSqr - 0.00001 * (1.0 - abs(normalizedDot)) - inducedDrag).coerceIn(0.01, 0.99)
        // Планирование без тяги: чем ближе рычаг к нулю, тем сильнее режим планера (1.0 на нулевой тяге, плавно до 0 на GLIDE_FULL_THROTTLE).
        // Потери скорости за тик уменьшаются (но не ниже GLIDE_LOSS_MIN: так аппарат никогда не набирает энергию из ничего),
        // подъёмная сила растёт (см. glideLift ниже). Итог: качество планирования около 7:1 вместо 1:1 (реальное малое крыло: 8-10:1).
        val unpowered = if (signalLost || shotUp || !WingDroneConfig.GLIDE_ASSIST.get()) 0.0
        else (1.0 - throttle / GLIDE_FULL_THROTTLE).coerceIn(0.0, 1.0)
        val drag = if (unpowered > 0.0) {
            val loss = 1.0 - dragFull
            val relieved = max(loss * GLIDE_DRAG_K, GLIDE_LOSS_MIN)
            if (relieved < loss) 1.0 - (loss + (relieved - loss) * unpowered) else dragFull
        } else dragFull
        vel = vel.add(view0.scale((if (dotView > 0) 0.04 else -0.04) * dotView))
        vel = vel.scale(drag)

        val powerAdd = POWER_INCREMENT
        val powerReduce = POWER_DECREMENT
        // Без топлива рычаг мощности не работает (как у A-10 без энергии)
        if (powerUpKey && leverUsable(fuelEmpty)) throttle = (throttle + 0.006 * powerAdd).coerceIn(-0.1, MAX_POWER)
        if (powerDownKey && leverUsable(fuelEmpty)) throttle = max(throttle - 0.006 * powerReduce, 0.025)
        // Мышь и клавиши складываются в общий джойстик: S/W и мышь вверх/вниз - тангаж, A/D и мышь влево/вправо - крен.
        val ap = autopilotCommand()
        val pitchIn = ap?.let { -it[0] } ?: ((if (pitchDownKey) 1f else 0f) - (if (pitchUpKey) 1f else 0f) + stickPitch).coerceIn(-1f, 1f)
        val rollIn = ap?.get(1) ?: ((if (rollRight) 1f else 0f) - (if (rollLeft) 1f else 0f) + stickRoll).coerceIn(-1f, 1f)
        val pitchCmd = pitchIn * controlsAuthority()
        val rollCmd = (rollIn * controlsAuthority() + controlsDrift()).coerceIn(-1f, 1f)
        // Скорость крена выходит на заданную за 1-2 тика, без долгого разгона
        rollDelta = Mth.lerp(ROLL_RESPONSE, rollDelta, -rollCmd * ROLL_RATE * rollThrottleFactor())
        mouseY = Mth.lerp(KEY_RESPONSE, mouseY, pitchCmd * KEY_PITCH_STICK)
        mouseX = Mth.lerp(KEY_RESPONSE, mouseX, rollCmd * KEY_YAW_STICK)

        // Реальный вираж: скорость разворота w = g*tan(bank)/V, то есть падает с ростом скорости (радиус R = V/w растёт как V^2).
        // turnScale = TURN_REF_SPEED / V: 1.0 на крейсерской скорости (около 60% тяги), больше на малой скорости, меньше на большой.
        // Границы 0.6..1.6 не дают нулевой или бесконечной скорости разворота. Выключается в конфиге (realistic_turn_rate).
        // Координированный вираж (coordinated_turn): курс меняется только от крена (см. ниже), клавиши и мышь рыскание не дают.
        val coordinated = WingDroneConfig.COORDINATED_TURN.get()
        val realisticTurn = WingDroneConfig.REALISTIC_TURN_RATE.get()
        val turnScale = if (realisticTurn)
            (TURN_REF_SPEED / max(speed, 1.0)).toFloat().coerceIn(TURN_SCALE_MIN, TURN_SCALE_MAX)
        else 1f
        val rotSpeed = (0.3f + 3.2f * abs(calculateY(bodyRoll))) * turnScale
        // Усиление рыскания: раньше 0.24 * V (растёт со скоростью), теперь 0.24 * V_ref * turnScale (падает со скоростью)
        val yawGain = if (realisticTurn) 0.24f * TURN_REF_SPEED.toFloat() * turnScale else 0.24f * speed.toFloat()
        val addY = if (coordinated) 0f else (max(yawGain, 0f) * mouseX).coerceIn(-rotSpeed, rotSpeed)
        val addX = ((dotView - 0.24).coerceIn(0.1, 0.2).toFloat() * mouseY).coerceIn(-3.5f, 3.5f)
        val addZ = rollDelta - (if (abs(bodyRoll) > 60) 0f else 0.02f * (60 - abs(bodyRoll)) / 60) * mouseX * dotView.toFloat()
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
        bodyRoll -= ROLL_SPEED * addZ
        // Автовыравнивание крена и притяжение носа к горизонту при малом тангаже
        val xSpeed = 1 - ((abs(xRot) - 60) / 90).coerceIn(0f, 1f)
        val zSpeed = (abs(bodyRoll) / 90).coerceIn(0f, 1f)
        if (bodyRoll > 0) bodyRoll -= min(zSpeed, bodyRoll) else if (bodyRoll < 0) bodyRoll += min(zSpeed, -bodyRoll)
        bodyRoll *= xSpeed
        if (abs(xRot) < 20 && abs(mouseY) < 0.001) {
            xRot += 0.2f * vel.y.toFloat()
            xRot *= 0.98f
        }

        val flapX = (1 - abs(bodyRoll) / 90) * (mouseY * 3).coerceIn(-15f, 15f) -
                calculateY(bodyRoll) * (mouseX * 3).coerceIn(-15f, 15f)
        flap1L = (-flapX - 15 * addZ).coerceIn(-15f, 15f)
        flap1R = (-flapX + 15 * addZ).coerceIn(-15f, 15f)
        flap1L2 = flap1L
        flap1R2 = flap1R
        if (fuelEmpty) {
            // Как у A-10 без энергии (power *= 0.996, горизонтальная скорость *= 0.998): тяга сходит на нет, аппарат планирует
            applyNoFuelThrottle()
            vel = vel.multiply(0.998, 1.0, 0.998)
        }
        if (damageState == 1) {
            // Повреждённый двигатель: мощность ограничена, поэтому меньше и максимальная скорость
            throttle = min(throttle, damagedSpeedFactor())
        }
        rollDelta *= 0.9f
        // Жёсткий предел мощности: не выше 100% (1.0) ни при каких настройках
        throttle = throttle.coerceIn(-0.1, MAX_POWER)

        // Координированный вираж: w = g * tg(крен) / V по реальному крену корпуса. Нос и горизонтальная скорость поворачиваются
        // на один и тот же угол (без скольжения), модуль скорости не меняется. Записано как n * sin(крен), где n = 1/|cos(крен)|
        // с пределом MAX_LOAD_FACTOR: до предела это ровно tg(крен), у 90 градусов и в перевёрнутом полёте нет разрыва и смены стороны.
        // Без связи, у подбитого аппарата и при coordinated_turn = false не действует.
        val coordinatedTurn = !signalLost && !shotUp && WingDroneConfig.COORDINATED_TURN.get()
        var loadFactor = 1.0
        if (coordinatedTurn) {
            val bankRad = Math.toRadians(bodyRoll.toDouble())
            loadFactor = 1.0 / max(abs(cos(bankRad)), 1.0 / MAX_LOAD_FACTOR)
            // V - скорость в мире, м/с (1 блок = 1 м): игрок видит именно этот радиус виража при любом world_speed_scale
            val worldSpeed = max(vel.length() * scale * TICKS_PER_SECOND, MIN_TURN_SPEED)
            // У вертикали курс не определён: разворот плавно гаснет от 60 до 90 градусов тангажа
            val pitchFade = ((90.0 - abs(Mth.wrapDegrees(xRot))) / 30.0).coerceIn(0.0, 1.0)
            // В срыве (глубина с прошлого тика) крыло не даёт полной подъёмной силы, и вираж слабее
            val liftLeft = 1.0 - (1.0 - STALL_LIFT_MIN) * stallDepthValue
            val turn = GRAVITY_MS2 * loadFactor * sin(bankRad) / worldSpeed / TICKS_PER_SECOND * pitchFade * liftLeft
            yRot += Math.toDegrees(turn).toFloat()
            // Рыскание Minecraft: при росте yRot вектор (x, z) поворачивается от +Z к -X
            val c = cos(turn)
            val s = sin(turn)
            vel = Vec3(vel.x * c - vel.z * s, vel.y, vel.x * s + vel.z * c)
        }

        val flapAngle = ((flap1L + flap1R + flap1L2 + flap1R2) / 50).toDouble()
        if (xRot > 0 && vel.y > 0) liftBias -= 0.0005 else liftBias *= 0.95
        val up = upVector()
        val velLen = vel.length()
        // Аэродинамический срыв: срыв потока зависит от угла атаки, а не от скорости (критический около 15-20 градусов).
        // Угол атаки = угол между носом и вектором скорости в плоскости корпуса (плюс = нос выше потока).
        // За критическим углом подъёмная сила падает до STALL_LIFT_MIN, нос опускается, на крыло кладёт, растёт сопротивление.
        // Вектор скорости при этом уходит вниз, угол атаки сам уменьшается, и аппарат выходит из срыва (как при отдаче ручки).
        var stallDepth = 0.0
        val stallAngle = WingDroneConfig.STALL_ANGLE.get()
        if (stallAngle > 0.0 && !signalLost && !shotUp && flightTicks > STALL_ARM_TICKS && velLen > STALL_MIN_SPEED) {
            val aoa = Math.toDegrees(asin((-vel.dot(up) / velLen).coerceIn(-1.0, 1.0)))
            stallDepth = ((abs(aoa) - stallAngle) / STALL_RANGE).coerceIn(0.0, 1.0)
            if (stallDepth > 0.0) {
                val aoaSign = if (aoa > 0.0) 1f else -1f
                xRot += aoaSign * STALL_NOSE_DROP * stallDepth.toFloat()
                // Срыв одного крыла: уже накренённый аппарат заваливается ещё сильнее
                if (abs(bodyRoll) > 1f) bodyRoll += (if (bodyRoll > 0f) 1f else -1f) * STALL_WING_DROP * stallDepth.toFloat()
            }
        }
        stallDepthValue = stallDepth
        // Для HUD, зуммера и тряски камеры оператора: процент 0..100 с шагом 5 (меньше трафика, чем каждый тик)
        val stallPercent = (Math.round(stallDepth * 20.0) * 5).toInt()
        if (entityData.get(STALL_STATE) != stallPercent) entityData.set(STALL_STATE, stallPercent)
        val stallLift = 1.0 - (1.0 - STALL_LIFT_MIN) * stallDepth
        // Подъёмная сила реального крыла L = 1/2 * rho * V^2 * S * Cl растёт с квадратом скорости. Здесь speed заменяется на
        // speed * (speed / LIFT_REF_SPEED): на опорной скорости (крейсер, около 60% тяги) подъёмная сила прежняя, на малой скорости
        // она падает быстрее (аппарат проседает, срыв наступает раньше), на большой растёт быстрее (набор высоты на полной тяге).
        // Усиление подъёмной силы планера работает на малой скорости и сходит на нет к GLIDE_BOOST_FADE_END: иначе сброс газа
        // на большой скорости давал бы огромную горку (в симуляции 125 блоков вместо 55).
        val glideSpeedGate = ((GLIDE_BOOST_FADE_END - speed) / GLIDE_BOOST_FADE_WIDTH).coerceIn(0.0, 1.0)
        val glideLift = 1.0 + (GLIDE_LIFT_BOOST - 1.0) * unpowered * glideSpeedGate
        val liftSpeed = (if (WingDroneConfig.QUADRATIC_LIFT.get()) speed * (speed / LIFT_REF_SPEED) else speed) * glideLift
        if (velLen > 1.0e-6) {
            // В координированном вираже боковая часть подъёмной силы уже учтена поворотом скорости и здесь убирается,
            // а остальная увеличивается в n раз (аппарат сам добирает перегрузку и держит высоту)
            val liftDirection = if (coordinatedTurn) {
                val yawRad = Math.toRadians(yRot.toDouble())
                val right = Vec3(-cos(yawRad), 0.0, -sin(yawRad))
                up.subtract(right.scale(up.dot(right))).scale(loadFactor)
            } else up
            vel = vel.add(
                liftDirection.scale(
                    (1 - abs(vel.scale(1.0 / velLen).dot(up))) * liftSpeed * (0.008 + liftBias) * LIFT_SPEED * stallLift *
                            (flapAngle + (4 - 0.25 * abs(dotView)).coerceIn(1.0, 4.0))
                )
            )
            if (stallDepth > 0.0) vel = vel.scale(1.0 - STALL_DRAG * stallDepth)
        }
        val view = getForwardVector()
        vel = vel.add(view.scale(0.047 * throttle * SPEED_RATE))
        val vd = 0.05 * vel.dot(up.scale(-1.0))
        if (tickCount > 10 && vd > 0.05 && abs(xRot) < 25) vel = vel.add(view.scale(vd))

        // Гравитация модели A-10 (в самолёте она идёт после двигателя)
        applyFlightStep(vel.add(0.0, -AIRCRAFT_GRAVITY, 0.0))
    }

    /**
     * Падение: тяги и управления нет, аппарат сохраняет инерцию и летит по дуге под гравитацией с квадратичным сопротивлением.
     * Крен раскручивается плавно и выходит на предел, траектория закручивается в ту же сторону, а нос как флюгер
     * с запаздыванием поворачивается за вектором скорости.
     */
    private fun tickCrash(velocity: Vec3): Vec3 {
        throttle = max(throttle - 0.0003, 0.02)
        rollDelta = 0f
        crashSpin += 0.1f
        // 0..1: насколько развилось вращение (около 63% за 2 секунды)
        val develop = 1f - kotlin.math.exp(-crashSpin / CRASH_DEVELOP)
        val side = if (id % 2 == 0) 1f else -1f
        bodyRoll += side * CRASH_ROLL_RATE * develop

        var v = velocity.add(0.0, -AIRCRAFT_GRAVITY, 0.0)
        v = v.scale(1.0 / (1.0 + CRASH_DRAG * v.length()))

        val turn = Math.toRadians((side * CRASH_SPIRAL_RATE * develop).toDouble())
        v = Vec3(v.x * cos(turn) - v.z * sin(turn), v.y, v.x * sin(turn) + v.z * cos(turn))

        if (v.horizontalDistanceSqr() > 0.04) {
            val velYaw = -(Mth.atan2(v.x, v.z) * (180.0 / Math.PI)).toFloat()
            yRot += Mth.wrapDegrees(velYaw - yRot) * CRASH_NOSE_FOLLOW
        }
        val velPitch = -(Mth.atan2(v.y, v.horizontalDistance()) * (180.0 / Math.PI)).toFloat()
        xRot += (velPitch - xRot) * CRASH_NOSE_FOLLOW
        return v
    }

    /** Общий конец тика полёта: перевод скорости [vel] в мировые блоки, синхронизация, движение и столкновения. */
    private fun applyFlightStep(vel: Vec3) {
        deltaMovement = vel.scale(SPEED_SCALE)

        // Углы держим в -180..180 (иначе float теряет точность в долгом полёте)
        yRot = Mth.wrapDegrees(yRot)
        xRot = Mth.wrapDegrees(xRot)
        bodyRoll = Mth.wrapDegrees(bodyRoll)
        entityData.set(TURN_RATE, 0f)
        entityData.set(STEERING, packSurfaces())
        entityData.set(ENGINE_POWER, (throttle * 100.0).toInt().coerceIn(0, 100))
        flightTicks++
        entityData.set(FLIGHT_TICKS, flightTicks)

        // Первые тики после схода с рельсы: прежнее движение по коробке сущности (она блокирует проход сквозь соседние блоки),
        // но без взрыва. Дальше свободное движение с точной проверкой по форме модели (см. findImpact).
        var impact: Impact? = null
        if (flightTicks <= COLLISION_GRACE_TICKS) {
            if (WingDroneConfig.PASS_THROUGH_LEAVES.get()) moveIgnoringLeaves(deltaMovement) else move(MoverType.SELF, deltaMovement)
        } else {
            val from = position()
            if (!level().worldBorder.isWithinBounds(boundingBox.move(deltaMovement))) {
                impact = Impact(from, null)
            } else {
                impact = findImpact(from, from.add(deltaMovement))
                val end = impact?.pos ?: from.add(deltaMovement)
                setPos(end.x, end.y, end.z)
            }
        }

        // Первые тики после схода с рельсы столкновения не взрывают аппарат (старт рядом с препятствием).
        // Вода и пустота не дают столкновения, но снижающийся без связи аппарат не должен улетать в них бесконечно.
        val fellInFluid = (signalLost || isShotUp()) && (touchesFluid() || y < level().minBuildHeight)
        if (fellInFluid) {
            shotDown()
            return
        }
        if (flightTicks <= COLLISION_GRACE_TICKS) return
        if (handleFluidContact()) return
        // Любое касание на любой скорости (блок, земля, существо, техника, другой аппарат) отнимает всё здоровье
        if (impact != null) {
            (impact.entity as? WingDroneEntity)?.shotDown()
            shotDown()
        }
    }

    /** Место удара и сущность, с которой столкнулись (null: блок или граница мира). */
    private class Impact(val pos: Vec3, val entity: Entity?)

    /**
     * Нужно ли считать [e] препятствием: живые существа, техника и другие аппараты. Не считаются пусковая, наблюдатели, предметы,
     * шары опыта и снаряды (кроме роевых дронов): попадания снарядов обрабатываются уроном.
     */
    private fun isObstacle(e: Entity): Boolean {
        if (e === this || !e.isAlive || e.isSpectator || e is WingDroneLauncherEntity) return false
        if (e is net.minecraft.world.entity.item.ItemEntity || e is net.minecraft.world.entity.ExperienceOrb) return false
        if (e is net.minecraft.world.entity.projectile.Projectile &&
            e !is com.atsuishio.superbwarfare.entity.projectile.SwarmDroneEntity) return false
        return e is LivingEntity || e is WingDroneEntity || e.isPickable || e.canBeCollidedWith()
    }

    /**
     * Точки формы модели в мире для положения центра вращения [center] и текущей ориентации (курс, тангаж, крен).
     * Набор точек [COLLISION_POINTS] снят с реальных кубов geo-модели (корпус, двигатель, винт, крылья с законцовками, подвес камеры).
     */
    private fun shapePoints(center: Vec3, out: DoubleArray) {
        val fwd = getForwardVector()
        val up = upVector().normalize()
        val left = up.cross(fwd).normalize()
        val p = COLLISION_POINTS
        var i = 0
        while (i < p.size) {
            val l = p[i].toDouble(); val u = p[i + 1].toDouble(); val f = p[i + 2].toDouble()
            out[i] = center.x + left.x * l + up.x * u + fwd.x * f
            out[i + 1] = center.y + left.y * l + up.y * u + fwd.y * f
            out[i + 2] = center.z + left.z * l + up.z * u + fwd.z * f
            i += 3
        }
    }

    /**
     * Точное столкновение по форме модели (а не по большой коробке 3,0 x 1,2 сущности): аппарат движется свободно из [from] в [to],
     * путь делится на шаги по COLLISION_STEP блока, чтобы тонкие блоки (ковёр, люк, плита) не пропускались на скорости.
     * В каждом шаге точки корпуса проверяются на попадание в формы столкновения блоков и в коробки сущностей, а у другого аппарата ещё
     * и по расстоянию между точками форм. Касание на любой скорости, в том числе почти нулевой, считается ударом.
     * Возвращает первое место удара или null.
     */
    private fun findImpact(from: Vec3, to: Vec3): Impact? {
        val region = AABB(from, to).inflate(COLLISION_RADIUS)
        val blocks = ArrayList<AABB>()
        for (shape in collectSolidShapes(level(), this, region)) blocks.addAll(shape.toAabbs())
        val others = level().getEntities(this, region) { isObstacle(it) }
        if (blocks.isEmpty() && others.isEmpty()) return null

        val own = DoubleArray(COLLISION_POINTS.size)
        var theirs: DoubleArray? = null
        val steps = max(1, Math.ceil(from.distanceTo(to) / COLLISION_STEP).toInt())
        val m = COLLISION_MARGIN
        for (step in (if (from == to) 0 else 1)..steps) {
            val t = step.toDouble() / steps
            val at = Vec3(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t, from.z + (to.z - from.z) * t)
            shapePoints(at.add(0.0, COLLISION_CENTER_Y, 0.0), own)
            var i = 0
            while (i < own.size) {
                val px = own[i]; val py = own[i + 1]; val pz = own[i + 2]
                i += 3
                for (b in blocks) {
                    if (px > b.minX - m && px < b.maxX + m && py > b.minY - m && py < b.maxY + m && pz > b.minZ - m && pz < b.maxZ + m) {
                        return Impact(at, null)
                    }
                }
                for (e in others) {
                    if (e is WingDroneEntity) {
                        if (position().distanceToSqr(e.position()) > COLLISION_DRONE_RANGE_SQR) continue
                        val o = theirs ?: DoubleArray(COLLISION_POINTS.size).also { e.shapePoints(e.position().add(0.0, COLLISION_CENTER_Y, 0.0), it); theirs = it }
                        var j = 0
                        while (j < o.size) {
                            val dx = o[j] - px; val dy = o[j + 1] - py; val dz = o[j + 2] - pz
                            j += 3
                            if (dx * dx + dy * dy + dz * dz < COLLISION_DRONE_DIST_SQR) return Impact(at, e)
                        }
                    } else {
                        val box = e.boundingBox
                        if (px > box.minX - m && px < box.maxX + m && py > box.minY - m && py < box.maxY + m && pz > box.minZ - m && pz < box.maxZ + m) {
                            return Impact(at, e)
                        }
                    }
                }
            }
        }
        return null
    }

    /**
     * Упрощённый полёт (easy_flight): ручка задаёт угол крена и тангажа, а не силы. Отпущенная ручка - ровный полёт
     * на той же высоте. Скорость зависит только от тяги, срыва нет. Скорости в «единицах самолёта».
     */
    private fun tickEasy(velocity: Vec3, fuelEmpty: Boolean, damageState: Int): Vec3 {
        // Клавиши: S (forwardInputDown, PITCH_UP) - нос вверх (pitchCmd +1), W (backInputDown, PITCH_DOWN) - нос вниз, как штурвал на себя / от себя.
        // Мышь (stickPitch, плюс = мышь вниз): вниз - нос вниз, вверх - нос вверх, поэтому в pitchCmd (плюс = нос вверх) она входит с минусом.
        // Повреждённые рули (areControlsDamaged): команды слабее, к крену добавляется увод в сторону
        val ap = autopilotCommand()
        val pitchIn = ap?.get(0) ?: ((if (forwardInputDown) 1f else 0f) - (if (backInputDown) 1f else 0f) - stickPitch).coerceIn(-1f, 1f)
        val rollIn = ap?.get(1) ?: ((if (rightInputDown) 1f else 0f) - (if (leftInputDown) 1f else 0f) + stickRoll).coerceIn(-1f, 1f)
        val pitchCmd = pitchIn * controlsAuthority()
        val rollCmd = (rollIn * controlsAuthority() + controlsDrift()).coerceIn(-1f, 1f)

        if (upInputDown && leverUsable(fuelEmpty)) throttle += 0.006 * POWER_INCREMENT
        if (downInputDown && leverUsable(fuelEmpty)) throttle = max(throttle - 0.006 * POWER_DECREMENT, 0.025)
        if (fuelEmpty) applyNoFuelThrottle()
        throttle = throttle.coerceIn(0.0, MAX_POWER)

        // Крен и разворот
        bodyRoll = Mth.lerp(EASY_ROLL_RESPONSE, Mth.wrapDegrees(bodyRoll), rollCmd * EASY_MAX_BANK)
        rollDelta = 0f
        yRot += bodyRoll / EASY_MAX_BANK * EASY_TURN_RATE * YAW_SPEED

        // Тангаж: xRot отрицательный - нос вверх. Сразу после старта без команды - плавный набор высоты.
        // Авто-выравнивание включено (по умолчанию): ручка задаёт угол носа, отпущенная ручка возвращает нос к горизонту.
        // Выключено клавишей: ручка задаёт скорость изменения тангажа, отпущенная ручка держит текущий угол.
        if (pitchCmd == 0f && flightTicks < EASY_CLIMB_TICKS) {
            xRot = Mth.lerp(EASY_RESPONSE, xRot, -EASY_CLIMB_ANGLE)
        } else if (!autoLevelOff || autopilotOn) {
            val targetPitch = (-pitchCmd * EASY_MAX_PITCH * PITCH_SPEED).coerceIn(-60f, 60f)
            xRot = Mth.lerp(EASY_RESPONSE, xRot, targetPitch)
        } else {
            xRot = (xRot - pitchCmd * EASY_PITCH_RATE * PITCH_SPEED).coerceIn(-EASY_PITCH_LIMIT, EASY_PITCH_LIMIT)
        }

        // Двигатель заглох без топлива: «держать высоту» больше нечем. Скорость падает до скорости планирования, нос сам
        // уходит вниз (ручка на себя ему противодействует), снижение нарастает и всегда больше подъёма от носа вверх.
        val engineDead = fuelEmpty && noFuelTicks >= NO_FUEL_STALL_TICKS
        if (engineDead) xRot = min(xRot + EASY_NOFUEL_NOSE_DOWN, EASY_NOFUEL_MAX_DIVE)
        val targetSpeed = if (engineDead) EASY_NOFUEL_SPEED_KMH / KMH_PER_BLOCK_TICK / SPEED_SCALE else if (damageState == 1) min(easyTargetSpeed(throttle), easyTargetSpeed(1.0) * damagedSpeedFactor())
            else easyTargetSpeed(throttle)
        val speed = Mth.lerp(if (engineDead) EASY_NOFUEL_SPEED_RESPONSE else 0.05, velocity.length(), targetSpeed)
        var result = getForwardVector().scale(speed)
        // Без топлива аппарат снижается, управление остаётся
        if (fuelEmpty) {
            val sink = if (engineDead) EASY_EMPTY_SINK * (EASY_NOFUEL_SINK_START + min(noFuelStalledTicks / EASY_NOFUEL_SINK_RAMP_TICKS, EASY_NOFUEL_SINK_EXTRA))
            else EASY_EMPTY_SINK
            result = result.add(0.0, -sink, 0.0)
        }

        // Приборы: срыва в этом режиме нет
        stallDepthValue = 0.0
        stallRecovery = false
        wingAoa = Double.NaN
        entityData.set(STALL_STATE, 0)
        entityData.set(STALL_NEAR, false)
        entityData.set(STALL_SPEED_DMS, 0)
        entityData.set(LOAD_TENTHS, 10)

        // Рули на модели
        mouseY = Mth.lerp(KEY_RESPONSE, mouseY, pitchCmd * KEY_PITCH_STICK)
        mouseX = 0f
        // Здесь pitchCmd плюс = нос вверх (в aero_lift и прежней модели наоборот), а flap минус = нос вниз, поэтому знак меняется
        val flapX = (-mouseY * 3).coerceIn(-15f, 15f)
        flap1L = (-flapX + rollCmd * 10f).coerceIn(-15f, 15f)
        flap1R = (-flapX - rollCmd * 10f).coerceIn(-15f, 15f)
        flap1L2 = flap1L
        flap1R2 = flap1R
        return result
    }

    /**
     * Полёт по аэродинамике крыла (aero_lift). Возвращает новую скорость в «единицах самолёта».
     *  - Подъёмная сила перпендикулярна потоку и растёт с углом атаки и квадратом скорости: n = (V / Vs)^2 * Cl(a) / Cl(крит).
     *  - Ручка тангажа запрашивает перегрузку, «автопилот» переводит её в угол атаки; траектория изгибается только подъёмной силой,
     *    нос стоит под углом атаки к скорости (скорость к носу не подтягивается).
     *  - Крен наклоняет подъёмную силу, отсюда разворот w = g * tg(крен) / V.
     *  - Нужный угол атаки выше критического даёт срыв. В вираже скорость срыва растёт как Vs * sqrt(n).
     */
    private fun tickAero(velocity: Vec3, fuelEmpty: Boolean, damageState: Int): Vec3 {
        val ap = autopilotCommand()
        // В aero_lift и прежней модели плюс команды тангажа = нос вниз, поэтому набор автопилота входит с минусом
        val pitchIn = ap?.let { -it[0] } ?: ((if (backInputDown) 1f else 0f) - (if (forwardInputDown) 1f else 0f) + stickPitch).coerceIn(-1f, 1f)
        val rollIn = ap?.get(1) ?: ((if (rightInputDown) 1f else 0f) - (if (leftInputDown) 1f else 0f) + stickRoll).coerceIn(-1f, 1f)
        val pitchCmd = pitchIn * controlsAuthority()
        val rollCmd = (rollIn * controlsAuthority() + controlsDrift()).coerceIn(-1f, 1f)

        // Тяга: тот же рычаг, что в прежней модели
        if (upInputDown && leverUsable(fuelEmpty)) throttle += 0.006 * POWER_INCREMENT
        if (downInputDown && leverUsable(fuelEmpty)) throttle = max(throttle - 0.006 * POWER_DECREMENT, 0.025)
        if (fuelEmpty) applyNoFuelThrottle()
        throttle = throttle.coerceIn(0.0, MAX_POWER)
        if (damageState == 1) throttle = min(throttle, damagedSpeedFactor())

        // Крен: управление скоростью крена и медленное самовыравнивание, как раньше
        rollDelta = Mth.lerp(ROLL_RESPONSE, rollDelta, -rollCmd * ROLL_RATE * rollThrottleFactor())
        bodyRoll -= ROLL_SPEED * rollDelta
        rollDelta *= 0.9f
        bodyRoll = Mth.wrapDegrees(bodyRoll)
        val levelStep = min(abs(bodyRoll) / 90f, abs(bodyRoll))
        if (bodyRoll > 0f) bodyRoll -= levelStep else bodyRoll += levelStep

        mouseY = Mth.lerp(KEY_RESPONSE, mouseY, pitchCmd * KEY_PITCH_STICK)
        mouseX = 0f
        // Ручка: +1 на себя (нос вверх), -1 от себя
        val stick = (-mouseY / KEY_PITCH_STICK).toDouble().coerceIn(-1.0, 1.0)

        // Оси потока: вдоль скорости, вправо по горизонту и «вверх» поперёк потока
        val speed = velocity.length()
        val forward = if (speed > 0.1) velocity.scale(1.0 / speed) else getForwardVector()
        val heading = if (forward.horizontalDistanceSqr() > 1.0e-6) Mth.atan2(-forward.x, forward.z) else Math.toRadians(yRot.toDouble())
        val right = Vec3(-cos(heading), 0.0, -sin(heading))
        val wingUp = right.cross(forward).normalize()
        val bankRad = Math.toRadians(bodyRoll.toDouble())
        val liftDirection = wingUp.scale(cos(bankRad)).add(right.scale(sin(bankRad)))
        // Угол траектории к горизонту, радианы (плюс = набор)
        val gamma = asin(forward.y.coerceIn(-1.0, 1.0))

        // Запрошенная перегрузка: удержать траекторию в вираже (cos(g)/cos(крен)) плюс ручка
        var n = cos(gamma) / max(abs(cos(bankRad)), 1.0 / MAX_LOAD_FACTOR) * (if (cos(bankRad) >= 0.0) 1.0 else -1.0)
        // С отпущенной ручкой аппарат выравнивается в горизонт; крутое пикирование и набор (круче 20 градусов) держатся.
        // При нехватке скорости целью становится снижение, поэтому без тяги он планирует, а не срывается.
        // Выравнивание можно выключить клавишей (autoLevelOff): тогда остаётся только выход из срыва
        if (stallRecovery || (!autoLevelOff && abs(gamma) < AUTO_LEVEL_ANGLE)) {
            val target = -((GLIDE_SPEED - speed) * 0.8).coerceIn(0.0, 0.4)
            n += ((target - gamma) * 4.0).coerceIn(-0.6, 0.6) * (1.0 - abs(stick))
        }
        n += stick * (if (stick > 0.0) PULL_LOAD else PUSH_LOAD) * PITCH_SPEED
        // Петли не поддерживаются: у вертикали перегрузка возвращает траекторию назад
        if (gamma > MAX_PATH_ANGLE) n = min(n, cos(gamma) - (gamma - MAX_PATH_ANGLE) * 4.0)
        if (gamma < -MAX_PATH_ANGLE) n = max(n, cos(gamma) + (-MAX_PATH_ANGLE - gamma) * 4.0)

        // Угол атаки, при котором крыло даст эту перегрузку на этой скорости
        val configured = WingDroneConfig.STALL_ANGLE.get()
        val critical = if (configured > 0.0) configured else 20.0
        val dynamic = (speed / STALL_SPEED) * (speed / STALL_SPEED) * LIFT_SPEED
        var targetAoa = (ZERO_LIFT_AOA + (critical - ZERO_LIFT_AOA) * n / max(dynamic, 0.01))
            .coerceIn(MIN_AOA, critical + STALL_RANGE)
        // Выход из срыва: пока скорость не восстановлена и ручку не тянут, угол атаки уменьшается
        if (stallRecovery && speed > STALL_SPEED * 1.3 && gamma > -AUTO_LEVEL_ANGLE / 2) stallRecovery = false
        if (stallRecovery && stick < 0.3) targetAoa = min(targetAoa, critical * 0.5)
        if (wingAoa.isNaN()) {
            wingAoa = if (speed > 0.1) Math.toDegrees(asin((-velocity.dot(upVector()) / speed).coerceIn(-1.0, 1.0))) else 0.0
        }
        wingAoa += (targetAoa - wingAoa) * AOA_RESPONSE

        val stallDepth = if (configured > 0.0 && flightTicks > STALL_ARM_TICKS) ((wingAoa - critical) / STALL_RANGE).coerceIn(0.0, 1.0) else 0.0
        if (stallDepth > 0.0) {
            stallRecovery = true
            // Срыв одного крыла: накренённый аппарат заваливается ещё сильнее
            if (abs(bodyRoll) > 1f) bodyRoll += (if (bodyRoll > 0f) 1f else -1f) * STALL_WING_DROP * stallDepth.toFloat()
        }
        stallDepthValue = stallDepth
        val stallPercent = (Math.round(stallDepth * 20.0) * 5).toInt()
        if (entityData.get(STALL_STATE) != stallPercent) entityData.set(STALL_STATE, stallPercent)

        // Приборы оператора. Скорость срыва Vs * sqrt(n) берётся по перегрузке от крена и ручки (без мелких поправок
        // выравнивания, чтобы цифра не дрожала). Предупреждение: угол атаки (текущий или заказанный) у критического
        // или запас по скорости меньше 10%.
        val demandedLoad = 1.0 / max(abs(cos(bankRad)), 1.0 / MAX_LOAD_FACTOR) + max(stick, 0.0) * PULL_LOAD * PITCH_SPEED
        val stallSpeed = STALL_SPEED * sqrt(demandedLoad / LIFT_SPEED)
        val near = configured > 0.0 && flightTicks > STALL_ARM_TICKS && stallDepth <= 0.0 &&
                (wingAoa > critical - STALL_WARN_AOA || targetAoa > critical || speed < stallSpeed * STALL_WARN_SPEED)
        entityData.set(STALL_NEAR, near)
        entityData.set(STALL_SPEED_DMS, Math.round(stallSpeed * SPEED_SCALE * TICKS_PER_SECOND * 10.0).toInt())

        // Силы. Подъёмная в долях веса; сопротивление по параболической поляре (лобовое V^2 + индуктивное n^2 / V^2)
        val lift = (min(wingAoa, critical) - ZERO_LIFT_AOA) / (critical - ZERO_LIFT_AOA) * dynamic *
                (1.0 - (1.0 - STALL_LIFT_MIN) * stallDepth)
        val ratio = max(speed, 0.5) / GLIDE_SPEED
        val overspeed = max(speed - OVERSPEED_START, 0.0)
        val drag = (AIRCRAFT_GRAVITY / (2.0 * BEST_GLIDE_RATIO) * (ratio * ratio + lift * lift / (ratio * ratio)) +
                STALL_DRAG * stallDepth * speed + OVERSPEED_DRAG * overspeed * overspeed) * RESISTANCE

        entityData.set(LOAD_TENTHS, Math.round(lift * 10.0).toInt())
        val aoaRad = Math.toRadians(wingAoa)
        val nose = forward.scale(cos(aoaRad)).add(liftDirection.scale(sin(aoaRad))).normalize()
        val result = velocity
            .add(liftDirection.scale(lift * AIRCRAFT_GRAVITY))
            .subtract(forward.scale(min(drag, speed)))
            .add(nose.scale(MAX_THRUST * throttle * SPEED_RATE))
            .add(0.0, -AIRCRAFT_GRAVITY, 0.0)

        yRot = Math.toDegrees(Mth.atan2(-nose.x, nose.z)).toFloat()
        xRot = -Math.toDegrees(asin(nose.y.coerceIn(-1.0, 1.0))).toFloat()

        // Рули на модели (из тех же углов закрылков, что раньше)
        val flapX = (mouseY * 3).coerceIn(-15f, 15f)
        flap1L = (-flapX - 15 * rollDelta).coerceIn(-15f, 15f)
        flap1R = (-flapX + 15 * rollDelta).coerceIn(-15f, 15f)
        flap1L2 = flap1L
        flap1R2 = flap1R
        return result
    }

    /**
     * Контакт с жидкостью (только сервер): вода и лава на любой скорости взрывают аппарат, как жёсткий удар.
     * Лава дополнительно даёт всплеск лавы и шипение. Возвращает true, если аппарат уничтожен.
     */
    private fun handleFluidContact(): Boolean {
        val serverLevel = level() as? ServerLevel ?: return false
        if (!touchesFluid()) return false
        if (level().getFluidState(blockPosition()).`is`(FluidTags.LAVA)) {
            serverLevel.sendParticles(ParticleTypes.LAVA, x, y, z, 12, 0.3, 0.2, 0.3, 0.1)
            serverLevel.playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.LAVA_EXTINGUISH, SoundSource.NEUTRAL, 1f, 1f)
        }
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
        // Дальность по прямой (окружность), а не по большей из осей (квадрат): иначе по диагонали связь держалась до 1,4 дальности
        if (Math.hypot(player.x - x, player.z - z) > currentControlRange()) return Link.OUT_OF_RANGE
        // Потолок высоты: выше него та же потеря связи (предупреждение, отсчёт signal_loss_seconds, падение)
        val ceiling = WingDroneConfig.MAX_ALTITUDE.get()
        if (ceiling > 0 && y > ceiling) return Link.OUT_OF_RANGE
        return Link.OK
    }

    /** Дальность управления сейчас, исходя из настроек сервера. */
    private fun currentControlRange(): Double {
        val cap = WingDroneConfig.MAX_CONTROL_RANGE.get()
        if (cap > 0) return cap.toDouble()
        if (WingDroneConfig.CHUNK_STREAMING.get()) return WingDroneConfig.STREAMING_CONTROL_RANGE.get().toDouble()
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
            val here = chunkPosition()
            serverLevel.chunkSource.addRegionTicket(CHUNK_TICKET, here, 3, id, true)
            // Упреждающие чанки, как у A-10 (VehicleEntity.keepChunkLoaded смотрит на 16 блоков вперёд). forceTicks действует только
            // на чанк, в котором лежит сам билет, а не на соседей по радиусу, поэтому чанк, в который аппарат входит на следующих
            // тиках, нужно пометить заранее: иначе в нём сущность не тикает и аппарат застывает на границе. Берём точку на 10 тиков
            // вперёд и два «угловых» чанка (по осям), чтобы покрыть пересечение границы по диагонали.
            val motion = deltaMovement
            if (motion.horizontalDistanceSqr() > 1.0e-4) {
                val aheadX = x + motion.x * AHEAD_TICKS
                val aheadZ = z + motion.z * AHEAD_TICKS
                // Дальность не растёт: вперёд чанки держим только пока точка впереди в пределах дальности управления от оператора.
                // Без оператора или со связью, потерянной насовсем, аппарат лишь доживает последние тики, тогда ограничение не нужно.
                val operator = EntityFindUtil.findPlayer(level(), controllerId)
                val allowed = signalLost || operator == null ||
                    Math.hypot(operator.x - aheadX, operator.z - aheadZ) <= currentControlRange()
                if (allowed) {
                    val seen = HashSet<Long>()
                    seen.add(here.toLong())
                    for ((px, pz) in listOf(aheadX to aheadZ, aheadX to z, x to aheadZ)) {
                        val chunk = net.minecraft.world.level.ChunkPos(Mth.floor(px) shr 4, Mth.floor(pz) shr 4)
                        if (seen.add(chunk.toLong())) serverLevel.chunkSource.addRegionTicket(CHUNK_TICKET, chunk, 3, id, true)
                    }
                }
            }
        }
        val range = currentControlRange().toInt()
        if (entityData.get(CONTROL_RANGE) != range) entityData.set(CONTROL_RANGE, range)
        val ceiling = WingDroneConfig.MAX_ALTITUDE.get()
        if (entityData.get(MAX_ALTITUDE) != ceiling) entityData.set(MAX_ALTITUDE, ceiling)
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
            checkMonitorExit()
            return
        }
        noSignalTicks++
        val seconds = if (everConnected) WingDroneConfig.SIGNAL_LOSS_SECONDS.get() else WingDroneConfig.FIRST_CONNECT_SECONDS.get()
        val limit = (seconds * 20.0).toInt()
        val left = limit - noSignalTicks
        if (left < 0) {
            loseSignal()
            return
        }
        setSignalState(left + 1)
    }

    /** Связь потеряна насовсем: аппарат падает и взрывается при ударе. */
    private fun loseSignal() {
        signalLost = true
        processInput(0)
        setSignalState(-1)
        level().playSound(null, x, y, z, ModSounds.WING_DRONE_ENGINE_STOP.get(), SoundSource.NEUTRAL, 2f, 0.9f)
    }

    /** Включён ли у оператора режим камеры монитора, привязанного к этому аппарату (поле Using в предмете, как читает клиент). */
    private fun operatorViewing(): Boolean {
        val player = EntityFindUtil.findPlayer(level(), controllerId) ?: return false
        return (player.inventory.items + player.inventory.offhand).any { stack ->
            if (stack.item !== ModItems.WING_DRONE_MONITOR.get()) return@any false
            val tag = stack.tag ?: return@any false
            tag.getBoolean(WingDroneMonitorItem.USING) && tag.getBoolean(WingDroneMonitorItem.LINKED) &&
                tag.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
        }
    }

    /**
     * Выход из режима монитора: аппарат летит сам (без команд) monitor_exit_seconds конфига (по умолчанию 5 с), затем теряет связь,
     * падает и взрывается. Возврат в режим монитора сбрасывает отсчёт. Пока оператор ещё ни разу не смотрел через аппарат,
     * действует прежний запас на первое подключение, а этот отсчёт не идёт. 0 в конфиге: потеря сразу.
     */
    private fun checkMonitorExit() {
        if (operatorViewing()) {
            everViewed = true
            monitorOffTicks = 0
            return
        }
        if (!everViewed) return
        monitorOffTicks++
        if (monitorOffTicks > (WingDroneConfig.MONITOR_EXIT_SECONDS.get() * 20.0).toInt()) loseSignal()
    }

    /** Связь потеряна достаточно давно: монитор оператора должен выключиться и отключиться (читает WingDroneMonitorItem). */
    fun isMonitorShutdown(): Boolean = signalLost && signalLostTicks >= SIGNAL_LOST_SHUTDOWN_TICKS

    /** Падает ли аппарат без связи. Работает и на клиенте (берётся из синхронизируемого SIGNAL_STATE). */
    fun isCrashing(): Boolean = entityData.get(SIGNAL_STATE) < 0 || isShotUp()

    /**
     * Система низкой мощности (только сервер, раз в тик полёта). Мощность ниже порога [lowPowerLimit]: состояние 1 («НИЗКАЯ МОЩНОСТЬ» на HUD),
     * и если за low_power_fall_seconds её не подняли, двигатель глохнет (состояние 2): аппарат ведёт себя как при пустом баке,
     * то есть остаётся управляемым, плавно снижается и планирует. Двигатель можно перезапустить рычагом мощности вверх. Не действует без связи, у пустого бака (там прежнее планирование), на рельсе и первые тики полёта.
     */
    private fun updateLowPower(fuelEmpty: Boolean) {
        var state = 0
        if (lowPowerFalling) {
            state = 2
        } else {
            val limit = lowPowerLimit()
            if (!signalLost && !fuelEmpty && limit > 0.0 && flightTicks > LOW_POWER_ARM_TICKS && throttle < limit) {
                lowPowerTicks++
                state = 1
                if (lowPowerTicks > (WingDroneConfig.LOW_POWER_FALL_SECONDS.get() * TICKS_PER_SECOND).toInt()) {
                    lowPowerFalling = true
                    state = 2
                    level().playSound(null, x, y, z, ModSounds.WING_DRONE_ENGINE_STOP.get(), SoundSource.NEUTRAL, 2f, 0.9f)
                }
            } else {
                lowPowerTicks = 0
            }
        }
        if (entityData.get(LOW_POWER_STATE) != state) entityData.set(LOW_POWER_STATE, state)
    }

    /** Доля обычной максимальной скорости при повреждённом двигателе. */
    private fun damagedSpeedFactor(): Double = WingDroneConfig.DAMAGED_MAX_SPEED_PERCENT.get() / 100.0

    /** Порог низкой мощности, доля 0..1 (0 = система выключена). */
    private fun lowPowerLimit(): Double = WingDroneConfig.LOW_POWER_PERCENT.get() / 100.0

    /**
     * Скорость упрощённого полёта в «единицах самолёта» для мощности [power]: линейно от [EASY_MIN_SPEED_KMH] на пороге низкой мощности
     * до [EASY_MAX_SPEED_KMH] на 100%. Считается так, чтобы в мире (и на HUD) скорость была ровно в км/ч.
     */
    private fun easyTargetSpeed(power: Double): Double {
        val low = lowPowerLimit()
        val t = ((power - low) / (1.0 - low)).coerceIn(0.0, 1.0)
        val kmh = EASY_MIN_SPEED_KMH + (EASY_MAX_SPEED_KMH - EASY_MIN_SPEED_KMH) * t
        return kmh / KMH_PER_BLOCK_TICK / SPEED_SCALE
    }

    /** Состояние низкой мощности для HUD (клиент и сервер): 0 норма, 1 предупреждение, 2 падает из-за неё. */
    fun getLowPowerState(): Int = entityData.get(LOW_POWER_STATE)

    /** Двигатель повреждён (здоровье ниже порога конфига): дым и потеря тяги. Работает и на клиенте. */
    fun isEngineDamaged(): Boolean = entityData.get(DAMAGE_STATE) == 1

    /** Подбит: здоровье ниже порога «подбит», управление выключено, аппарат падает. Работает и на клиенте. */
    fun isShotUp(): Boolean = entityData.get(DAMAGE_STATE) >= 2

    /**
     * Состояние повреждения по доле здоровья (только сервер, пороги из конфига) - вместо мгновенной смерти, как у A-10:
     * повреждённый двигатель срезает тягу и дымит, при совсем малом здоровье включается ветка «подбит».
     * Возвращает 0 (цел), 1 (двигатель повреждён) или 2 (подбит).
     */
    private fun updateDamageState(): Int {
        val maxHealth = getMaxHealth()
        val fraction = if (maxHealth > 0f) health / maxHealth else 1f
        val shotUpAt = WingDroneConfig.SHOT_UP_HEALTH_PERCENT.get() / 100.0
        val damagedAt = WingDroneConfig.ENGINE_DAMAGE_HEALTH.get()
        val state = when {
            shotUpAt > 0.0 && fraction <= shotUpAt -> 2
            damagedAt > 0.0 && health <= damagedAt -> 1
            else -> 0
        }
        if (entityData.get(DAMAGE_STATE) != state) entityData.set(DAMAGE_STATE, state)
        // Рули: повреждаются раньше двигателя (по хп из конфига), аппарат остаётся управляемым, но хуже
        val controlsAt = WingDroneConfig.CONTROLS_DAMAGE_HEALTH.get()
        val controlsDamaged = controlsAt > 0.0 && health <= controlsAt
        if (controlsDamaged && controlsDriftSign == 0f) {
            controlsDriftSign = if (random.nextBoolean()) 1f else -1f
            // В момент повреждения аппарат заметно кренится в случайную сторону; ниже запас управления (50%) этого увода, так что выровнять можно
            controlsKick = WingDroneConfig.DAMAGED_CONTROLS_KICK_PERCENT.get() / 100f
        } else if (controlsKick > 0f) {
            controlsKick *= CONTROLS_KICK_DECAY
            if (controlsKick < 0.002f) controlsKick = 0f
        }
        if (entityData.get(CONTROLS_DAMAGED) != controlsDamaged) entityData.set(CONTROLS_DAMAGED, controlsDamaged)
        return state
    }

    /** Рули повреждены (здоровье ниже порога конфига): слабее управление и увод в сторону. Работает и на клиенте. */
    fun areControlsDamaged(): Boolean = entityData.get(CONTROLS_DAMAGED)

    /** Множитель скорости крена от тяги: обдув рулей винтом, чем выше тяга, тем чуть резче крен (0,94..1,06). */
    private fun rollThrottleFactor(): Float =
        ROLL_THROTTLE_MIN + ROLL_THROTTLE_GAIN * throttle.coerceIn(0.0, 1.0).toFloat()

    /** Доля обычной силы управления: 1 при целых рулях. */
    private fun controlsAuthority(): Float =
        if (areControlsDamaged()) WingDroneConfig.DAMAGED_CONTROLS_AUTHORITY_PERCENT.get() / 100f else 1f

    /** Постоянная добавка к команде крена с повреждёнными рулями (знак - сторона увода, 0 при целых). */
    private fun controlsDrift(): Float =
        if (areControlsDamaged()) controlsDriftSign * (WingDroneConfig.DAMAGED_CONTROLS_DRIFT_PERCENT.get() / 100f + controlsKick) else 0f

    /** Крен считает сервер (физика A-10, поле [roll]); клиент плавно догоняет синхронизируемое значение по кратчайшей дуге. */
    private fun updateBank() {
        if (level().isClientSide) {
            bank = Mth.wrapDegrees(bank + Mth.wrapDegrees(entityData.get(BANK) - bank) * BANK_CLIENT_SMOOTHING)
            return
        }
        bank = bodyRoll
        entityData.set(BANK, bodyRoll)
    }

    /**
     * Рули следуют за вводом оператора (команды рулей синхронизируются в STEERING), поэтому работают и у наблюдателей.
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
        // rotLerp: угол курса переходит через ±180 по короткой дуге (обычный lerp разворачивал подвес на весь круг)
        gimbalYaw = Mth.rotLerp(GIMBAL_SMOOTHING, gimbalYaw, entityData.get(CAMERA_YAW))
        gimbalPitch = Mth.lerp(GIMBAL_SMOOTHING, gimbalPitch, entityData.get(CAMERA_PITCH))
    }

    /** Угол подвеса камеры относительно корпуса, градусы: yaw положительный вправо, pitch положительный вниз. */
    fun getGimbalYaw(partialTick: Float): Float = Mth.rotLerp(partialTick, previousGimbalYaw, gimbalYaw)

    fun getGimbalPitch(partialTick: Float): Float = Mth.lerp(partialTick, previousGimbalPitch, gimbalPitch)

    /** Команда курса для руля направления и элевонов: +1 влево, -1 вправо. */
    fun getYawSurface(partialTick: Float): Float =
        (Mth.lerp(partialTick, previousYawSurface, yawSurface) + controlsTwitch(partialTick, 0.0f)).coerceIn(-1f, 1f)

    /** Команда тангажа для элевонов: +1 нос вверх, -1 нос вниз. */
    fun getPitchSurface(partialTick: Float): Float =
        (Mth.lerp(partialTick, previousPitchSurface, pitchSurface) + controlsTwitch(partialTick, 1.7f)).coerceIn(-1f, 1f)

    /** Подёргивание рулей на модели с повреждёнными рулями (визуально: они болтаются, а не держат команду). 0 при целых. */
    private fun controlsTwitch(partialTick: Float, phase: Float): Float {
        if (!areControlsDamaged() || isCrashing()) return 0f
        val t = tickCount + partialTick
        return (kotlin.math.sin(t * 0.9f + phase) * 0.6f + kotlin.math.sin(t * 2.3f + phase * 3f) * 0.4f) * 0.25f
    }

    fun getPropellerAngle(partialTick: Float): Float =
        Mth.rotLerp(partialTick, previousPropellerAngle, propellerAngle)

    /** Обороты двигателя 0..1 для дрожания модели (корень: низкие обороты дрожат заметно, остановленный двигатель почти нет). */
    fun getEngineVibration(): Float = kotlin.math.sqrt(propellerPower.coerceIn(0f, 1f))

    /** Неровность работы двигателя 0..1 (запуск после остановки, остановка, повреждение, падение). */
    fun getEngineRoughness(): Float = engineRough

    fun getBank(partialTick: Float): Float = Mth.rotLerp(partialTick, previousBank, bank)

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
    fun prepareForLaunch(yaw: Float, elevation: Float, powerPercent: Int = 100, startEnergy: Int = Int.MAX_VALUE) {
        // Рычаг мощности продолжается с пусковой: чем выше мощность при взлёте, тем выше скорость полёта
        throttle = (powerPercent / 100.0).coerceIn(THROTTLE_MIN, 1.0)
        // Полный бак на старте
        // Энергия берётся из бака пусковой (её заряжают предметами); по умолчанию бак полный
        energyInitialized = true
        if (hasEnergyStorage()) energy = startEnergy.coerceIn(0, maxEnergy)
        entityData.set(ENGINE_STATE, ENGINE_RUNNING)
        bodyRoll = 0f
        bank = 0f
        previousBank = 0f
        rollDelta = 0f
        stickPitch = 0f
        stickRoll = 0f
        liftBias = 0.0
        crashSpin = 0f
        wingAoa = Double.NaN
        stallRecovery = false
        mouseX = 0f
        mouseY = 0f
        // Разбег заканчивается на установившейся скорости A-10 при этой мощности (в мире: умноженной на speed_scale):
        // аппарат сходит с рельсы сразу на крейсерской скорости, подъёмная сила держит его, а не проваливает вниз
        runTicks = RUN_TICKS
        runAccel = launchSpeed(throttle) / RUN_TICKS
        railReleaseSounded = false
        railStart = position()
        railYaw = yaw
        railElevation = elevation
        railTicks = 0
        yRot = yaw
        yRotO = yaw
        xRot = -elevation
        xRotO = -elevation
        serverYaw = yaw
        serverPitch = -elevation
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

    /**
     * Урон (только сервер) считает база: модификаторы урона техники, здоровье, отметки о попадании. Поверх неё только
     * особый случай с ломом, эффекты попадания и взрыв сразу, а не на следующем тике.
     */
    override fun hurt(source: DamageSource, amount: Float): Boolean {
        if (level().isClientSide || isRemoved || detonated || amount <= 0f || isInvulnerableTo(source)) return false
        // Лом (удар в ближнем бою) ломает аппарат вдвое сильнее обычного урона
        val melee = source.directEntity as? net.minecraft.world.entity.player.Player
        val crowbar = melee != null && melee.mainHandItem.`is`(ModTags.Items.TOOLS_CROWBAR)
        val before = health
        val result = super.hurt(source, if (crowbar) amount * CROWBAR_DAMAGE_MULTIPLIER else amount)
        if (health <= 0f) {
            destroy()
        } else if (health < before) {
            level().playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, 0.4f, 1.8f)
            (level() as? ServerLevel)?.sendParticles(ParticleTypes.CRIT, x, y, z, 6, 0.2, 0.2, 0.2, 0.15)
        }
        return result
    }

    /** Взрыв на месте и удаление сущности (повторный вызов невозможен). База зовёт это и сама, когда здоровье кончилось. */
    override fun destroy() {
        if (detonated || level().isClientSide) return
        detonated = true
        detonate(level(), this, x, y, z, EntityFindUtil.findPlayer(level(), controllerId))
        discard()
    }

    /** Сбит или разбился (удар, вода, столкновение). */
    fun shotDown() = destroy()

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
            processInput(0)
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

    fun acceptInput(playerId: String, keys: Short, pitch: Float, bodyRoll: Float) {
        if (controllerId != playerId) return
        // Рули повреждены: выравнивание принудительно выключено, автопилот не включается, что бы ни прислал клиент
        val damaged = areControlsDamaged()
        autoLevelOff = damaged || (keys.toInt() and 128) != 0
        val autopilot = !damaged && (keys.toInt() and 256) != 0
        if (autopilot && !autopilotOn) {
            // Включение: запоминаем текущие высоту и курс
            holdAltitude = y
            holdYaw = yRot
            autopilotLastY = Double.NaN
        }
        autopilotOn = autopilot
        processInput((keys.toInt() and 127).toShort())
        // С автопилотом мышь двигает камеру, а не рулит
        val hold = autopilot
        stickPitch = if (!hold && pitch.isFinite()) pitch.coerceIn(-1f, 1f) else 0f
        stickRoll = if (!hold && bodyRoll.isFinite()) bodyRoll.coerceIn(-1f, 1f) else 0f
        lastInputTime = level().gameTime
    }

    /** Есть ли нажатая клавиша оператора (базовые поля ввода VehicleEntity). */
    private fun hasKeyInput(): Boolean =
        leftInputDown || rightInputDown || forwardInputDown || backInputDown || upInputDown || downInputDown

    /**
     * Команды автопилота [набор, поворот] от -1 до 1 (набор: плюс = вверх, поворот: плюс = вправо) или null, если он выключен.
     * Высота: ошибка по высоте минус гашение вертикальной скорости. Курс: ошибка по курсу минус гашение текущего крена.
     */
    private fun autopilotCommand(): FloatArray? {
        if (!autopilotOn) {
            autopilotLastY = Double.NaN
            return null
        }
        val climb = altitudeClimbCommand(holdAltitude)
        val turn = headingTurnCommand(holdYaw)
        return floatArrayOf(climb, turn)
    }

    /** Команда набора (-1..1) для удержания высоты [target]: ошибка по высоте минус гашение вертикальной скорости. Звать раз в тик. */
    private fun altitudeClimbCommand(target: Double): Float {
        val vy = if (autopilotLastY.isNaN()) 0.0 else y - autopilotLastY
        autopilotLastY = y
        return ((target - y) * AUTOPILOT_ALT_GAIN - vy * AUTOPILOT_VY_DAMP).coerceIn(-1.0, 1.0).toFloat()
    }

    /** Команда поворота (-1..1, плюс = вправо) на курс [heading]: ошибка по курсу минус гашение текущего крена. */
    private fun headingTurnCommand(heading: Float): Float =
        (Mth.wrapDegrees(heading - yRot) * AUTOPILOT_YAW_GAIN - Mth.wrapDegrees(bodyRoll) / EASY_MAX_BANK * AUTOPILOT_ROLL_DAMP)
            .coerceIn(-1f, 1f)

    fun clearInput() {
        // Сбрасывается только ручной ввод: выравнивание и автопилот остаются
        processInput(0)
        stickPitch = 0f
        stickRoll = 0f
        mouseX = 0f
        mouseY = 0f
    }

    override fun registerControllers(data: AnimatableManager.ControllerRegistrar) {
        // Выбор анимации по синхронизируемому состоянию, поэтому одинаково работает на клиенте оператора и наблюдателей.
        // Переход в 6 тиков смягчает смену поз: взлёт заканчивается в нейтральной позе, падение начинается из любой.
        data.add(AnimationController<WingDroneEntity>(this, "flight", 6) { state ->
            when {
                isCrashing() -> state.setAndContinue(CRASH)
                entityData.get(FLIGHT_TICKS) < TAKEOFF_ANIM_TICKS -> state.setAndContinue(TAKEOFF)
                else -> state.setAndContinue(FLY)
            }
        })
    }

    companion object {
        /**
         * Взрыв «Wing Drone» в точке (сервер): в точности взрыв снаряда РПГ (RpgRocketStandardEntity -> FastThrowableProjectile.buildExplosion).
         * Тот же CustomExplosion.Builder: тип урона CUSTOM_EXPLOSION с виновником [attacker] (оператор), тот же расчёт урона и блоков
         * (в том числе общий конфиг взрывов мода), и тот же набор частиц, звуков и тряски экрана по радиусу (ParticleTool.spawnExplosionParticles).
         * Отличаются только числа: урон и радиус составляют долю explosion_tm62_factor (по умолчанию 0.6) от значений танковой мины ТМ-62 (450 и 13); при факторе 0 берутся explosion_damage и explosion_radius. Дополнительно ломается куб блоков 5x5x5 (explosion_break_cube). Один взрыв для удара, сбитого
         * аппарата, аппарата на пусковой и сломанной пусковой. [source] нужен взрыву как прямой источник: сам аппарат или пусковая.
         */
        @JvmStatic
        @JvmOverloads
        fun detonate(level: Level, source: Entity, x: Double, y: Double, z: Double, attacker: Entity? = null) {
            if (level.isClientSide) return
            CustomExplosion.Builder(source)
                .attacker(attacker)
                .damage(explosionDamage())
                .radius(explosionRadius().toFloat())
                .position(Vec3(x, y, z))
                .beast(false)
                .destroyBlock(WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get())
                .explode()
            if (WingDroneConfig.EXPLOSION_BREAK_CUBE.get()) breakCubeLikeTm62(level, source, x, y, z, attacker)
            breakMetalBlocks(level, source, x, y, z, attacker)
        }

        /** Урон взрыва: доля explosion_tm62_factor от урона ТМ-62; при факторе 0 берётся explosion_damage. */
        private fun explosionDamage(): Float {
            val f = WingDroneConfig.EXPLOSION_TM62_FACTOR.get()
            return if (f > 0.0)
                (com.atsuishio.superbwarfare.config.server.ExplosionConfig.TM_62_EXPLOSION_DAMAGE.get() * f).toFloat()
            else WingDroneConfig.EXPLOSION_DAMAGE.get().toFloat()
        }

        /** Радиус взрыва: доля explosion_tm62_factor от радиуса ТМ-62; при факторе 0 берётся explosion_radius. */
        private fun explosionRadius(): Double {
            val f = WingDroneConfig.EXPLOSION_TM62_FACTOR.get()
            return if (f > 0.0)
                com.atsuishio.superbwarfare.config.server.ExplosionConfig.TM_62_EXPLOSION_RADIUS.get() * f
            else WingDroneConfig.EXPLOSION_RADIUS.get()
        }

        /**
         * Дополнительный эффект ТМ-62 (Tm62Entity.touchEntity): все разрушаемые блоки (твёрдость не -1) в кубе 5x5x5 вокруг центра
         * ломаются с выпадением предметов. Ломает и сталь, и свинец, и любые твёрдые блоки других модов, без вероятностей.
         */
        private fun breakCubeLikeTm62(level: Level, source: Entity, x: Double, y: Double, z: Double, attacker: Entity?) {
            if (!WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get()) return
            if (!com.atsuishio.superbwarfare.config.server.ExplosionConfig.EXPLOSION_DESTROY.get()) return
            val cube = AABB(Vec3(x, y, z), Vec3(x, y, z)).inflate(2.0)
            for (pos in BlockPos.betweenClosed(
                Mth.floor(cube.minX), Mth.floor(cube.minY), Mth.floor(cube.minZ),
                Mth.floor(cube.maxX), Mth.floor(cube.maxY), Mth.floor(cube.maxZ)
            )) {
                if (!level.isInWorldBounds(pos)) continue
                val state = level.getBlockState(pos)
                if (state.isAir) continue
                if (state.getDestroySpeed(level, pos) < 0f) continue
                level.destroyBlock(pos.immutable(), true, attacker ?: source)
            }
        }

        /**
         * Добавка к взрыву: металлические блоки (звук METAL, COPPER, NETHERITE_BLOCK - железо, свинец, сталь и металл других модов)
         * и блоки из списка explosion_break_blocks конфига (по умолчанию все блоки мода: "superbwarfare:*").
         * Базовый CustomExplosion утраивает им прочность (5 -> 15 при силе взрыва до 16 в самом центре), поэтому они почти не ломались.
         * Здесь они разрушаются в той же сплюснутой области ядра взрыва (0,4 радиуса * 1,2), у края с убывающей вероятностью.
         * Неразрушимые (твёрдость < 0) и твёрже порога конфига не трогаем. Уважаем общий конфиг взрывов мода.
         */
        private fun breakMetalBlocks(level: Level, source: Entity, x: Double, y: Double, z: Double, attacker: Entity?) {
            if (!WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get()) return
            val breakMetal = WingDroneConfig.EXPLOSION_BREAK_METAL.get()
            // Список из конфига: "modid:*" (все блоки мода), "modid:block", "#modid:tag"
            val namespaces = HashSet<String>()
            val ids = HashSet<ResourceLocation>()
            val tags = ArrayList<TagKey<Block>>()
            for (entry in WingDroneConfig.EXPLOSION_BREAK_BLOCKS.get()) {
                val text = (entry as? String)?.trim() ?: continue
                when {
                    text.startsWith("#") -> ResourceLocation.tryParse(text.substring(1))?.let { tags.add(TagKey.create(Registries.BLOCK, it)) }
                    text.endsWith(":*") -> namespaces.add(text.dropLast(2))
                    else -> ResourceLocation.tryParse(text)?.let { ids.add(it) }
                }
            }
            if (!breakMetal && namespaces.isEmpty() && ids.isEmpty() && tags.isEmpty()) return
            if (!com.atsuishio.superbwarfare.config.server.ExplosionConfig.EXPLOSION_DESTROY.get()) return
            val radius = explosionRadius()
            if (radius <= 0.0) return
            val maxHardness = WingDroneConfig.EXPLOSION_METAL_MAX_HARDNESS.get().toFloat()
            val core = 0.4 * radius * 1.2
            val coreSqr = core * core
            val reachXZ = Mth.ceil(core)
            val reachY = Mth.ceil(core / kotlin.math.sqrt(3.0))
            val cx = Mth.floor(x)
            val cy = Mth.floor(y)
            val cz = Mth.floor(z)
            val pos = BlockPos.MutableBlockPos()
            for (bx in cx - reachXZ..cx + reachXZ) {
                for (bz in cz - reachXZ..cz + reachXZ) {
                    for (by in cy - reachY..cy + reachY) {
                        pos.set(bx, by, bz)
                        if (!level.isInWorldBounds(pos)) continue
                        val state = level.getBlockState(pos)
                        if (state.isAir) continue
                        val sound = state.soundType
                        var wanted = breakMetal && (sound === SoundType.METAL || sound === SoundType.COPPER || sound === SoundType.NETHERITE_BLOCK)
                        if (!wanted) {
                            val key = BuiltInRegistries.BLOCK.getKey(state.block)
                            wanted = key.namespace in namespaces || key in ids || tags.any { state.`is`(it) }
                        }
                        if (!wanted) continue
                        val hardness = state.getDestroySpeed(level, pos)
                        if (hardness < 0f || hardness > maxHardness) continue
                        val dx = bx + 0.5 - x
                        val dy = by + 0.5 - y
                        val dz = bz + 0.5 - z
                        val dist = dx * dx + dz * dz + dy * dy * 3.0
                        if (dist > coreSqr) continue
                        val chance = ((1.0 - dist / coreSqr) * 1.6).coerceIn(0.0, 1.0)
                        if (level.random.nextDouble() > chance) continue
                        level.destroyBlock(pos.immutable(), true, attacker ?: source)
                    }
                }
            }
        }

        /** Громкость двигателя: порог, ниже которого звук считается выключенным, и шаги за тик (рост, остановка, потеря связи). */
        private const val ENGINE_FADE_MIN = 0.001f
        private const val ENGINE_FADE_RISE_STEP = 0.15f
        private const val ENGINE_FADE_STALL_STEP = 0.12f
        private const val ENGINE_FADE_CRASH_STEP = 0.05f

        /** Пустой бак: потолок рычага (10%), через сколько тиков двигатель глохнет (2,5 с), скорость винта и громкость звука до остановки. */
        private const val NO_FUEL_MAX_POWER = 0.10
        private const val NO_FUEL_STALL_TICKS = 50
        /** Множитель мощности за тик после остановки двигателя без топлива (раньше 0.97: затухала слишком долго). */
        private const val NO_FUEL_STALL_DECAY = 0.85
        /** Ниже этой мощности без топлива она сбрасывается ровно в 0. */
        private const val NO_FUEL_ZERO_SNAP = 0.02
        private const val NO_FUEL_PROP_FACTOR = 0.6f
        private const val NO_FUEL_ENGINE_FADE = 0.3f

        /** Сколько тиков после потери связи показывается шум, прежде чем монитор отключится (3 с). */
        const val SIGNAL_LOST_SHUTDOWN_TICKS = 60

        // Параметры полёта (аналог EngineInfo у A-10, все множители по умолчанию равны 1) и масштаб скорости: см. WingDroneConfig.
        /**
         * Не настройка, а внутренний переводной коэффициент старых моделей полёта (aero_lift и прежняя, их формулы взяты у A-10 в «единицах самолёта»).
         * У упрощённого полёта (easy_flight) своя скорость в км/ч ([easyTargetSpeed]), от этого коэффициента она не зависит.
         */
        private const val SPEED_SCALE = 0.4
        private val POWER_INCREMENT: Float get() = WingDroneConfig.INCREMENT.get().toFloat()
        private val POWER_DECREMENT: Float get() = WingDroneConfig.DECREMENT.get().toFloat()
        private val PITCH_SPEED: Float get() = WingDroneConfig.PITCH_SPEED.get().toFloat()
        private val YAW_SPEED: Float get() = WingDroneConfig.YAW_SPEED.get().toFloat()
        private val ROLL_SPEED: Float get() = WingDroneConfig.ROLL_SPEED.get().toFloat()
        private val LIFT_SPEED: Double get() = WingDroneConfig.LIFT_SPEED.get()
        private val SPEED_RATE: Double get() = WingDroneConfig.SPEED_RATE.get()
        private val RESISTANCE: Double get() = WingDroneConfig.RESISTANCE.get()

        /** Опорная скорость для скорости разворота («единицы самолёта»): установившаяся на 60% тяги, около 2.4. */
        private const val TURN_REF_SPEED = 2.4

        /**
         * Режим планера без тяги. Тяга (0..1) ниже GLIDE_FULL_THROTTLE плавно включает его, на нуле он полный.
         * GLIDE_DRAG_K: во сколько раз уменьшаются потери скорости за тик; GLIDE_LOSS_MIN: нижняя граница потерь (не ниже 0.03846 = 1 - 1/1.04,
         * иначе скорость росла бы без тяги бесконечно; 0.0397 даёт устойчивое планирование около 7-8:1 с запасом);
         * GLIDE_LIFT_BOOST: множитель подъёмной силы на нулевой тяге.
         */
        private const val GLIDE_FULL_THROTTLE = 0.15
        private const val GLIDE_DRAG_K = 0.7
        private const val GLIDE_LOSS_MIN = 0.0397
        private const val GLIDE_LIFT_BOOST = 2.0

        /** Скорость (единицы самолёта), на которой усиление подъёмной силы планера исчезает, и ширина плавного затухания ниже неё. */
        private const val GLIDE_BOOST_FADE_END = 2.6
        private const val GLIDE_BOOST_FADE_WIDTH = 0.6

        /** Опорная скорость подъёмной силы («единицы самолёта»): на ней квадратичная подъёмная сила равна прежней линейной. */
        private const val LIFT_REF_SPEED = 2.4

        /** Срыв потока: ширина зоны (градусы) от критического угла до полного срыва, остаток подъёмной силы, снижение носа и завал крыла (градусов за тик), доп. сопротивление за тик. */
        private const val STALL_RANGE = 8.0
        private const val STALL_LIFT_MIN = 0.35
        private const val STALL_NOSE_DROP = 1.5f
        private const val STALL_WING_DROP = 1.5f
        private const val STALL_DRAG = 0.015

        /** Срыв включается через столько тиков после схода с рельсы и только выше этой скорости (единицы самолёта). */
        private const val STALL_ARM_TICKS = 10
        private const val STALL_MIN_SPEED = 0.3

        /** Предел крена (градусы) для расчёта индуктивного сопротивления: при 65 градусах n = 2.4, дальше не растёт, чтобы аппарат не вставал на месте. */
        private const val INDUCED_DRAG_MAX_BANK = 65f
        private const val TURN_SCALE_MIN = 0.6f
        private const val TURN_SCALE_MAX = 1.6f

        /** Гравитация модели A-10 (VehicleEntity, «единицы самолёта» за тик). */
        private const val AIRCRAFT_GRAVITY = 0.06

        /** Падение: сопротивление воздуха, предельные крен и разворот (град/тик), время развития вращения, отклик носа. */
        private const val CRASH_DRAG = 0.008
        private const val CRASH_ROLL_RATE = 7f
        private const val CRASH_SPIRAL_RATE = 1.2f
        private const val CRASH_DEVELOP = 4f
        private const val CRASH_NOSE_FOLLOW = 0.06f

        /** Отклик «виртуальной мыши» от клавиш за тик (0..1) и её размах по осям тангажа и курса (как мышь у A-10). */
        private const val KEY_RESPONSE = 0.4f
        /** Задаваемая скорость крена, градусов за тик (8,5; установившаяся около 7,4 = 150 град/с), и доля её набора за тик. */
        private const val ROLL_RATE = 8.5f
        private const val ROLL_RESPONSE = 0.8f
        /** Затухание начального увода рулей за тик (около 3,3 с до 1/e). */
        private const val CONTROLS_KICK_DECAY = 0.985f
        /** Скорость крена зависит от тяги совсем немного: ROLL_THROTTLE_MIN на нулевой тяге до ROLL_THROTTLE_MIN + ROLL_THROTTLE_GAIN на полной (около 1,0 на 50%). */
        private const val ROLL_THROTTLE_MIN = 0.94f
        private const val ROLL_THROTTLE_GAIN = 0.12f
        private const val KEY_PITCH_STICK = 8f
        private const val KEY_YAW_STICK = 1.5f

        /** Угол закрылка (градусы), при котором руль на модели отклонён полностью. */
        private const val SURFACE_FULL_DEFLECTION = 10f

        /** Координированный вираж: g в м/с^2, тиков в секунде, предел перегрузки (3 = tg 70,5 градуса), минимальная скорость в формуле, м/с. */
        private const val GRAVITY_MS2 = 9.81
        private const val TICKS_PER_SECOND = 20.0
        private const val MAX_LOAD_FACTOR = 3.0
        private const val MIN_TURN_SPEED = 8.0

        /*
         * Модель aero_lift. Скорости в «единицах самолёта» (единица = 8 м/с, см. SPEED_SCALE), углы траектории в радианах,
         * углы атаки в градусах, силы в долях веса.
         */
        private const val STALL_SPEED = 1.44 // 11,5 м/с в горизонтальном полёте
        private const val GLIDE_SPEED = 1.8 // скорость наивыгоднейшего планирования, 14,4 м/с
        private const val BEST_GLIDE_RATIO = 8.0
        private const val MAX_THRUST = 0.243 * AIRCRAFT_GRAVITY // при 60% тяги горизонтальный полёт около 19 м/с
        private const val OVERSPEED_START = 2.8
        private const val OVERSPEED_DRAG = 0.015
        private const val ZERO_LIFT_AOA = -4.0
        private const val MIN_AOA = -14.0
        private const val AOA_RESPONSE = 0.25
        private const val PULL_LOAD = 1.5
        private const val PUSH_LOAD = 1.2
        private const val STALL_WARN_AOA = 3.0
        private const val STALL_WARN_SPEED = 1.1
        private const val AUTO_LEVEL_ANGLE = 0.35 // 20 градусов
        private const val MAX_PATH_ANGLE = 1.22 // 70 градусов

        /** Упрощённый полёт: пределы крена и тангажа (градусы), разворот (градусов за тик), отклик за тик. */
        private const val EASY_MAX_BANK = 25f
        /** Автопилот: усиление по высоте (на блок ошибки), гашение вертикальной скорости, усиление по курсу (на градус), гашение крена. */
        private const val AUTOPILOT_ALT_GAIN = 0.04
        private const val AUTOPILOT_VY_DAMP = 0.8
        private const val AUTOPILOT_YAW_GAIN = 0.05f
        private const val AUTOPILOT_ROLL_DAMP = 0.6f
        /** Угол носа при полном отклонении ручки с включённым выравниванием (градусы). */
        private const val EASY_MAX_PITCH = 30f
        /** Скорость изменения тангажа при полном отклонении ручки (градусов за тик) и предел угла носа. */
        private const val EASY_PITCH_RATE = 1.5f
        private const val EASY_PITCH_LIMIT = 75f
        private const val EASY_TURN_RATE = 2f
        private const val EASY_RESPONSE = 0.15f
        private const val EASY_ROLL_RESPONSE = 0.06f
        private const val EASY_CLIMB_TICKS = 40
        private const val EASY_CLIMB_ANGLE = 12f
        /** Скорость упрощённого полёта, км/ч: минимум на пороге низкой мощности, максимум на 100% мощности. */
        private const val EASY_MIN_SPEED_KMH = 34.0
        private const val EASY_MAX_SPEED_KMH = 113.0
        /** Км/ч на один блок за тик (20 тиков * 3,6), как считает HUD. */
        private const val KMH_PER_BLOCK_TICK = 72.0
        /** Сколько тиков после схода с рельсы система низкой мощности не действует. */
        private const val LOW_POWER_ARM_TICKS = 20
        /** Мощность после перезапуска двигателя, остановленного из-за низкой мощности. */
        private const val LOW_POWER_RESTART_THROTTLE = 0.25
        /** Работа стартёра при перезапуске, тиков (1,2 с), и прирост мощности за тик после запуска (0,16 в секунду). */
        private const val RESTART_STARTER_TICKS = 24
        private const val RESTART_RAMP_STEP = 0.008
        private const val ENGINE_FADE_RESTART_RISE_STEP = 0.04f
        private const val EASY_EMPTY_SINK = 0.25
        /** Двигатель заглох без топлива (упрощённый полёт): скорость планирования, км/ч, и как быстро к ней идёт скорость. */
        private const val EASY_NOFUEL_SPEED_KMH = 15.0
        private const val EASY_NOFUEL_SPEED_RESPONSE = 0.08
        /** Нос уходит вниз на столько градусов за тик, до предела EASY_NOFUEL_MAX_DIVE (ручка на себя 1,5 град./тик ему противодействует). */
        private const val EASY_NOFUEL_NOSE_DOWN = 0.35f
        private const val EASY_NOFUEL_MAX_DIVE = 40f
        /** Снижение = EASY_EMPTY_SINK * (START + до EXTRA за RAMP тиков): сразу больше подъёма от носа вверх на 15 км/ч, затем растёт. */
        private const val EASY_NOFUEL_SINK_START = 2.0
        private const val EASY_NOFUEL_SINK_EXTRA = 1.5
        private const val EASY_NOFUEL_SINK_RAMP_TICKS = 40.0
        private const val NO_FUEL_STALLED_MAX_TICKS = 1000
        private const val EASY_FUEL_FACTOR = 1.5

        /** Предельная мощность: 100%. */
        private const val MAX_POWER = 1.0

        /** Доля расхождения с крена сервера, которую клиент выбирает за тик. */
        private const val BANK_CLIENT_SMOOTHING = 0.6f
        private const val PROPELLER_STEP = 120f

        /**
         * Установившаяся скорость A-10 на постоянной тяге [power] в прямолинейном полёте («единицы самолёта»: умножьте на speed_scale
         * для мира). Те же формулы, что в tickFlight: выравнивание по носу, сопротивление, тяга.
         */
        @JvmStatic
        fun equilibriumSpeed(throttle: Double): Double {
            if (WingDroneConfig.AERO_LIFT.get()) return aeroEquilibriumSpeed(throttle)
            val resistance = WingDroneConfig.RESISTANCE.get()
            val rate = WingDroneConfig.SPEED_RATE.get()
            var v = 0.0
            repeat(800) {
                val drag = (0.96 - 0.0017 * resistance * v * v).coerceIn(0.01, 0.99)
                v = (v + 0.04 * v) * drag + 0.047 * throttle * rate
            }
            return v
        }

        /**
         * Установившаяся скорость горизонтального полёта в модели aero_lift (подъёмная сила равна весу, тяга равна сопротивлению).
         * Те же формулы, что в tickAero: параболическая поляра и сопротивление на большой скорости. Если тяги не хватает даже на
         * наивыгоднейшей скорости, возвращается она (аппарат дальше планирует и снижается).
         */
        private fun aeroEquilibriumSpeed(throttle: Double): Double {
            val resistance = WingDroneConfig.RESISTANCE.get()
            val thrust = MAX_THRUST * throttle * WingDroneConfig.SPEED_RATE.get()
            fun drag(v: Double): Double {
                val ratio = v / GLIDE_SPEED
                val overspeed = max(v - OVERSPEED_START, 0.0)
                return (AIRCRAFT_GRAVITY / (2.0 * BEST_GLIDE_RATIO) * (ratio * ratio + 1.0 / (ratio * ratio)) +
                        OVERSPEED_DRAG * overspeed * overspeed) * resistance
            }
            if (drag(GLIDE_SPEED) > thrust) return max(GLIDE_SPEED, STALL_SPEED)
            var low = GLIDE_SPEED
            var high = 20.0
            repeat(60) {
                val mid = (low + high) / 2.0
                if (drag(mid) > thrust) high = mid else low = mid
            }
            return low
        }

        /** Скорость схода с рельсы в мире (блоков за тик) при тяге [power]. */
        @JvmStatic
        fun launchSpeed(throttle: Double): Double = equilibriumSpeed(throttle) * SPEED_SCALE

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

        /** Сколько тиков после схода с рельсы столкновения не приводят к взрыву. */
        private const val COLLISION_GRACE_TICKS = 8

        /** Точная коллизия: шаг проверки пути (блоков), запас на касание, радиус модели от центра вращения с запасом, порог для двух аппаратов. */
        private const val COLLISION_STEP = 0.15
        private const val COLLISION_MARGIN = 0.03
        private const val COLLISION_RADIUS = 1.8

        /** Высота центра вращения модели над началом сущности (то же, что WingDroneCameraClient.MODEL_CENTER_Y; клиентский объект на сервере не трогаем). */
        private const val COLLISION_CENTER_Y = 0.9
        private const val COLLISION_DRONE_RANGE_SQR = 4.0 * 4.0
        private const val COLLISION_DRONE_DIST_SQR = 0.2 * 0.2

        /**
         * Точки формы модели в блоках от центра вращения, тройками (влево, вверх, вперёд). Снято с кубов geo/wing_drone.geo.json
         * (кости body, engine body, propeller, обе плоскости крыла, элевоны, рули, подвес камеры, крепление): куб заполнен решёткой
         * с шагом до 5 px, затем точки слиты в ячейки 4 px; масштаб 0,0375 блока на пиксель (кость geran 0,5 * MODEL_SCALE 1,2 / 16),
         * центр вращения: пивот geran (0, 12, 0), см. WingDroneRenderer. При смене модели набор нужно пересчитать.
         */
        private val COLLISION_POINTS = floatArrayOf(
            -0.9f, 0.0f, 0.0f, -0.75f, -0.3f, -1.05f, -0.75f, -0.3f, -1.2f, -0.75f, -0.15f, -0.75f, -0.75f, -0.15f, -0.9f, -0.75f, -0.15f, -1.05f, -0.75f, -0.15f, -1.2f, -0.75f, 0.0f, 0.0f, -0.75f, 0.0f, -0.45f, -0.75f, 0.0f, -0.6f, -0.75f, 0.0f, -0.75f, -0.75f, 0.0f, -0.9f, -0.75f, 0.0f, -1.05f, -0.75f, 0.0f, -1.2f, -0.75f, 0.15f, -0.75f, -0.75f, 0.15f, -0.9f, -0.75f, 0.15f, -1.05f, -0.75f, 0.15f, -1.2f, -0.75f, 0.3f, -1.05f, -0.75f, 0.3f, -1.2f, -0.6f, 0.0f, 0.0f, -0.6f, 0.0f, -0.15f, -0.6f, 0.0f, -0.3f, -0.6f, 0.0f, -0.45f, -0.6f, 0.0f, -0.6f, -0.6f, 0.0f, -0.75f, -0.6f, 0.0f, -0.9f, -0.6f, 0.0f, -1.05f, -0.6f, 0.0f, -1.2f, -0.45f, 0.0f, 0.0f, -0.45f, 0.0f, -0.15f, -0.45f, 0.0f, -0.3f, -0.45f, 0.0f, -0.45f, -0.45f, 0.0f, -0.6f, -0.45f, 0.0f, -0.75f, -0.45f, 0.0f, -0.9f, -0.45f, 0.0f, -1.05f, -0.45f, 0.0f, -1.2f, -0.3f, 0.0f, 0.15f, -0.3f, 0.0f, 0.0f, -0.3f, 0.0f, -0.15f, -0.3f, 0.0f, -0.3f, -0.3f, 0.0f, -0.45f, -0.3f, 0.0f, -0.6f, -0.3f, 0.0f, -0.75f, -0.3f, 0.0f, -0.9f, -0.3f, 0.0f, -1.05f, -0.3f, 0.0f, -1.2f, -0.15f, 0.0f, 0.9f, -0.15f, 0.0f, 0.6f, -0.15f, 0.0f, 0.45f, -0.15f, 0.0f, 0.3f, -0.15f, 0.0f, 0.15f, -0.15f, 0.0f, 0.0f, -0.15f, 0.0f, -0.15f, -0.15f, 0.0f, -0.3f, -0.15f, 0.0f, -0.45f, -0.15f, 0.0f, -0.6f, -0.15f, 0.0f, -0.75f, -0.15f, 0.0f, -0.9f, -0.15f, 0.0f, -1.05f, -0.15f, 0.0f, -1.2f, 0.0f, -0.3f, -1.35f, 0.0f, -0.15f, 0.9f, 0.0f, -0.15f, 0.15f, 0.0f, -0.15f, 0.0f, 0.0f, -0.15f, -0.3f, 0.0f, -0.15f, -0.45f, 0.0f, -0.15f, -0.6f, 0.0f, -0.15f, -1.35f, 0.0f, 0.0f, 1.2f, 0.0f, 0.0f, 1.05f, 0.0f, 0.0f, 0.9f, 0.0f, 0.0f, 0.6f, 0.0f, 0.0f, 0.45f, 0.0f, 0.0f, 0.3f, 0.0f, 0.0f, 0.15f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -0.15f, 0.0f, 0.0f, -0.3f, 0.0f, 0.0f, -0.45f, 0.0f, 0.0f, -0.75f, 0.0f, 0.0f, -0.9f, 0.0f, 0.0f, -1.05f, 0.0f, 0.0f, -1.2f, 0.0f, 0.0f, -1.35f, 0.0f, 0.0f, -1.5f, 0.0f, 0.15f, 0.9f, 0.0f, 0.15f, 0.75f, 0.0f, 0.15f, 0.6f, 0.0f, 0.15f, 0.45f, 0.0f, 0.15f, 0.3f, 0.0f, 0.15f, 0.15f, 0.0f, 0.15f, 0.0f, 0.0f, 0.15f, -0.15f, 0.0f, 0.15f, -0.3f, 0.0f, 0.15f, -0.45f, 0.0f, 0.15f, -0.6f, 0.0f, 0.15f, -0.75f, 0.0f, 0.15f, -0.9f, 0.0f, 0.15f, -1.05f, 0.0f, 0.15f, -1.2f, 0.0f, 0.15f, -1.35f, 0.0f, 0.3f, -1.35f, 0.15f, 0.0f, 0.9f, 0.15f, 0.0f, 0.6f, 0.15f, 0.0f, 0.45f, 0.15f, 0.0f, 0.3f, 0.15f, 0.0f, 0.15f, 0.15f, 0.0f, 0.0f, 0.15f, 0.0f, -0.15f, 0.15f, 0.0f, -0.3f, 0.15f, 0.0f, -0.45f, 0.15f, 0.0f, -0.6f, 0.15f, 0.0f, -0.75f, 0.15f, 0.0f, -0.9f, 0.15f, 0.0f, -1.05f, 0.15f, 0.0f, -1.2f, 0.3f, 0.0f, 0.15f, 0.3f, 0.0f, 0.0f, 0.3f, 0.0f, -0.15f, 0.3f, 0.0f, -0.3f, 0.3f, 0.0f, -0.45f, 0.3f, 0.0f, -0.6f, 0.3f, 0.0f, -0.75f, 0.3f, 0.0f, -0.9f, 0.3f, 0.0f, -1.05f, 0.3f, 0.0f, -1.2f, 0.45f, 0.0f, 0.0f, 0.45f, 0.0f, -0.15f, 0.45f, 0.0f, -0.3f, 0.45f, 0.0f, -0.45f, 0.45f, 0.0f, -0.6f, 0.45f, 0.0f, -0.75f, 0.45f, 0.0f, -0.9f, 0.45f, 0.0f, -1.05f, 0.45f, 0.0f, -1.2f, 0.6f, 0.0f, 0.0f, 0.6f, 0.0f, -0.15f, 0.6f, 0.0f, -0.3f, 0.6f, 0.0f, -0.45f, 0.6f, 0.0f, -0.6f, 0.6f, 0.0f, -0.75f, 0.6f, 0.0f, -0.9f, 0.6f, 0.0f, -1.05f, 0.6f, 0.0f, -1.2f, 0.75f, -0.3f, -1.05f, 0.75f, -0.3f, -1.2f, 0.75f, -0.15f, -0.75f, 0.75f, -0.15f, -0.9f, 0.75f, -0.15f, -1.05f, 0.75f, -0.15f, -1.2f, 0.75f, 0.0f, 0.0f, 0.75f, 0.0f, -0.45f, 0.75f, 0.0f, -0.6f, 0.75f, 0.0f, -0.75f, 0.75f, 0.0f, -0.9f, 0.75f, 0.0f, -1.05f, 0.75f, 0.0f, -1.2f, 0.75f, 0.15f, -0.75f, 0.75f, 0.15f, -0.9f, 0.75f, 0.15f, -1.05f, 0.75f, 0.15f, -1.2f, 0.75f, 0.3f, -1.05f, 0.75f, 0.3f, -1.2f, 0.9f, 0.0f, 0.0f
        )

        /** Через сколько тиков без пакетов с монитора ввод считается отпущенным (клиент шлёт раз в 5 тиков). */
        private const val INPUT_TIMEOUT_TICKS = 20L

        private val FLY = RawAnimation.begin().thenLoop("animation.wing_drone.fly")

        /**
         * Взлёт: 1,4 с на месте (дрожь на рельсе, отделение, упругий изгиб крыльев), потом обычный полёт.
         * Пока FLIGHT_TICKS меньше [TAKEOFF_ANIM_TICKS] (рельса и время после неё), играет она.
         * Порог равен длине анимации (1,4 с = 28 тиков): она заканчивается в нейтральной позе и сама переходит в fly,
         * поэтому переключение контроллера на FLY не даёт рывка. Раньше порог был 20 тиков, и контроллер переключался
         * в середине взлёта (корпус ещё наклонён, крылья отклонены) с переходом в 6 тиков.
         */
        private val TAKEOFF = RawAnimation.begin()
            .thenPlay("animation.wing_drone.takeoff")
            .thenLoop("animation.wing_drone.fly")
        private const val TAKEOFF_ANIM_TICKS = 28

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

        /** Повреждение для клиента (HUD, дым): 0 цел, 1 двигатель повреждён, 2 подбит (падает). Пороги берёт сервер из конфига. */
        @JvmField
        val DAMAGE_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Рули повреждены: для HUD и эффектов на клиенте. Порог берёт сервер из конфига. */
        @JvmField
        val CONTROLS_DAMAGED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.BOOLEAN)

        /** Низкая мощность для клиента (HUD, зуммер): 0 норма, 1 предупреждение, 2 аппарат падает из-за неё. */
        @JvmField
        val LOW_POWER_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Команды рулей (тангаж и крен, упакованы packSurfaces) для анимации рулей. Клавиши оператора сюда не входят: они в базовых полях ввода. */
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
        /** Глубина аэродинамического срыва для клиента, проценты 0..100 (0 = срыва нет). */
        @JvmField
        val STALL_STATE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val STALL_NEAR: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.BOOLEAN)

        /** Скорость срыва при текущей перегрузке, дециметры в секунду. */
        @JvmField
        val STALL_SPEED_DMS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Перегрузка (подъёмная сила в долях веса), в десятых. */
        @JvmField
        val LOAD_TENTHS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val ENGINE_POWER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Ёмкость бака (MaxEnergy из wing_drone.json): 0 означает, что топливо отключено. Пусковая берёт её для зарядки предметами. */
        @JvmStatic
        fun tankCapacity(level: Level): Int {
            val probe = ModEntities.WING_DRONE.get().create(level) ?: return 0
            return if (probe.hasEnergyStorage()) probe.maxEnergy else 0
        }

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

        /** На сколько тиков вперёд по скорости выставляются билеты чанков (при ~1,2 блока в тик это около 12 блоков). */
        private const val AHEAD_TICKS = 10.0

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

        /** Свободен ли объём [box] от блоков (листва по конфигу); сущности не учитываются, как и при полёте аппарата. */
        @JvmStatic
        fun isVolumeFreeOfBlocks(level: Level, entity: Entity, box: AABB): Boolean {
            val boxShape = Shapes.create(box)
            return collectSolidShapes(level, entity, box).none { Shapes.joinIsNotEmpty(it, boxShape, net.minecraft.world.phys.shapes.BooleanOp.AND) }
        }

        /** Потолок высоты для HUD (Y, 0 = без ограничения); сервер берёт из конфига. */
        @JvmField
        val MAX_ALTITUDE: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** За сколько блоков до потолка начинается предупреждение о потере сигнала. */
        const val ALTITUDE_WARNING_MARGIN = 20

        @JvmStatic
        fun controlRange(viewDistanceChunks: Int): Double =
            ((viewDistanceChunks - 1) * 16.0).coerceAtLeast(48.0)

        @JvmField
        val LAUNCH_POS: EntityDataAccessor<Optional<BlockPos>> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.OPTIONAL_BLOCK_POS)
    }
}
