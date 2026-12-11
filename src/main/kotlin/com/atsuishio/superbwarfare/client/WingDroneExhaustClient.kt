package com.atsuishio.superbwarfare.client

import net.minecraft.core.particles.ParticleTypes
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3

/**
 * Дым из выхлопной трубы Wing Drone (только клиент). Труба в модели: задний торец фюзеляжа, точка (0, 9.6, 36.15),
 * смотрит назад (в сторону +Z модели). С учётом масштаба 0.5 вокруг (0, 12, 0) это [BACK] блоков назад и [UP] блоков
 * вверх от начала координат сущности.
 *
 * Два режима: обычный (редкий небольшой дымок, как в полёте и на пусковой после раскрутки) и усиленный
 * (запуск двигателя на пусковой). Дальнейшая настройка: [NORMAL_INTERVAL], [STRONG_PER_TICK], [LARGE_INTERVAL], [SPEED].
 */
object WingDroneExhaustClient {
    /** Расстояние от начала координат сущности до среза трубы назад и вверх, блоков. */
    const val BACK = 36.15 * 0.5 / 16.0
    const val UP = (12.0 + (9.6 - 12.0) * 0.5) / 16.0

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
                inheritedVelocity.x + back.x * SPEED + (random.nextDouble() - 0.5) * 0.015,
                inheritedVelocity.y + back.y * SPEED + (random.nextDouble() - 0.5) * 0.015,
                inheritedVelocity.z + back.z * SPEED + (random.nextDouble() - 0.5) * 0.015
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
