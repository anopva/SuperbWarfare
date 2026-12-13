package com.atsuishio.superbwarfare.client

import com.atsuishio.superbwarfare.config.client.WingDroneClientConfig
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3f

/**
 * Дым из выхлопной трубы Wing Drone (только клиент). Труба в модели: задний торец фюзеляжа, точка (0, 9.6, 36.15),
 * смотрит назад (в сторону +Z модели). С учётом масштаба 0.5 вокруг (0, 12, 0) это [BACK] блоков назад и [UP] блоков
 * вверх от начала координат сущности.
 *
 * Два режима: обычный (редкий небольшой дымок, как в полёте и на пусковой после раскрутки) и усиленный
 * (запуск двигателя на пусковой). Дальнейшая настройка: [NORMAL_INTERVAL], [STRONG_PER_TICK], [LARGE_INTERVAL], [SPEED].
 */
object WingDroneExhaustClient {
    /**
     * Запасные значения (используются, только пока модель ещё ни разу не отрисована, см. [captureTube]).
     * Масштаб модели в полёте: 0.5 (анимация, вокруг y = 12) * 1.2 (WingDroneRenderer); на пусковой: 0.6 вокруг y = 12.
     * BACK: назад от начала координат модели до среза трубы (одинаков: 36.15 * 0.6 px).
     * UP: вверх от начала координат сущности в полёте; UP_RAIL: вверх от начала координат модели на рельсе.
     */
    const val BACK = 36.15 * 0.6 / 16.0
    const val UP = (12.0 + (9.6 - 12.0) * 0.5) * 1.2 / 16.0
    const val UP_RAIL = 9.6 * 0.6 / 16.0

    /**
     * Срез трубы в координатах модели (блоки). Труба в geo-модели: кубы тела [-0.45..0.45, 9.15..10.05, 32.7..35.8] и
     * насадка [-0.6..0.6, 9.0..10.2, 35.8..36.15], то есть под ступицей винта (она на y 11.1..12.9). Ось трубы y = 9.6,
     * задний срез z = 36.15. Нос модели смотрит в -Z, хвост в +Z. Дым стартует на 0.2 px за срезом, чтобы частица
     * не рождалась внутри геометрии.
     */
    private const val TUBE_X = 0f
    private const val TUBE_Y = (9.6 / 16.0).toFloat()
    private const val TUBE_Z = ((36.15 + 0.2) / 16.0).toFloat()

    /**
     * Снимает положение трубы прямо с матриц отрисовки, поэтому дым всегда там же, где рисуется модель
     * (масштаб, крен, тангаж, смещение на рельсе и т.д. учитываются сами).
     *
     * @param base матрица в начале отрисовки сущности (начало координат сущности)
     * @param current матрица в системе координат модели (после всех преобразований кости/масштаба)
     * @return пара (смещение трубы от позиции сущности в мировых осях, единичный вектор «назад»)
     */
    @JvmStatic
    fun captureTube(base: Matrix4f, current: Matrix4f): Pair<Vec3, Vec3> {
        val m = Matrix4f(base).invert().mul(current)
        val p = m.transformPosition(Vector3f(TUBE_X, TUBE_Y, TUBE_Z))
        val d = m.transformDirection(Vector3f(0f, 0f, 1f)).normalize()
        return Pair(Vec3(p.x.toDouble(), p.y.toDouble(), p.z.toDouble()), Vec3(d.x.toDouble(), d.y.toDouble(), d.z.toDouble()))
    }

    /** Сколько тиков снятое с отрисовки положение считается свежим. */
    const val RENDERED_MAX_AGE = 10

    /** Обычный режим: один клуб дыма раз в столько тиков. */
    private const val NORMAL_INTERVAL = 2

    /** Усиленный режим: столько клубов за тик и крупный клуб раз в [LARGE_INTERVAL] тиков. */
    private const val STRONG_PER_TICK = 2
    private const val LARGE_INTERVAL = 3

    /** Скорость вылета дыма назад, блоков в тик. */
    private const val SPEED = 0.05

    /**
     * @param muzzle точка среза трубы в мире
     * @param back направление «назад» вдоль корпуса (единичный вектор)
     */
    @JvmStatic
    fun emit(level: Level, muzzle: Vec3, back: Vec3, inheritedVelocity: Vec3, strong: Boolean, tickCount: Int) {
        // Дым выхлопа выключен по умолчанию (клиентский конфиг wing_drone.effects.exhaust_smoke)
        if (!WingDroneClientConfig.EXHAUST_SMOKE.get()) return
        val random = level.random
        val count: Int
        if (strong) {
            count = STRONG_PER_TICK
        } else {
            if (tickCount % NORMAL_INTERVAL != 0) return
            count = 1
        }
        repeat(count) {
            level.addParticle(
                ParticleTypes.SMOKE,
                muzzle.x, muzzle.y, muzzle.z,
                inheritedVelocity.x + back.x * SPEED + (random.nextDouble() - 0.5) * 0.008,
                inheritedVelocity.y + back.y * SPEED + (random.nextDouble() - 0.5) * 0.008,
                inheritedVelocity.z + back.z * SPEED + (random.nextDouble() - 0.5) * 0.008
            )
        }
        if (strong && tickCount % LARGE_INTERVAL == 0) {
            level.addParticle(
                ParticleTypes.LARGE_SMOKE,
                muzzle.x, muzzle.y, muzzle.z,
                inheritedVelocity.x + back.x * SPEED * 0.8,
                inheritedVelocity.y + back.y * SPEED * 0.8,
                inheritedVelocity.z + back.z * SPEED * 0.8
            )
        }
    }
}
