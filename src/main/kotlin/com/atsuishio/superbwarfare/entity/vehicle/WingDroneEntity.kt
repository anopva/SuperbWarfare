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
import com.atsuishio.superbwarfare.init.ModBlocks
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

    /** Сервер: позиции аппарата за последние тики, самая новая первой (компенсация задержки при попадании пуль, см. lagCompensatedBox). */
    private val positionHistory = kotlin.collections.ArrayDeque<Vec3>()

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
    /** Оси виртуального джойстика от мыши оператора, -1..1 (плюс: нос вниз / крен вправо). */
    private var stickPitch = 0f
    private var stickRoll = 0f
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
    private var lastWingFlags = 0
    private var controllerId: String = "none"
    private var lastInputTime = 0L

    /** Клиент: ближний цикл двигателя (WingDroneSmoothEngineSoundInstance); тип Any, чтобы сервер не грузил клиентский класс. */
    @JvmField var nearEngineSound: Any? = null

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

    /** Сервер: рычаг мощности (Ctrl) был нажат в прошлом тике: нужен для определения самого нажатия. */
    private var prevUpInputDown = false

    /** Сервер: сколько тиков осталось до того, как двигатель, запустившийся с дефектом, заглохнет (0 = не глохнет). */
    private var pendingStallTicks = 0

    /** Клиент и сервер: после запуска громкость цикла двигателя нарастает медленно, а не за 7 тиков. */
    private var slowFadeIn = false
    private var fadeLastState = 0


    /** Урон, накопленный каждым узлом (по порядку WingDroneHitZones.Node). Только сервер. */
    private val nodeDamage = FloatArray(WingDroneHitZones.Node.values().size)

    /** Повреждённый двигатель: тиков до следующего приступа кашля и сколько ещё длится текущий. Только сервер. */
    private var coughWait = 0
    private var coughTicks = 0

    /** Повреждённая антенна: текущий предел связи в блоках (0, пока антенна цела). Только сервер. */
    private var antennaRange = 0.0

    /** Где стоял оператор в момент повреждения антенны: от этой точки считается предел связи. */
    private var antennaAnchorX = 0.0
    private var antennaAnchorZ = 0.0

    /** Нагрев двигателя 0..1 и перегрет ли он (снимается, когда остынет до [HEAT_RECOVERED]). Только сервер. */
    private var engineHeat = 0.0
    private var overheated = false

    /** Рабочая температура двигателя в °C без учёта перегрева (NaN = ещё не задана). Только для прибора, на полёт не влияет. */
    private var engineTemp = Double.NaN

    /** Начальный увод в момент повреждения крыла (доля полного крена со знаком, плавно затухает до постоянного увода). Только сервер. */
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

    /** Приборы срыва и перегрузки для клиента (в упрощённом полёте всегда нули): близость срыва, скорость срыва (м/с, 0 = нет данных) и перегрузка. */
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
        entityData.define(NODE_FLAGS, 0)
        entityData.define(ENGINE_COUGH, false)
        entityData.define(ENGINE_HEAT, 0)
        entityData.define(ENGINE_TEMP, TEMP_AT_LAUNCH.toInt())
        entityData.define(ENGINE_OVERHEAT, false)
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
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        // База сохраняет здоровье (Health), Override/SkinId, последнего атаковавшего и остальные свои данные, как у FPV
        super.addAdditionalSaveData(tag)
        tag.putInt("FlightTicks", flightTicks)
        // Ключ Power занят базой (float, звук двигателя), поэтому тяга хранится под своим именем
        tag.putDouble("WingThrottle", throttle)
        tag.putFloat("Roll", bodyRoll)
        tag.putFloat("DestroyRot", crashSpin)
        tag.putFloat("PropellerAngle", propellerAngle)
        tag.putString("Controller", controllerId)
        tag.putInt("NoSignalTicks", noSignalTicks)
        tag.putBoolean("EverConnected", everConnected)
        tag.putBoolean("EverViewed", everViewed)
        tag.putInt("MonitorOffTicks", monitorOffTicks)
        tag.putBoolean("SignalLost", signalLost)
        tag.putBoolean("LowPowerFall", lowPowerFalling)
        tag.putInt("RailTicks", railTicks)
        tag.putInt("RunTicks", runTicks)
        tag.putDouble("RunAccel", runAccel)
        tag.putBoolean("RailReleaseSounded", railReleaseSounded)
        tag.putDouble("RailStartX", railStart.x)
        tag.putDouble("RailStartY", railStart.y)
        tag.putDouble("RailStartZ", railStart.z)
        tag.putFloat("RailYaw", railYaw)
        tag.putFloat("RailElevation", railElevation)
        for (node in WingDroneHitZones.Node.values()) tag.putFloat("Damage_" + node.name, nodeDamage[node.ordinal])
        tag.putDouble("AntennaRange", antennaRange)
        tag.putDouble("AntennaAnchorX", antennaAnchorX)
        tag.putDouble("AntennaAnchorZ", antennaAnchorZ)
        tag.putDouble("EngineHeat", engineHeat)
        if (!engineTemp.isNaN()) tag.putDouble("EngineTemp", engineTemp)
        tag.putBoolean("Overheated", overheated)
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
        if (tag.contains("PropellerAngle")) propellerAngle = tag.getFloat("PropellerAngle")
        bank = bodyRoll
        if (tag.contains("Controller")) controllerId = tag.getString("Controller")
        noSignalTicks = tag.getInt("NoSignalTicks")
        everConnected = tag.getBoolean("EverConnected")
        everViewed = tag.getBoolean("EverViewed")
        monitorOffTicks = tag.getInt("MonitorOffTicks")
        signalLost = tag.getBoolean("SignalLost")
        lowPowerFalling = tag.getBoolean("LowPowerFall")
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
        for (node in WingDroneHitZones.Node.values()) nodeDamage[node.ordinal] = tag.getFloat("Damage_" + node.name)
        // Без начального увода при загрузке: он уже был в момент повреждения
        entityData.set(NODE_FLAGS, nodeFlags())
        antennaRange = tag.getDouble("AntennaRange")
        antennaAnchorX = tag.getDouble("AntennaAnchorX")
        antennaAnchorZ = tag.getDouble("AntennaAnchorZ")
        engineHeat = tag.getDouble("EngineHeat")
        if (tag.contains("EngineTemp")) engineTemp = tag.getDouble("EngineTemp")
        overheated = tag.getBoolean("Overheated")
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

    /** Целевая мощность винта 0..1: к ней плавно идёт propellerPower (клиент и сервер считают одинаково). */
    private fun propellerTarget(): Float {
        return when (entityData.get(ENGINE_STATE)) {
            // Заглох: винт выбегает по инерции (propellerPower плавно идёт к нулю) и останавливается
            ENGINE_STALLED -> 0f
            ENGINE_RESTARTING -> 0.4f
            // Работающий двигатель: чем меньше мощность (рычаг), тем медленнее винт; на рельсе та же шкала, что на пусковой.
            // Пустой бак: винт еле крутится и подёргивается (двигатель кашляет перед остановкой)
            else -> {
                val base = WingDroneLauncherEntity.propellerSpeedFactor(entityData.get(ENGINE_POWER))
                if (isEngineChoking()) base * NO_FUEL_PROP_FACTOR * (0.7f + 0.3f * Mth.sin(tickCount * 0.8f)) else base
            }
        }
    }

    /** Обороты винта, % (0..100), для индикатора оборотов в HUD. */
    fun getRpmPercent(): Int = Math.round(propellerPower.coerceIn(0f, 1f) * 100f)

    /** Целевые обороты, %: к ним растёт или падает getRpmPercent(). */
    fun getRpmTargetPercent(): Int = Math.round(propellerTarget().coerceIn(0f, 1f) * 100f)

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
        val enginePower = propellerTarget()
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
            isEngineChoking() -> 0.6f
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
            WingDroneEngineSoundClient.tickNear(this)
            val engineState = entityData.get(ENGINE_STATE)
            if (engineState != lastEngineState) {
                WingDroneStallClient.onStateChange(this, lastEngineState, engineState)
                lastEngineState = engineState
            }
            // Повреждённое крыло: в момент повреждения хруст и всплеск дыма, дальше дымок из повреждённого крыла
            val wingFlags = entityData.get(NODE_FLAGS) and (FLAG_LEFT_WING or FLAG_RIGHT_WING)
            if (wingFlags and lastWingFlags.inv() != 0) onControlsDamagedClient()
            lastWingFlags = wingFlags
            if (wingFlags != 0 && !isCrashing()) spawnWingSmoke()
            // Повреждённый двигатель: те же дым и огонь, что при падении, но из двигателя (обычный выхлоп не нужен)
            when {
                isCrashing() -> spawnCrashSmoke(position())
                isEngineDamaged() -> spawnCrashSmoke(getExhaustMuzzle())
                isOverheated() -> spawnOverheatSmoke(getExhaustMuzzle())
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
            if (railTicks < runTicks) {
                val start = position()
                tickRail()
                findImpact(start, position(), includeBlocks = false, netsOnly = true)
            } else tickFlight()
        } finally {
            flightMove = false
        }
        if (isRemoved) return
        // Точный курс и тангаж для клиентов: пакет движения квантует углы до 360/256 = 1,4 градуса, из-за чего бортовая камера и
        // модель вращались бы ступеньками. Базовые serverYaw/serverPitch синхронизируются точно, а клиент сглаживает их сам
        // (VehicleEntity.handleClientSync, как у FPV).
        serverYaw = yRot
        serverPitch = xRot
        recordPositionHistory()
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

    /**
     * Клиент: пакет перемещения передаёт базе позицию, а вместе с ней свой угол (квантованный; у пакетов только с позицией это
     * вообще текущий угол клиента), и база записывает его в serverYaw/serverPitch, затирая точную цель. Для аппарата цель
     * углов всегда точная синхронизируемая (пишется в конце travel()), поэтому после вызова базы возвращаем её.
     */
    override fun lerpTo(
        x: Double, y: Double, z: Double, yaw: Float, pitch: Float, interpolationSteps: Int, interpolate: Boolean
    ) {
        val preciseYaw = serverYaw
        val precisePitch = serverPitch
        super.lerpTo(x, y, z, yaw, pitch, interpolationSteps, interpolate)
        serverYaw = preciseYaw
        serverPitch = precisePitch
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
     * Базовый звук двигателя (VehicleSoundInstance.EngineSound) заглушён: на высокой скорости его доплер дёргал тон.
     * Ближний цикл играет WingDroneSmoothEngineSoundInstance (громкость [WingDroneEngineSoundClient.nearVolume]).
     */
    override fun getEngineSoundVolume(): Float = 0f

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

    /** Рычаг мощности 0..1 (из синхронизируемого ENGINE_POWER, поэтому одинаков на клиенте и сервере). */
    fun getEngineThrottle(): Float = (entityData.get(ENGINE_POWER) / 100f).coerceIn(0f, 1f)

    /** Громкость двигателя 0..1: 1 работает, 0 заглох или связи нет (клиент и сервер). */
    fun getEngineFade(): Float = engineFade

    /** Идёт плавный вход цикла двигателя после перезапуска (кроссфейд со звуком запуска). */
    fun isRestartFadeIn(): Boolean = slowFadeIn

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
            isEngineChoking() -> engineFade + (NO_FUEL_ENGINE_FADE - engineFade) * 0.2f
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
        // Как у FPV тон ведёт «мощность» (рычаг), а не мгновенная скорость: скорость в полёте скачет (пикирование, крен, порывы), рычаг меняется плавно.
        // 0,78 на малом газу .. 1,18 на полном, скорость добавляет не больше 0,07.
        val speedPitch = Mth.clamp(0.78f + getEngineThrottle() * 0.40f + deltaMovement.length().toFloat() * 0.05f, 0.78f, 1.25f)
        val running = if (speedPitch <= 1f) (speedPitch - 0.6f) / 0.4f else speedPitch
        val target = when (entityData.get(ENGINE_STATE)) {
            ENGINE_STALLED -> 0f
            ENGINE_RESTARTING -> 0.5f
            else -> if (isEngineChoking()) 0.2f else running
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

    /** Клиент: момент повреждения рулей. Металлический хруст рядом с аппаратом и всплеск дыма из повреждённых крыльев. */
    private fun onControlsDamagedClient() {
        val random = level().random
        level().playLocalSound(x, y, z, SoundEvents.SHIELD_BREAK, SoundSource.NEUTRAL, 1.2f, 0.7f, false)
        for (side in damagedWingSides()) {
            val at = wingSmokePoint(side)
            repeat(7) {
                level().addParticle(
                    ParticleTypes.LARGE_SMOKE,
                    at.x + (random.nextDouble() - 0.5) * 0.3, at.y + (random.nextDouble() - 0.5) * 0.15, at.z + (random.nextDouble() - 0.5) * 0.3,
                    (random.nextDouble() - 0.5) * 0.04, 0.02 + random.nextDouble() * 0.03, (random.nextDouble() - 0.5) * 0.04
                )
            }
        }
    }

    /** Стороны повреждённых крыльев: +1 правое, -1 левое. */
    private fun damagedWingSides(): List<Double> {
        val sides = ArrayList<Double>(2)
        if (isRightWingDamaged()) sides.add(1.0)
        if (isLeftWingDamaged()) sides.add(-1.0)
        return sides
    }

    /** Точка на крыле, из которой идёт дым. side: +1 правое, -1 левое. */
    private fun wingSmokePoint(side: Double): Vec3 {
        val yaw = Math.toRadians(yRot.toDouble())
        // Вправо относительно носа (горизонтально): для yRot = 0 нос смотрит на +Z, право на -X
        return Vec3(x - cos(yaw) * 0.7 * side, y + 0.05, z - sin(yaw) * 0.7 * side)
    }

    /** Клиент: дымок, тянущийся из каждого повреждённого крыла (как дым повреждённого двигателя, но без огня). */
    private fun spawnWingSmoke() {
        if (tickCount % 2 != 0) return
        val random = level().random
        for (side in damagedWingSides()) {
            val at = wingSmokePoint(side)
            level().addParticle(
                ParticleTypes.LARGE_SMOKE,
                at.x + (random.nextDouble() - 0.5) * 0.15, at.y + 0.05, at.z + (random.nextDouble() - 0.5) * 0.15,
                0.0, 0.02, 0.0
            )
        }
    }

    /** Перегретый двигатель: редкий дым без огня (у повреждённого дым гуще и с пламенем). */
    private fun spawnOverheatSmoke(at: Vec3) {
        if (tickCount % 4 != 0) return
        level().addParticle(ParticleTypes.SMOKE, at.x, at.y + 0.1, at.z, 0.0, 0.03, 0.0)
    }

    /** Дымный след с огнём (только клиент): у падающего аппарата и из повреждённого двигателя. */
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
        updateEngineTemp(true)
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
        // Аппарат не «подбит»: управление остаётся, тяги нет, он плавно снижается и планирует (нос вниз и снижение).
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
        val cost = (WingDroneConfig.ENERGY_COST_RATE.get() * abs(throttle) * EASY_FUEL_FACTOR).toInt()
        val empty = energy <= cost || energy <= 0
        if (!empty) consumeEnergy(cost)
        // Пустой бак: первые NO_FUEL_STALL_TICKS двигатель ещё «кашляет» (рычаг до 5%, винт еле крутится, звук тихий и низкий),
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

    /** Сколько тиков повреждённый двигатель уже работает без остановки (отсрочка перед следующим срывом). */
    private var damagedRunTicks = 0

    /** Бак пуст (клиент и сервер): топливо включено в json, а энергии нет. */
    fun isTankEmpty(): Boolean = hasEnergyStorage() && energy <= 0

    /** Есть ли в баке хоть какое-то топливо (без топлива в json - всегда да). */
    private fun hasFuel(): Boolean = !hasEnergyStorage() || energy > 0

    /** Двигатель запустился с дефектом: проработает несколько тиков (мощность успеет немного вырасти) и заглохнет. */
    private fun scheduleEngineStall() {
        pendingStallTicks = ENGINE_FAIL_MIN_TICKS + random.nextInt(ENGINE_FAIL_EXTRA_TICKS + 1)
    }

    /** Работает ли рычаг мощности: с топливом всегда, без топлива только пока двигатель ещё не заглох. */
    private fun leverUsable(fuelEmpty: Boolean): Boolean = !fuelEmpty || noFuelTicks < NO_FUEL_STALL_TICKS

    /**
     * Пустой бак: мощность не поднимается выше [NO_FUEL_MAX_POWER] (5%), лишнее быстро убирается; когда двигатель заглох,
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
     * Тик полёта. Единственная модель полёта - упрощённая (tickEasy): ручка задаёт углы крена и тангажа, отпущенная ручка - ровный полёт.
     * Скорости внутри формул в «единицах самолёта», а в мире аппарат движется на SPEED_SCALE от них (deltaMovement = v * SPEED_SCALE).
     * Потеря связи и подбитый аппарат: управление выключено, нос уходит вниз, аппарат кувыркается и падает (tickCrash).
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
                // Запуск после остановки тоже может быть неудачным: двигатель схватил и снова заглох
                if (random.nextFloat() < ENGINE_FAIL_CHANCE) scheduleEngineStall()
            }
        }
        // Нажатие рычага мощности вверх (Ctrl) при наличии топлива: с шансом ENGINE_FAIL_CHANCE двигатель запустится и вскоре заглохнет
        val upPressed = upInputDown && !prevUpInputDown
        prevUpInputDown = upInputDown
        if (upPressed && !lowPowerFalling && restartTicks == 0 && pendingStallTicks == 0 && !signalLost &&
            hasFuel() && throttle < MAX_POWER - 0.001 && random.nextFloat() < ENGINE_FAIL_CHANCE
        ) scheduleEngineStall()
        if (pendingStallTicks > 0) {
            if (lowPowerFalling || !hasFuel() || signalLost) pendingStallTicks = 0
            else if (--pendingStallTicks == 0) lowPowerFalling = true
        }
        // Повреждённый двигатель может заглохнуть в полёте в любой момент; перезапуск тот же, что после низкой мощности (рычаг вверх)
        if (damagedRunTicks < DAMAGED_STALL_GRACE_TICKS) damagedRunTicks++
        if (entityData.get(NODE_FLAGS) and FLAG_ENGINE == 0 || lowPowerFalling) {
            damagedRunTicks = 0
        } else if (damagedRunTicks >= DAMAGED_STALL_GRACE_TICKS && restartTicks == 0 && !signalLost && hasFuel() &&
            random.nextFloat() < DAMAGED_STALL_CHANCE
        ) lowPowerFalling = true
        val fuelEmpty = burnFuel()
        // После запуска мощность сама плавно растёт до рабочей (не прыжком), рычаг оператора добавляется сверху
        if (restartRamp) {
            if (!fuelEmpty && !lowPowerFalling && throttle < LOW_POWER_RESTART_THROTTLE) {
                throttle = min(throttle + RESTART_RAMP_STEP, LOW_POWER_RESTART_THROTTLE)
            } else restartRamp = false
        }
        updateLowPower(fuelEmpty)
        val damageState = updateDamageState()
        updateEngineHeat(fuelEmpty)
        updateEngineCough(fuelEmpty)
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
        val vel = deltaMovement.scale(1.0 / SPEED_SCALE)
        // Без связи и подбитый аппарат: баллистическое падение при любой модели полёта
        if (signalLost || shotUp) {
            entityData.set(STALL_SPEED_DMS, 0)
            entityData.set(STALL_NEAR, false)
            applyFlightStep(tickCrash(vel))
            return
        }

        // Единственная модель полёта: упрощённое управление
        applyFlightStep(tickEasy(vel, fuelEmpty, damageState))
    }

    /**
     * Падение: тяги и управления нет, аппарат сохраняет инерцию и летит по дуге под гравитацией с квадратичным сопротивлением.
     * Крен раскручивается плавно и выходит на предел, траектория закручивается в ту же сторону, а нос как флюгер
     * с запаздыванием поворачивается за вектором скорости.
     */
    private fun tickCrash(velocity: Vec3): Vec3 {
        throttle = max(throttle - 0.0003, 0.02)
        crashSpin += 0.1f
        // 0..1: насколько развилось вращение (около 63% за 2 секунды)
        val develop = 1f - kotlin.math.exp(-crashSpin / CRASH_DEVELOP)
        val side = if (id % 2 == 0) 1f else -1f
        bodyRoll += side * CRASH_ROLL_RATE * develop

        var v = velocity.add(0.0, -AIRCRAFT_GRAVITY * CRASH_GRAVITY_FACTOR, 0.0)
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
        // без взрыва от блоков, но игроки, мобы, техника и другие аппараты и тут взрывают аппарат (проверка только по сущностям).
        // Дальше свободное движение с точной проверкой по форме модели (см. findImpact).
        var impact: Impact? = null
        if (flightTicks <= COLLISION_GRACE_TICKS) {
            val start = position()
            if (WingDroneConfig.PASS_THROUGH_LEAVES.get()) moveIgnoringLeaves(deltaMovement) else move(MoverType.SELF, deltaMovement)
            impact = findImpact(start, position(), false)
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
        // Вода и лава в первые тики после схода с рельсы не считаются (старт у воды), блоки тоже: см. выше
        if (flightTicks > COLLISION_GRACE_TICKS && handleFluidContact()) return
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
     * При includeBlocks = false блоки не проверяются (первые тики после схода с рельсы), остаются только сущности.
     * Возвращает первое место удара или null.
     */
    private fun findImpact(from: Vec3, to: Vec3, includeBlocks: Boolean = true, netsOnly: Boolean = false): Impact? {
        // Use the same centre as shapePoints so steep banking or pitching cannot hide the upper wing.
        val region = AABB(from, to).move(0.0, COLLISION_CENTER_Y, 0.0).inflate(COLLISION_RADIUS)
        val blocks = ArrayList<AABB>()
        val nets = ArrayList<BlockPos>()
        for (shape in scanFlightBlocks(level(), this, region, nets, includeBlocks)) blocks.addAll(shape.toAabbs())
        val others = if (netsOnly) emptyList<Entity>() else level().getEntities(this, region) { isObstacle(it) }
        if (blocks.isEmpty() && others.isEmpty() && nets.isEmpty()) return null

        val own = DoubleArray(COLLISION_POINTS.size)
        var theirs: DoubleArray? = null
        val steps = max(1, Math.ceil(from.distanceTo(to) / COLLISION_STEP).toInt())
        val m = COLLISION_MARGIN
        for (step in (if (from == to || nets.isNotEmpty()) 0 else 1)..steps) {
            val t = step.toDouble() / steps
            val at = Vec3(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t, from.z + (to.z - from.z) * t)
            shapePoints(at.add(0.0, COLLISION_CENTER_Y, 0.0), own)
            var i = 0
            while (i < own.size) {
                val px = own[i]; val py = own[i + 1]; val pz = own[i + 2]
                i += 3
                // Only break cells touched by the current model sample. A net never counts as an impact.
                for (index in nets.lastIndex downTo 0) {
                    val net = nets[index]
                    if (px > net.x - m && px < net.x + 1 + m &&
                        py > net.y - m && py < net.y + 1 + m &&
                        pz > net.z - m && pz < net.z + 1 + m) {
                        nets.removeAt(index)
                        if (level().getBlockState(net).`is`(ModBlocks.ANTI_DRONE_NET.get())) {
                            com.atsuishio.superbwarfare.block.AntiDroneNetBlock.tear(level(), net)
                        }
                    }
                }
                if (step == 0 && from != to) continue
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
     * Упрощённый полёт (единственная модель): ручка задаёт угол крена и тангажа, а не силы. Отпущенная ручка - ровный полёт
     * на той же высоте. Скорость зависит только от тяги, срыва нет. Скорости в «единицах самолёта».
     */
    private fun tickEasy(velocity: Vec3, fuelEmpty: Boolean, damageState: Int): Vec3 {
        // Клавиши: S (forwardInputDown, PITCH_UP) - нос вверх (pitchCmd +1), W (backInputDown, PITCH_DOWN) - нос вниз, как штурвал на себя / от себя.
        // Мышь (stickPitch, плюс = мышь вниз): вниз - нос вниз, вверх - нос вверх, поэтому в pitchCmd (плюс = нос вверх) она входит с минусом.
        // Повреждённое крыло (areControlsDamaged): команды слабее, к крену добавляется увод в сторону этого крыла
        val ap = autopilotCommand()
        val pitchIn = ap?.get(0) ?: ((if (forwardInputDown) 1f else 0f) - (if (backInputDown) 1f else 0f) - stickPitch).coerceIn(-1f, 1f)
        val rollIn = ap?.get(1) ?: ((if (rightInputDown) 1f else 0f) - (if (leftInputDown) 1f else 0f) + stickRoll).coerceIn(-1f, 1f)
        val pitchCmd = pitchIn * controlsAuthority()
        val rollCmd = (rollIn * controlsAuthority() + controlsDrift()).coerceIn(-1f, 1f)

        val throttleBefore = throttle
        if (upInputDown && leverUsable(fuelEmpty)) throttle += 0.006 * POWER_INCREMENT
        if (downInputDown && leverUsable(fuelEmpty)) throttle = max(throttle - 0.006 * POWER_DECREMENT, 0.025)
        if (fuelEmpty) applyNoFuelThrottle()
        // Перегрев: мощность сама сползает до безопасной и выше не поднимается, пока двигатель не остынет
        if (overheated) {
            val limit = min(WingDroneConfig.OVERHEATED_POWER_PERCENT.get(), WingDroneConfig.OVERHEAT_POWER_PERCENT.get()) / 100.0
            // Перегрев не должен сам глушить двигатель из-за низкой мощности
            val cap = max(limit, lowPowerLimit() + LOW_POWER_MARGIN)
            if (throttle > cap) throttle = max(cap, min(throttle, throttleBefore) - OVERHEAT_THROTTLE_DROP)
        }
        // Холодный двигатель: мощность сама сползает до допустимой для его температуры и выше не поднимается, пока он не прогреется
        val coldCap = max(coldPowerCap(engineTemp), lowPowerLimit() + LOW_POWER_MARGIN)
        if (throttle > coldCap) throttle = max(coldCap, min(throttle, throttleBefore) - OVERHEAT_THROTTLE_DROP)
        throttle = throttle.coerceIn(0.0, MAX_POWER)

        // Крен и разворот
        // Предельный крен плавно растёт с мощностью: EASY_MAX_BANK (10,5) на нулевой, до (1 + EASY_BANK_POWER_GAIN) раз больше на полной
        val maxBank = EASY_MAX_BANK * (1f + EASY_BANK_POWER_GAIN * throttle.coerceIn(0.0, 1.0).toFloat())
        bodyRoll = Mth.lerp(EASY_ROLL_RESPONSE, Mth.wrapDegrees(bodyRoll), rollCmd * maxBank)
        yRot += bodyRoll / EASY_TURN_BANK * EASY_TURN_RATE * YAW_SPEED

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
        // Приступ кашля повреждённого двигателя: тяга на это время проваливается
        val coughing = !engineDead && entityData.get(ENGINE_COUGH)
        val speed = Mth.lerp(
            if (engineDead) EASY_NOFUEL_SPEED_RESPONSE else if (coughing) COUGH_SPEED_RESPONSE else 0.05,
            velocity.length(), if (coughing) targetSpeed * COUGH_SPEED_FACTOR else targetSpeed
        )
        var result = getForwardVector().scale(speed)
        // Без топлива аппарат снижается, управление остаётся
        if (fuelEmpty) {
            val sink = if (engineDead) EASY_EMPTY_SINK * (EASY_NOFUEL_SINK_START + min(noFuelStalledTicks / EASY_NOFUEL_SINK_RAMP_TICKS, EASY_NOFUEL_SINK_EXTRA))
            else EASY_EMPTY_SINK
            result = result.add(0.0, -sink, 0.0)
        } else if (coughing) {
            result = result.add(0.0, -COUGH_SINK, 0.0)
        }

        // Приборы: срыва в этом режиме нет
        entityData.set(STALL_STATE, 0)
        entityData.set(STALL_NEAR, false)
        entityData.set(STALL_SPEED_DMS, 0)
        entityData.set(LOAD_TENTHS, 10)

        // Рули на модели
        mouseY = Mth.lerp(KEY_RESPONSE, mouseY, pitchCmd * KEY_PITCH_STICK)
        mouseX = 0f
        // Здесь pitchCmd плюс = нос вверх а flap минус = нос вниз, поэтому знак меняется
        val flapX = (-mouseY * 3).coerceIn(-15f, 15f)
        flap1L = (-flapX + rollCmd * 10f).coerceIn(-15f, 15f)
        flap1R = (-flapX - rollCmd * 10f).coerceIn(-15f, 15f)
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

    /** Дальность управления сейчас: по настройкам сервера, а с повреждённой антенной не больше [antennaRange]. */
    private fun currentControlRange(): Double {
        val full = fullControlRange()
        return if (isAntennaDamaged() && antennaRange > 0.0) min(full, antennaRange) else full
    }

    /**
     * Повреждённая антенна режет дальность до damaged_antenna_range_percent. Если аппарат в момент попадания уже дальше,
     * связь не рвётся: предел встаёт чуть впереди него и дальше только сжимается вслед за возвращающимся аппаратом.
     * Расстояние берётся от точки, где оператор стоял в момент повреждения, поэтому его ходьба предел не сжимает.
     */
    private fun updateAntennaRange() {
        if (!isAntennaDamaged()) {
            antennaRange = 0.0
            return
        }
        if (antennaRange <= 0.0) {
            val operator = EntityFindUtil.findPlayer(level(), controllerId) ?: return
            antennaAnchorX = operator.x
            antennaAnchorZ = operator.z
        }
        val full = fullControlRange()
        val floor = full * WingDroneConfig.DAMAGED_ANTENNA_RANGE_PERCENT.get() / 100.0
        val reach = max(floor, Math.hypot(antennaAnchorX - x, antennaAnchorZ - z) + ANTENNA_RANGE_MARGIN)
        antennaRange = min(if (antennaRange > 0.0) antennaRange else full, reach)
    }

    /** Дальность управления целого аппарата. */
    private fun fullControlRange(): Double {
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
        updateAntennaRange()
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
        // После первого подключения запас до потери связи фиксированный, SIGNAL_LOSS_GRACE_SECONDS (1,5 с); отдельный запас на первое подключение
        // после запуска остаётся. Значение signal_loss_seconds из конфига не используется (в старых конфигах там осталось 5).
        val seconds = if (everConnected) SIGNAL_LOSS_GRACE_SECONDS else WingDroneConfig.FIRST_CONNECT_SECONDS.get()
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
                    // Звук остановки играет клиент по смене состояния (WingDroneStallClient); серверный дубль давал двойной громкий звук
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

    /** Двигатель повреждён попаданиями: дым, кашель и потеря тяги. Работает и на клиенте. */
    fun isEngineDamaged(): Boolean = entityData.get(DAMAGE_STATE) == 1

    /** Подбит: здоровье ниже порога «подбит», управление выключено, аппарат падает. Работает и на клиенте. */
    fun isShotUp(): Boolean = entityData.get(DAMAGE_STATE) >= 2

    /** Элевоны разбиты: управление потеряно, аппарат падает. Работает и на клиенте. */
    fun isElevonDamaged(): Boolean = entityData.get(NODE_FLAGS) and FLAG_AILERON != 0

    /** Двигатель работает с перебоями: пустой бак или приступ кашля после повреждения. Клиент и сервер. */
    fun isEngineChoking(): Boolean = isTankEmpty() || entityData.get(ENGINE_COUGH)

    fun isAntennaDamaged(): Boolean = entityData.get(NODE_FLAGS) and FLAG_ANTENNA != 0

    /** Камера повреждена (рябь) и камера разбита (нет картинки). */
    fun isCameraDamaged(): Boolean = entityData.get(NODE_FLAGS) and (FLAG_CAMERA_NOISE or FLAG_CAMERA_DEAD) != 0

    fun isCameraDead(): Boolean = entityData.get(NODE_FLAGS) and FLAG_CAMERA_DEAD != 0

    fun isLeftWingDamaged(): Boolean = entityData.get(NODE_FLAGS) and FLAG_LEFT_WING != 0

    fun isRightWingDamaged(): Boolean = entityData.get(NODE_FLAGS) and FLAG_RIGHT_WING != 0

    /**
     * Общее состояние (только сервер): 0 цел, 1 двигатель повреждён, 2 подбит (по доле здоровья всего аппарата).
     * Отказы узлов определяются не здоровьем, а уроном, пришедшим в сам узел (см. damageNode).
     */
    private fun updateDamageState(): Int {
        val maxHealth = getMaxHealth()
        // Аппарат полностью отремонтирован: узлы тоже целы
        if (health >= maxHealth && nodeDamage.any { it > 0f }) {
            nodeDamage.fill(0f)
            controlsKick = 0f
            antennaRange = 0.0
            entityData.set(NODE_FLAGS, 0)
        }
        val fraction = if (maxHealth > 0f) health / maxHealth else 1f
        val shotUpAt = WingDroneConfig.SHOT_UP_HEALTH_PERCENT.get() / 100.0
        val state = when {
            shotUpAt > 0.0 && fraction <= shotUpAt -> 2
            entityData.get(NODE_FLAGS) and FLAG_AILERON != 0 -> 2
            entityData.get(NODE_FLAGS) and FLAG_ENGINE != 0 -> 1
            else -> 0
        }
        if (entityData.get(DAMAGE_STATE) != state) entityData.set(DAMAGE_STATE, state)
        if (controlsKick != 0f) {
            controlsKick *= CONTROLS_KICK_DECAY
            if (abs(controlsKick) < 0.002f) controlsKick = 0f
        }
        return state
    }

    /** Отказавшие узлы по накопленному урону и порогам конфига (порог 0: узел не отказывает). */
    private fun nodeFlags(): Int {
        fun broken(node: WingDroneHitZones.Node, limit: Double) = limit > 0.0 && nodeDamage[node.ordinal] >= limit
        val wing = WingDroneConfig.WING_DAMAGE_LIMIT.get()
        var flags = 0
        if (broken(WingDroneHitZones.Node.ENGINE, WingDroneConfig.ENGINE_DAMAGE_LIMIT.get())) flags = flags or FLAG_ENGINE
        if (broken(WingDroneHitZones.Node.LEFT_WING, wing)) flags = flags or FLAG_LEFT_WING
        if (broken(WingDroneHitZones.Node.RIGHT_WING, wing)) flags = flags or FLAG_RIGHT_WING
        if (broken(WingDroneHitZones.Node.ANTENNA, WingDroneConfig.ANTENNA_DAMAGE_LIMIT.get())) flags = flags or FLAG_ANTENNA
        if (broken(WingDroneHitZones.Node.CAMERA, WingDroneConfig.CAMERA_NOISE_LIMIT.get())) flags = flags or FLAG_CAMERA_NOISE
        if (broken(WingDroneHitZones.Node.CAMERA, WingDroneConfig.CAMERA_DEAD_LIMIT.get())) flags = flags or FLAG_CAMERA_DEAD
        if (broken(WingDroneHitZones.Node.AILERON, WingDroneConfig.AILERON_DAMAGE_LIMIT.get())) flags = flags or FLAG_AILERON
        return flags
    }

    /** Урон [amount] пришёл в узел [node]. В момент отказа крыла аппарат резко кренится в его сторону. */
    private fun damageNode(node: WingDroneHitZones.Node, amount: Float) {
        nodeDamage[node.ordinal] += amount
        val old = entityData.get(NODE_FLAGS)
        val flags = nodeFlags()
        if (flags == old) return
        entityData.set(NODE_FLAGS, flags)
        val new = flags and old.inv()
        val kick = WingDroneConfig.DAMAGED_CONTROLS_KICK_PERCENT.get() / 100f
        // Плюс = крен вправо
        if (new and FLAG_LEFT_WING != 0) controlsKick -= kick
        if (new and FLAG_RIGHT_WING != 0) controlsKick += kick
    }

    /** Сервер: запомнить позицию в конце тика полёта (для [positionTicksAgo]). */
    private fun recordPositionHistory() {
        positionHistory.addFirst(position())
        while (positionHistory.size > POSITION_HISTORY_TICKS) positionHistory.removeLast()
    }

    /**
     * Сервер: где аппарат был [ticksBack] тиков назад (дробное значение интерполируется между тиками). 0 - сейчас.
     * Ранее записанных позиций нет (аппарат только появился) - берётся самая старая из имеющихся.
     */
    fun positionTicksAgo(ticksBack: Double): Vec3 {
        if (ticksBack <= 0.0 || positionHistory.isEmpty()) return position()
        val i = Mth.floor(ticksBack)
        val frac = ticksBack - i
        val last = positionHistory.size - 1
        val a = positionHistory[minOf(i, last)]
        val b = positionHistory[minOf(i + 1, last)]
        return Vec3(a.x + (b.x - a.x) * frac, a.y + (b.y - a.y) * frac, a.z + (b.z - a.z) * frac)
    }

    /**
     * Сервер: хитбокс для пуль с компенсацией задержки. Стрелок целится в то место, где аппарат был [ticksBack] тиков назад
     * (пинг плюс запаздывание картинки), поэтому коробка берётся там, а не в текущем положении. Коробка охватывает путь аппарата
     * за один тик (от [ticksBack] + 1 до [ticksBack]), чтобы быстрая пуля не проскакивала между тиками.
     */
    fun lagCompensatedBox(ticksBack: Double): AABB {
        val now = position()
        val a = boundingBox.move(positionTicksAgo(ticksBack).subtract(now))
        val b = boundingBox.move(positionTicksAgo(ticksBack + 1.0).subtract(now))
        return a.minmax(b)
    }

    /**
     * В какой узел пришёлся урон [source]; null, если у урона нет места (огонь, команда).
     * Взрыв: узел, ближайший к центру взрыва. Снаряд: по его траектории. Удар вблизи: по взгляду бьющего.
     */
    private fun hitNode(source: DamageSource): WingDroneHitZones.Node? {
        val fwd = getForwardVector()
        val up = upVector().normalize()
        val left = up.cross(fwd).normalize()
        var center = position().add(0.0, COLLISION_CENTER_Y, 0.0)
        val direct = source.directEntity
        val explosion = source.`is`(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION) ||
            source.`is`(com.atsuishio.superbwarfare.init.ModDamageTypes.CUSTOM_EXPLOSION) ||
            source.`is`(com.atsuishio.superbwarfare.init.ModDamageTypes.PROJECTILE_EXPLOSION) ||
            source.`is`(com.atsuishio.superbwarfare.init.ModDamageTypes.VEHICLE_EXPLOSION)
        if (explosion) {
            val at = source.sourcePosition?.subtract(center) ?: return null
            return WingDroneHitZones.byPoint(at.dot(left), at.dot(up), at.dot(fwd))
        }
        val origin: Vec3
        val dir: Vec3
        if (direct is net.minecraft.world.entity.LivingEntity) {
            origin = direct.eyePosition
            dir = direct.lookAngle
        } else if (direct != null) {
            origin = direct.position()
            dir = direct.deltaMovement
            // Пули мода проверяют хитбокс, отодвинутый назад по задержке стрелка (lagCompensatedBox): траектория сравнивается
            // с аппаратом в том же месте, где его проверяла пуля
            if (direct is com.atsuishio.superbwarfare.entity.projectile.ProjectileEntity) {
                center = positionTicksAgo(lagTicksFor(direct.owner)).add(0.0, COLLISION_CENTER_Y, 0.0)
            }
        } else return null
        val at = origin.subtract(center)
        return WingDroneHitZones.byRay(at.dot(left), at.dot(up), at.dot(fwd), dir.dot(left), dir.dot(up), dir.dot(fwd))
    }

    /**
     * Нагрев двигателя (только сервер, раз в тик полёта). Выше overheat_power_percent греется тем быстрее, чем больше мощность
     * (на 100% перегрев за overheat_seconds, повреждённый двигатель в полтора раза быстрее), ниже порога остывает.
     */
    private fun updateEngineHeat(fuelEmpty: Boolean) {
        val threshold = WingDroneConfig.OVERHEAT_POWER_PERCENT.get() / 100.0
        val running = !fuelEmpty && entityData.get(ENGINE_STATE) == ENGINE_RUNNING
        if (running && threshold < 1.0 && throttle > threshold) {
            val load = ((throttle - threshold) / (1.0 - threshold)).coerceAtMost(1.0)
            val wear = if (entityData.get(NODE_FLAGS) and FLAG_ENGINE != 0) HEAT_DAMAGED_FACTOR else 1.0
            val rate = HEAT_MIN_RATE + (1.0 - HEAT_MIN_RATE) * load
            engineHeat += rate * wear / (WingDroneConfig.OVERHEAT_SECONDS.get() * TICKS_PER_SECOND.toDouble())
        } else {
            engineHeat -= if (running) HEAT_COOLING else HEAT_COOLING * 2
        }
        engineHeat = engineHeat.coerceIn(0.0, 1.0)
        if (engineHeat >= 1.0) overheated = true
        else if (engineHeat <= HEAT_RECOVERED) overheated = false
        val percent = (engineHeat * 100.0).toInt()
        if (entityData.get(ENGINE_HEAT) != percent) entityData.set(ENGINE_HEAT, percent)
        if (entityData.get(ENGINE_OVERHEAT) != overheated) entityData.set(ENGINE_OVERHEAT, overheated)
        updateEngineTemp(running)
    }

    /**
     * Температура для прибора (только сервер): температура головки цилиндра воздушного охлаждения малого двигателя.
     * Двигатель стартует холодным ([TEMP_AT_LAUNCH], 20 °C), в работе медленно (около 45 с на постоянную времени) выходит на
     * рабочую температуру, которая зависит от мощности и воздуха за бортом (около 120 °C на малом газу, до 220 °C на полной
     * мощности), заглохший остывает до температуры воздуха. При нагреве [engineHeat] показание растёт к предельной
     * температуре [TEMP_CRITICAL]: перегретый двигатель всегда показывает около неё, а не прибавку к холодному.
     */
    private fun updateEngineTemp(running: Boolean) {
        val air = airTemperature(level(), blockPosition())
        if (engineTemp.isNaN()) engineTemp = TEMP_AT_LAUNCH
        engineTemp = stepEngineTemp(engineTemp, air, running, throttle)
        val shown = Math.round(engineTemp + engineHeat * (TEMP_CRITICAL - engineTemp).coerceAtLeast(0.0)).toInt()
        if (entityData.get(ENGINE_TEMP) != shown) entityData.set(ENGINE_TEMP, shown)
    }

    /** Температура двигателя, °C. Клиент и сервер. */
    fun getEngineTemp(): Int = entityData.get(ENGINE_TEMP)

    /** Нагрев двигателя, проценты 0..100. Клиент и сервер. */
    fun getEngineHeat(): Int = entityData.get(ENGINE_HEAT)

    fun isOverheated(): Boolean = entityData.get(ENGINE_OVERHEAT)

    /** Приступы кашля повреждённого или перегретого двигателя (только сервер, раз в тик полёта). */
    private fun updateEngineCough(fuelEmpty: Boolean) {
        val active = (entityData.get(NODE_FLAGS) and FLAG_ENGINE != 0 || overheated) && !fuelEmpty && entityData.get(ENGINE_STATE) == ENGINE_RUNNING
        if (!active) {
            coughTicks = 0
            coughWait = 0
        } else if (coughTicks > 0) {
            coughTicks--
        } else if (coughWait > 0) {
            coughWait--
        } else {
            coughTicks = COUGH_MIN_TICKS + random.nextInt(COUGH_EXTRA_TICKS)
            coughWait = COUGH_MIN_PAUSE + random.nextInt(COUGH_EXTRA_PAUSE)
        }
        if (entityData.get(ENGINE_COUGH) != coughTicks > 0) entityData.set(ENGINE_COUGH, coughTicks > 0)
    }

    /** Повреждено хотя бы одно крыло: слабее управление и увод в его сторону. Работает и на клиенте. */
    fun areControlsDamaged(): Boolean = isLeftWingDamaged() || isRightWingDamaged()

    /** Доля обычной силы управления: 1 при целых крыльях. */
    private fun controlsAuthority(): Float =
        if (areControlsDamaged()) WingDroneConfig.DAMAGED_CONTROLS_AUTHORITY_PERCENT.get() / 100f else 1f

    /** Добавка к команде крена: в сторону повреждённого крыла (оба крыла взаимно гасят увод). */
    private fun controlsDrift(): Float {
        if (!areControlsDamaged()) return 0f
        val side = (if (isRightWingDamaged()) 1f else 0f) - (if (isLeftWingDamaged()) 1f else 0f)
        return side * WingDroneConfig.DAMAGED_CONTROLS_DRIFT_PERCENT.get() / 100f * DAMAGED_DRIFT_MULTIPLIER + controlsKick
    }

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

    /**
     * Подготовка к запуску с пусковой: аппарат стоит в начале рельсы (текущая позиция),
     * направление задаётся углом поворота платформы и углом возвышения направляющей.
     */
    fun prepareForLaunch(
        yaw: Float, elevation: Float, powerPercent: Int = 100, startEnergy: Int = Int.MAX_VALUE,
        startTemp: Double = TEMP_AT_LAUNCH
    ) {
        // Температура двигателя переходит с пусковой (там он мог прогреваться): холодный двигатель не даёт полной тяги
        engineTemp = startTemp
        entityData.set(ENGINE_TEMP, Math.round(startTemp).toInt())
        // Рычаг мощности продолжается с пусковой: чем выше мощность при взлёте, тем выше скорость полёта (холодный двигатель ограничивает её)
        throttle = min(powerPercent / 100.0, coldPowerCap(startTemp)).coerceIn(THROTTLE_MIN, 1.0)
        // Полный бак на старте
        // Энергия берётся из бака пусковой (её заряжают предметами); по умолчанию бак полный
        energyInitialized = true
        if (hasEnergyStorage()) energy = startEnergy.coerceIn(0, maxEnergy)
        entityData.set(ENGINE_STATE, ENGINE_RUNNING)
        bodyRoll = 0f
        bank = 0f
        previousBank = 0f
        stickPitch = 0f
        stickRoll = 0f
        crashSpin = 0f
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
            hitNode(source)?.let { damageNode(it, before - health) }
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

    /**
     * Передача монитора другому игроку: управление переходит к новому держателю привязанного монитора.
     * Если прежний оператор всё ещё носит монитор, привязанный к этому аппарату (копия), передача отклоняется.
     */
    fun takeOverControl(player: net.minecraft.world.entity.player.Player): Boolean {
        if (controllerId == player.stringUUID) return true
        if (controllerId != "none") {
            val old = EntityFindUtil.findPlayer(level(), controllerId)
            if (old != null && old !== player && (old.inventory.items + old.inventory.offhand).any {
                    it.item === ModItems.WING_DRONE_MONITOR.get() &&
                        it.tag?.getBoolean(WingDroneMonitorItem.LINKED) == true &&
                        it.tag?.getString(WingDroneMonitorItem.LINKED_WING_DRONE) == stringUUID
                }
            ) return false
        }
        clearInput()
        controllerId = player.stringUUID
        return true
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
        (Mth.wrapDegrees(heading - yRot) * AUTOPILOT_YAW_GAIN - Mth.wrapDegrees(bodyRoll) / EASY_TURN_BANK * AUTOPILOT_ROLL_DAMP)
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
        /** Сколько тиков истории позиций хранится (для компенсации задержки). */
        private const val POSITION_HISTORY_TICKS = 64

        /** Предел сдвига хитбокса назад, тиков (0,6 с): большой пинг не даёт стрелять «в прошлое» дальше этого. */
        private const val MAX_LAG_TICKS = 12.0

        /** Радиус поиска аппарата вокруг пути пули, блоков: хитбокс отодвинут назад до MAX_LAG_TICKS тиков движения (около 19 блоков). */
        const val LAG_SEARCH_RADIUS = 24.0

        /**
         * На сколько тиков назад сдвигать хитбокс для пули стрелка [shooter]: его пинг плюс запаздывание картинки аппарата
         * на экране (hit_lag_extra_ticks). Для стрелка не игрока (турель, моб) задержки нет.
         */
        @JvmStatic
        fun lagTicksFor(shooter: net.minecraft.world.entity.Entity?): Double {
            if (shooter !is net.minecraft.server.level.ServerPlayer) return 0.0
            val ticks = shooter.latency / 50.0 + WingDroneConfig.HIT_LAG_EXTRA_TICKS.get()
            return ticks.coerceIn(0.0, MAX_LAG_TICKS)
        }

        /**
         * Взрыв «Wing Drone» в точке (сервер): в точности взрыв снаряда РПГ (RpgRocketStandardEntity -> FastThrowableProjectile.buildExplosion).
         * Тот же CustomExplosion.Builder: тип урона CUSTOM_EXPLOSION с виновником [attacker] (оператор), тот же расчёт урона и блоков
         * (в том числе общий конфиг взрывов мода), и тот же набор частиц, звуков и тряски экрана по радиусу (ParticleTool.spawnExplosionParticles).
         * Отличаются только числа: урон и радиус составляют долю explosion_tm62_factor (по умолчанию 0.6) от значений танковой мины ТМ-62 (450 и 13); при факторе 0 берутся explosion_damage и explosion_radius. Один взрыв для удара, сбитого
         * аппарата, аппарата на пусковой и сломанной пусковой. [source] нужен взрыву как прямой источник: сам аппарат или пусковая.
         */
        @JvmStatic
        @JvmOverloads
        /**
         * [keep]: блоки, которые взрыв не трогает (например, земля под опорами пусковой, чтобы она не проваливалась в воронку
         * после взрыва своего аппарата на рельсе). Для обычного взрыва не задаётся.
         */
        fun detonate(
            level: Level, source: Entity, x: Double, y: Double, z: Double, attacker: Entity? = null,
            keep: ((BlockPos) -> Boolean)? = null
        ) {
            if (level.isClientSide) return
            // То же, что CustomExplosion.Builder.explode(), но с калькулятором NoDropBlockCalculator: блоки ломаются без выпадения предметов.
            val radius = explosionRadius().toFloat()
            val damageSource = com.atsuishio.superbwarfare.init.ModDamageTypes.causeCustomExplosionDamage(level.registryAccess(), source, attacker)
            val destroy = com.atsuishio.superbwarfare.config.server.ExplosionConfig.EXPLOSION_DESTROY.get() && WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get()
            val explosion = CustomExplosion(
                level, source, damageSource, NoDropBlockCalculator(keep), explosionDamage(),
                x, y, z, radius,
                if (destroy) net.minecraft.world.level.Explosion.BlockInteraction.DESTROY else net.minecraft.world.level.Explosion.BlockInteraction.KEEP
            ).setBeast(false)
            explosion.explode()
            net.minecraftforge.event.ForgeEventFactory.onExplosionStart(level, explosion)
            explosion.finalizeExplosion(false)
            com.atsuishio.superbwarfare.tools.ParticleTool.spawnExplosionParticles(
                com.atsuishio.superbwarfare.tools.ParticleTool.particleTypeForRadius(radius), level, Vec3(x, y, z)
            )
            breakSphere(level, source, x, y, z, attacker, keep)
            breakMetalBlocks(level, source, x, y, z, attacker, keep)
        }

        /**
         * Калькулятор взрыва без дропа: блок, который должен разрушиться, убирается сразу (removeBlock, без выпадения предметов),
         * а взрыву возвращается false, поэтому CustomExplosion не считает дроп этого блока (его processBlockList приватный).
         */
        private class NoDropBlockCalculator(private val keep: ((BlockPos) -> Boolean)?) : net.minecraft.world.level.ExplosionDamageCalculator() {
            override fun shouldBlockExplode(
                explosion: net.minecraft.world.level.Explosion,
                getter: net.minecraft.world.level.BlockGetter,
                pos: BlockPos,
                state: net.minecraft.world.level.block.state.BlockState,
                power: Float
            ): Boolean {
                // Защищённые блоки (земля под пусковой) остаются на месте и взрывом не считаются
                if (keep != null && keep(pos)) return false
                if (getter is Level && !getter.isClientSide) getter.removeBlock(pos, false)
                return false
            }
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
         * Шар разрушения: все разрушаемые блоки (твёрдость не -1) в радиусе explosion_break_sphere_radius от центра взрыва
         * ломаются без выпадения предметов, какими бы твёрдыми ни были. Форма - шар, а не куб, поэтому воронка круглая.
         */
        private fun breakSphere(level: Level, source: Entity, x: Double, y: Double, z: Double, attacker: Entity?, keep: ((BlockPos) -> Boolean)?) {
            if (!WingDroneConfig.EXPLOSION_DESTROY_BLOCKS.get()) return
            if (!com.atsuishio.superbwarfare.config.server.ExplosionConfig.EXPLOSION_DESTROY.get()) return
            val r = WingDroneConfig.EXPLOSION_BREAK_SPHERE_RADIUS.get()
            if (r <= 0.0) return
            val rSqr = r * r
            val reach = Mth.ceil(r)
            val cx = Mth.floor(x)
            val cy = Mth.floor(y)
            val cz = Mth.floor(z)
            val pos = BlockPos.MutableBlockPos()
            for (bx in cx - reach..cx + reach) {
                for (by in cy - reach..cy + reach) {
                    for (bz in cz - reach..cz + reach) {
                        val dx = bx + 0.5 - x
                        val dy = by + 0.5 - y
                        val dz = bz + 0.5 - z
                        if (dx * dx + dy * dy + dz * dz > rSqr) continue
                        pos.set(bx, by, bz)
                        if (!level.isInWorldBounds(pos)) continue
                        val state = level.getBlockState(pos)
                        if (state.isAir) continue
                        if (state.getDestroySpeed(level, pos) < 0f) continue
                        if (keep != null && keep(pos)) continue
                        level.destroyBlock(pos.immutable(), false, attacker ?: source)
                    }
                }
            }
        }

        /**
         * Добавка к взрыву: металлические блоки (звук METAL, COPPER, NETHERITE_BLOCK - железо, свинец, сталь и металл других модов)
         * и блоки из списка explosion_break_blocks конфига (по умолчанию все блоки мода: "superbwarfare:*").
         * Базовый CustomExplosion утраивает им прочность (5 -> 15 при силе взрыва до 16 в самом центре), поэтому они почти не ломались.
         * Здесь они разрушаются в той же сплюснутой области ядра взрыва (0,4 радиуса * 1,2), у края с убывающей вероятностью.
         * Неразрушимые (твёрдость < 0) и твёрже порога конфига не трогаем. Уважаем общий конфиг взрывов мода.
         */
        private fun breakMetalBlocks(level: Level, source: Entity, x: Double, y: Double, z: Double, attacker: Entity?, keep: ((BlockPos) -> Boolean)?) {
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
                        if (keep != null && keep(pos)) continue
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
                        level.destroyBlock(pos.immutable(), false, attacker ?: source)
                    }
                }
            }
        }

        /** Громкость двигателя: порог, ниже которого звук считается выключенным, и шаги за тик (рост, остановка, потеря связи). */
        private const val ENGINE_FADE_MIN = 0.001f
        private const val ENGINE_FADE_RISE_STEP = 0.15f
        private const val ENGINE_FADE_STALL_STEP = 0.12f
        private const val ENGINE_FADE_CRASH_STEP = 0.05f

        /** Пустой бак: потолок рычага (5%), через сколько тиков двигатель глохнет (2,5 с), скорость винта и громкость звука до остановки. */
        private const val NO_FUEL_MAX_POWER = 0.05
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
         * Не настройка, а внутренний переводной коэффициент «единиц самолёта» (скорость в формулах хранится в них) в блоки мира.
         * У упрощённого полёта своя скорость в км/ч ([easyTargetSpeed]), от этого коэффициента она не зависит.
         */
        private const val SPEED_SCALE = 0.4
        private val POWER_INCREMENT: Float get() = WingDroneConfig.INCREMENT.get().toFloat()
        private val POWER_DECREMENT: Float get() = WingDroneConfig.DECREMENT.get().toFloat()
        private val PITCH_SPEED: Float get() = WingDroneConfig.PITCH_SPEED.get().toFloat()
        private val YAW_SPEED: Float get() = WingDroneConfig.YAW_SPEED.get().toFloat()

        /** Гравитация модели A-10 (VehicleEntity, «единицы самолёта» за тик). */
        private const val AIRCRAFT_GRAVITY = 0.06

        /** Формула скорости схода с рельсы (equilibriumSpeed), единицы самолёта: наивыгоднейшая скорость планирования, качество, тяга, начало быстрого сопротивления. */
        private const val STALL_SPEED = 1.44 // 11,5 м/с в горизонтальном полёте
        private const val GLIDE_SPEED = 1.8 // 14,4 м/с
        private const val BEST_GLIDE_RATIO = 8.0
        private const val MAX_THRUST = 0.243 * AIRCRAFT_GRAVITY
        private const val OVERSPEED_START = 2.8
        private const val OVERSPEED_DRAG = 0.015

        /** Падение: сопротивление воздуха, предельные крен и разворот (град/тик), время развития вращения, отклик носа. */
        private const val CRASH_DRAG = 0.006

        /** Запас до потери связи после первого подключения, секунд: столько аппарат ещё летит без связи, затем падает. */
        private const val SIGNAL_LOSS_GRACE_SECONDS = 1.5

        /** Падение без связи или подбитого аппарата: гравитация в столько раз сильнее полётной (реальнее: падает почти как предмет, а не парит). */
        private const val CRASH_GRAVITY_FACTOR = 6.0
        private const val CRASH_ROLL_RATE = 7f
        private const val CRASH_SPIRAL_RATE = 1.2f
        private const val CRASH_DEVELOP = 4f
        private const val CRASH_NOSE_FOLLOW = 0.06f

        /** Отклик «виртуальной мыши» от клавиш за тик (0..1) и её размах по осям тангажа и курса (как мышь у A-10). */
        private const val KEY_RESPONSE = 0.4f
        /** Затухание начального увода рулей за тик (около 3,3 с до 1/e). */
        private const val CONTROLS_KICK_DECAY = 0.985f
        private const val KEY_PITCH_STICK = 8f

        /** Угол закрылка (градусы), при котором руль на модели отклонён полностью. */
        private const val SURFACE_FULL_DEFLECTION = 10f

        /** Тиков в секунде. */
        private const val TICKS_PER_SECOND = 20.0

        /** Упрощённый полёт: пределы крена и тангажа (градусы), разворот (градусов за тик), отклик за тик. */
        private const val EASY_MAX_BANK = 10.5f
        /** Нормировка крена для скорости разворота и автопилота: прежний предел 15, чтобы уменьшение визуального крена не замедлило разворот. */
        private const val EASY_TURN_BANK = 15f
        /** Прибавка предельного крена на полной мощности: 0,5 = до 15,75 градуса вместо 10,5. Скорость разворота от предела крена не зависит. */
        private const val EASY_BANK_POWER_GAIN = 0.5f

        /** Во сколько раз сильнее постоянный увод в сторону с повреждёнными рулями (поверх damaged_controls_drift_percent). 47/22: при значении конфига 22% увод равен 47%. */
        private const val DAMAGED_DRIFT_MULTIPLIER = 47f / 22f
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
        private const val EASY_MIN_SPEED_KMH = 41.0
        private const val EASY_MAX_SPEED_KMH = 96.0
        /** Км/ч на один блок за тик (20 тиков * 3,6), как считает HUD. */
        private const val KMH_PER_BLOCK_TICK = 72.0
        /** Сколько тиков после схода с рельсы система низкой мощности не действует. */
        private const val LOW_POWER_ARM_TICKS = 20
        /** Мощность после перезапуска двигателя, остановленного из-за низкой мощности. */
        private const val LOW_POWER_RESTART_THROTTLE = 0.25
        /** Насколько выше порога низкой мощности держится автоматика (перезапуск и перегрев). */
        private const val LOW_POWER_MARGIN = 0.05
        /** Работа стартёра при перезапуске, тиков (1,2 с), и прирост мощности за тик после запуска (0,16 в секунду). */
        private const val RESTART_STARTER_TICKS = 24
        /** Шанс, что при нажатии рычага мощности (и при перезапуске) двигатель запустится и заглохнет. */
        private const val ENGINE_FAIL_CHANCE = 0.10f
        // Повреждённый двигатель: 5 секунд гарантированной работы, дальше в среднем остановка раз в 20 секунд
        private const val DAMAGED_STALL_GRACE_TICKS = 100
        private const val DAMAGED_STALL_CHANCE = 1f / 400f
        private const val ENGINE_FAIL_MIN_TICKS = 8
        private const val ENGINE_FAIL_EXTRA_TICKS = 22
        private const val RESTART_RAMP_STEP = 0.008
        /** Цикл двигателя после перезапуска нарастает 36 тиков: 24 тика стартёра + 36 = 3 с звука запуска, переход кончается вместе с ним. */
        const val ENGINE_FADE_RESTART_RISE_STEP = 1f / 36f
        private const val EASY_EMPTY_SINK = 0.25

        /** Кашель повреждённого двигателя: длительность приступа и пауза между ними (минимум и случайная добавка, тики). */
        private const val COUGH_MIN_TICKS = 8
        private const val COUGH_EXTRA_TICKS = 10
        private const val COUGH_MIN_PAUSE = 40
        private const val COUGH_EXTRA_PAUSE = 60
        /** Во время приступа: доля скорости, к которой она падает, быстрота провала и проседание вниз. */
        private const val COUGH_SPEED_FACTOR = 0.5
        private const val COUGH_SPEED_RESPONSE = 0.1
        private const val COUGH_SINK = 0.12

        /** Биты [NODE_FLAGS]. */
        private const val FLAG_ENGINE = 1
        private const val FLAG_AILERON = 128
        private const val FLAG_LEFT_WING = 2
        private const val FLAG_RIGHT_WING = 4
        private const val FLAG_ANTENNA = 8
        private const val FLAG_CAMERA_NOISE = 16
        private const val FLAG_CAMERA_DEAD = 32

        /** Нагрев: остывание за тик (полное за 20 с), уровень, при котором перегрев снимается, и ускорение у повреждённого. */
        private const val HEAT_COOLING = 1.0 / 400.0

        /** Температура двигателя при пуске, °C: холодный двигатель. */
        const val TEMP_AT_LAUNCH = 20.0
        private const val TEMP_IDLE = 110.0
        private const val TEMP_LOAD = 100.0
        /** Температура перегретого двигателя (предел для головки цилиндра воздушного охлаждения), °C. */
        private const val TEMP_CRITICAL = 260.0
        /** Прогрев за тик: постоянная времени 45 с (900 тиков), как у малого двигателя воздушного охлаждения. */
        private const val TEMP_WARM_RATE = 1.0 / 900.0
        private const val TEMP_COOL_RATE = 1.0 / 900.0
        private const val HEAT_RECOVERED = 0.6
        private const val HEAT_DAMAGED_FACTOR = 1.5
        /** Скорость нагрева сразу над порогом, доля от скорости на 100%: при 0.5 и 15 с на 100% выходит 20 с на 90%. */
        private const val HEAT_MIN_RATE = 0.5
        /** Как быстро падает мощность при перегреве, доля за тик. */
        private const val OVERHEAT_THROTTLE_DROP = 0.02

        /**
         * Холодный двигатель: максимум мощности [COLD_POWER_MIN] (60%) до [COLD_TEMP_START] градусов, дальше плавно (smoothstep)
         * до 100% к [COLD_TEMP_FULL] градусам.
         */
        private const val COLD_POWER_MIN = 0.6
        private const val COLD_TEMP_START = 30.0
        const val COLD_TEMP_FULL = 90.0

        /** Температура воздуха по биому: равнины 0.8 -> 20 °C, пустыня 2.0 -> 45 °C, снежные равнины 0.0 -> 0 °C. */
        @JvmStatic
        fun airTemperature(level: Level, pos: BlockPos): Double =
            (level.getBiome(pos).value().baseTemperature * 25.0).coerceIn(-20.0, 45.0)

        /**
         * Один тик температуры двигателя (общая для пусковой и летящего аппарата): в работе температура идёт к рабочей
         * (холостая + половина температуры воздуха + нагрузка по мощности), без работы остывает до температуры воздуха.
         */
        @JvmStatic
        fun stepEngineTemp(temp: Double, air: Double, running: Boolean, throttle: Double): Double {
            val target = if (running) TEMP_IDLE + air * 0.5 + TEMP_LOAD * throttle.coerceIn(0.0, 1.0) else air
            return temp + (target - temp) * if (running) TEMP_WARM_RATE else TEMP_COOL_RATE
        }

        /** Максимум мощности (доля 0..1) для температуры двигателя. */
        @JvmStatic
        fun coldPowerCap(temp: Double): Double {
            if (temp.isNaN()) return 1.0
            val k = ((temp - COLD_TEMP_START) / (COLD_TEMP_FULL - COLD_TEMP_START)).coerceIn(0.0, 1.0)
            return COLD_POWER_MIN + (1.0 - COLD_POWER_MIN) * k * k * (3.0 - 2.0 * k)
        }

        /** Запас впереди аппарата, когда антенна повреждена далеко от оператора, блоки. */
        private const val ANTENNA_RANGE_MARGIN = 120.0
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
         * Скорость схода с рельсы в «единицах самолёта» на постоянной тяге [throttle]: установившаяся скорость горизонтального полёта
         * (подъёмная сила равна весу, тяга равна сопротивлению), формулы те же, что были у модели aero_lift (параболическая поляра и
         * сопротивление на большой скорости). Если тяги не хватает даже на наивыгоднейшей скорости, возвращается она.
         * Значения прежние: 40% -> 14,4 м/с, 60% -> 19,1 м/с, 100% -> 25,2 м/с при SPEED_SCALE 0,4.
         */
        @JvmStatic
        fun equilibriumSpeed(throttle: Double): Double {
            val thrust = MAX_THRUST * throttle
            fun drag(v: Double): Double {
                val ratio = v / GLIDE_SPEED
                val overspeed = max(v - OVERSPEED_START, 0.0)
                return AIRCRAFT_GRAVITY / (2.0 * BEST_GLIDE_RATIO) * (ratio * ratio + 1.0 / (ratio * ratio)) +
                        OVERSPEED_DRAG * overspeed * overspeed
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
         * Порог равен длине анимации (1,6 с = 32 тика: 1,0 с разбега по рельсе + 0,6 с после схода): она заканчивается в нейтральной позе и сама переходит в fly,
         * поэтому переключение контроллера на FLY не даёт рывка. Раньше порог был 20 тиков, и контроллер переключался
         * в середине взлёта (корпус ещё наклонён, крылья отклонены) с переходом в 6 тиков.
         */
        private val TAKEOFF = RawAnimation.begin()
            .thenPlay("animation.wing_drone.takeoff")
            .thenLoop("animation.wing_drone.fly")
        private const val TAKEOFF_ANIM_TICKS = 32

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

        /** Отказавшие узлы (биты FLAG_*): для физики, HUD и эффектов на клиенте. */
        @JvmField
        val NODE_FLAGS: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        /** Нагрев двигателя в процентах и флаг перегрева. */
        @JvmField
        val ENGINE_HEAT: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val ENGINE_TEMP: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val ENGINE_OVERHEAT: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(WingDroneEntity::class.java, EntityDataSerializers.BOOLEAN)

        /** Сейчас идёт приступ кашля повреждённого двигателя. */
        @JvmField
        val ENGINE_COUGH: EntityDataAccessor<Boolean> =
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

        /** Минимальная тяга на пусковой: 15% (должна совпадать с WingDroneLauncherEntity.TAKEOFF_POWER). */
        private const val THROTTLE_MIN = 0.15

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
        fun collectSolidShapes(level: Level, entity: Entity, box: AABB): List<VoxelShape> =
            scanFlightBlocks(level, entity, box, null, true)

        private fun scanFlightBlocks(
            level: Level, entity: Entity, box: AABB, nets: MutableList<BlockPos>?, includeBlocks: Boolean
        ): List<VoxelShape> {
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
                        if (state.`is`(ModBlocks.ANTI_DRONE_NET.get())) {
                            nets?.add(pos.immutable())
                            continue
                        }
                        if (!includeBlocks || (ignoreLeaves && state.`is`(BlockTags.LEAVES))) continue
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
    }
}
