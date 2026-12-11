package com.atsuishio.superbwarfare.config.server

import com.atsuishio.superbwarfare.config.buildServerConfig

/**
 * Серверный конфиг «Wing Drone» (файл superbwarfare-server.toml, секция wing_drone).
 * Значения читаются в момент использования, поэтому изменения подхватываются после перезагрузки конфига
 * без пересборки мода. Ссылка на этот объект должна стоять в списке ServerConfig, иначе значения не создадутся.
 */
object WingDroneConfig {
    @JvmField
    val MAX_SPEED = buildServerConfig {
        push("wing_drone")
        push("flight")

        comment("Max flight speed in blocks per tick (1.0 = 20 m/s, FPV drone is about 0.5)")
        comment("Максимальная скорость полёта, блоков в тик (1.0 = 20 м/с, у FPV около 0.5)")
        defineInRange("max_speed", 1.0, 0.1, 3.0)
    }

    @JvmField
    val BASE_SPEED = buildServerConfig {
        comment("Speed right after leaving the rail, blocks per tick")
        comment("Скорость сразу после схода с рельсы, блоков в тик")
        defineInRange("base_speed", 0.4, 0.05, 3.0)
    }

    @JvmField
    val ENGINE_STALL_CHANCE = buildServerConfig {
        comment("Chance per second that the engine of a flying drone stalls and restarts a few seconds later (0 = never)")
        comment("Шанс в секунду, что двигатель летящего аппарата заглохнет и через несколько секунд заведётся снова (0 = никогда)")
        defineInRange("engine_stall_chance_per_second", 0.02, 0.0, 1.0)
    }

    @JvmField
    val SPEED_RAMP_TICKS = buildServerConfig {
        comment("Ticks needed to accelerate from base speed to max speed")
        comment("За сколько тиков скорость вырастает от начальной до максимальной")
        defineInRange("speed_ramp_ticks", 48, 1, 1200)
    }

    @JvmField
    val PASS_THROUGH_LEAVES = buildServerConfig {
        comment("Set true to let the flying drone pass through any leaves (tag minecraft:leaves) without exploding. Other blocks still destroy it")
        comment("true: летящий аппарат проходит сквозь любую листву (тег minecraft:leaves) без взрыва. Остальные блоки по-прежнему его уничтожают")
        define("pass_through_leaves", true)
    }

    @JvmField
    val MAX_LATERAL_ACCELERATION = buildServerConfig {
        comment("Limit of sideways acceleration in turns, blocks per tick squared. The turn rate is capped at this value divided by speed, so a fast aircraft turns in a wider circle (about speed^2 / value blocks). 0 = only max_yaw_rate limits turns")
        comment("Предел бокового ускорения в виражах, блоков за тик за тик. Скорость поворота ограничена этим значением, делённым на скорость, поэтому быстрый аппарат описывает более широкую дугу (около скорость^2 / значение блоков). 0 = поворот ограничивает только max_yaw_rate")
        defineInRange("max_lateral_acceleration", 0.08, 0.0, 2.0)
    }

    @JvmField
    val MAX_YAW_RATE = buildServerConfig {
        comment("Max turn rate, degrees per tick")
        comment("Максимальная скорость поворота, градусов за тик")
        defineInRange("max_yaw_rate", 18.0, 1.0, 45.0)
    }

    @JvmField
    val YAW_RATE_ACCEL = buildServerConfig {
        comment("Turn rate acceleration, degrees per tick squared")
        comment("Угловое ускорение поворота, градусов за тик за тик")
        defineInRange("yaw_rate_accel", 3.6, 0.1, 20.0)
    }

    @JvmField
    val YAW_RATE_BRAKE = buildServerConfig {
        comment("Turn rate braking after the key is released")
        comment("Торможение поворота после отпускания клавиши")
        defineInRange("yaw_rate_brake", 4.8, 0.1, 20.0)
    }

    @JvmField
    val MAX_BANK_ANGLE = buildServerConfig {
        comment("Max bank angle in turns, degrees (also reduces vertical lift)")
        comment("Максимальный крен в виражах, градусов (также уменьшает вертикальную подъёмную силу)")
        defineInRange("max_bank_angle", 42.0, 0.0, 80.0)
    }

    @JvmField
    val PITCH_RATE = buildServerConfig {
        comment("How fast the target pitch changes while W/S is held, degrees per tick")
        comment("Как быстро меняется заданный тангаж при удержании W/S, градусов за тик")
        defineInRange("pitch_rate", 0.42, 0.05, 3.0)
    }

    @JvmField
    val PITCH_RESPONSE = buildServerConfig {
        comment("How quickly the body follows the target pitch (fraction per tick)")
        comment("Как быстро корпус догоняет заданный тангаж (доля за тик)")
        defineInRange("pitch_response", 0.16, 0.01, 1.0)
    }

    @JvmField
    val LIFT_COEFFICIENT = buildServerConfig {
        comment("Wing lift coefficient")
        comment("Коэффициент подъёмной силы крыла")
        defineInRange("lift_coefficient", 0.16, 0.01, 1.0)
    }

    @JvmField
    val MAX_LIFT_ACCELERATION = buildServerConfig {
        comment("Upper limit of lift acceleration, blocks per tick squared")
        comment("Предел ускорения от подъёмной силы, блоков за тик за тик")
        defineInRange("max_lift_acceleration", 0.035, 0.005, 0.2)
    }

    @JvmField
    val AERO_GRAVITY = buildServerConfig {
        comment("Gravity acting on the aircraft, blocks per tick squared (the wing cancels it at cruise speed)")
        comment("Гравитация, действующая на аппарат, блоков за тик за тик (на крейсерской скорости крыло её компенсирует)")
        defineInRange("gravity", 0.004, 0.0, 0.05)
    }

    @JvmField
    val AERO_STALL_SPEED = buildServerConfig {
        comment("Below this speed (blocks per tick) lift fades and the aircraft sinks")
        comment("Ниже этой скорости (блоков в тик) подъёмная сила слабеет и аппарат проседает")
        defineInRange("lift_stall_speed", 0.32, 0.05, 2.0)
    }

    @JvmField
    val WING_INCIDENCE_DEGREES = buildServerConfig {
        comment("Wing mounting angle, degrees")
        comment("Угол установки крыла, градусов")
        defineInRange("wing_incidence", 3.0, 0.0, 10.0)
    }

    @JvmField
    val MAX_AOA_DEGREES = buildServerConfig {
        comment("Max angle of attack used by lift, degrees")
        comment("Максимальный угол атаки для подъёмной силы, градусов")
        defineInRange("max_angle_of_attack", 18.0, 5.0, 45.0)
    }

    @JvmField
    val SPEED_DRAG_COEFFICIENT = buildServerConfig {
        comment("Parasitic drag coefficient (grows with speed squared)")
        comment("Коэффициент паразитного сопротивления (растёт с квадратом скорости)")
        defineInRange("speed_drag", 0.0018, 0.0, 0.05)
    }

    @JvmField
    val MAX_SPEED_DRAG = buildServerConfig {
        comment("Upper limit of parasitic drag, blocks per tick squared")
        comment("Предел паразитного сопротивления, блоков за тик за тик")
        defineInRange("max_speed_drag", 0.0035, 0.0, 0.05)
    }

    @JvmField
    val INDUCED_DRAG_COEFFICIENT = buildServerConfig {
        comment("Induced drag coefficient (loss of speed from lift)")
        comment("Коэффициент индуктивного сопротивления (потеря скорости от подъёмной силы)")
        defineInRange("induced_drag", 40.0, 0.0, 500.0)
    }

    @JvmField
    val AOA_DRAG_COEFFICIENT = buildServerConfig {
        comment("Extra drag at a high angle of attack")
        comment("Дополнительное сопротивление при большом угле атаки")
        defineInRange("angle_of_attack_drag", 0.0015, 0.0, 0.05)
    }

    @JvmField
    val LATERAL_AIR_DAMPING = buildServerConfig {
        comment("Sideslip retention per tick at reference speed (lower = sideslip fades faster)")
        comment("Сохранение бокового сноса за тик на опорной скорости (меньше = снос гаснет быстрее)")
        defineInRange("lateral_damping", 0.90, 0.5, 0.999)
    }

    @JvmField
    val VERTICAL_AIR_DAMPING = buildServerConfig {
        comment("Vertical inertia retention per tick at reference speed")
        comment("Сохранение вертикальной инерции за тик на опорной скорости")
        defineInRange("vertical_damping", 0.96, 0.5, 0.999)
    }

    @JvmField
    val FLIGHT_RESPONSE = buildServerConfig {
        comment("How quickly forward speed approaches the target speed (fraction per tick)")
        comment("Как быстро продольная скорость догоняет целевую (доля за тик)")
        defineInRange("thrust_response", 0.11, 0.01, 1.0)
    }

    @JvmField
    val MAX_SPEED_CHANGE_PER_TICK = buildServerConfig {
        comment("Max change of forward speed per tick (blocks per tick squared)")
        comment("Максимальное изменение продольной скорости за тик (блоков за тик за тик)")
        defineInRange("max_acceleration", 0.018, 0.001, 0.2)
    }

    @JvmField
    val STALL_SPEED_FACTOR = buildServerConfig {
        comment("Target speed multiplier while the engine is stalled or restarting")
        comment("Множитель целевой скорости, пока двигатель заглох или перезапускается")
        defineInRange("engine_stall_speed_factor", 0.62, 0.1, 1.0)
    }

    @JvmField
    val LOST_SIGNAL_PITCH_RATE = buildServerConfig {
        comment("Nose-down rate after the link is lost, degrees per tick")
        comment("Скорость опускания носа после потери связи, градусов за тик")
        defineInRange("lost_signal_pitch_rate", 2.2, 0.1, 10.0)
    }

    @JvmField
    val LOST_SIGNAL_GRAVITY = buildServerConfig {
        comment("Extra downward acceleration after the link is lost")
        comment("Дополнительное ускорение вниз после потери связи")
        defineInRange("lost_signal_gravity", 0.012, 0.0, 0.1).also { pop() }
    }

    @JvmField
    val EXPLOSION_DAMAGE = buildServerConfig {
        push("explosion")

        comment("Explosion damage on impact")
        comment("Урон взрыва при ударе")
        defineInRange("explosion_damage", 80.0, 0.0, 10000.0)
    }

    @JvmField
    val EXPLOSION_RADIUS = buildServerConfig {
        comment("Explosion radius on impact, blocks")
        comment("Радиус взрыва при ударе, блоков")
        defineInRange("explosion_radius", 5.0, 0.0, 50.0)
    }

    @JvmField
    val EXPLOSION_DESTROY_BLOCKS = buildServerConfig {
        comment("Set false to make the explosion damage entities only and keep blocks intact")
        comment("false: взрыв наносит урон только существам и не разрушает блоки")
        define("explosion_destroy_blocks", true).also { pop() }
    }

    @JvmField
    val MAX_HEALTH = buildServerConfig {
        push("durability")

        comment("Wing Drone health (FPV drone has 5). The drone detonates when it reaches 0")
        comment("Здоровье Wing Drone (у FPV 5). При нуле аппарат взрывается")
        defineInRange("max_health", 10.0, 1.0, 1000.0)
    }

    @JvmField
    val LAUNCHER_MAX_HEALTH = buildServerConfig {
        comment("Wing Drone Launcher health. Any damage except the crowbar (which dismantles it) reduces it")
        comment("Здоровье пусковой «Wing Drone». Любой урон, кроме лома (он её разбирает), отнимает здоровье")
        defineInRange("launcher_max_health", 40.0, 1.0, 1000.0).also { pop() }
    }

    @JvmField
    val SIGNAL_LOSS_SECONDS = buildServerConfig {
        push("link")

        comment("Seconds without the monitor in hand (or out of range) before the link is lost for good")
        comment("Сколько секунд без монитора в руке (или вне зоны) до окончательной потери связи")
        defineInRange("signal_loss_seconds", 3.0, 0.5, 120.0)
    }

    @JvmField
    val FIRST_CONNECT_SECONDS = buildServerConfig {
        comment("Grace period after launch for the operator to take the monitor and connect for the first time")
        comment("Запас после запуска на первое подключение оператора")
        defineInRange("first_connect_seconds", 10.0, 0.5, 300.0)
    }

    @JvmField
    val MAX_CONTROL_RANGE = buildServerConfig {
        comment("Hard cap of the horizontal control range in blocks. 0 = automatic (from server view distance, min 48)")
        comment("Жёсткий предел дальности управления по горизонтали, блоков. 0 = автоматически (по view-distance сервера, минимум 48)")
        defineInRange("max_control_range", 0, 0, 100000)
    }

    @JvmField
    val KEEP_CHUNK_LOADED = buildServerConfig {
        comment("Keep the chunk around the flying drone ticking even beyond simulation distance")
        comment("Удерживать чанк вокруг летящего аппарата тикающим даже за дистанцией симуляции")
        define("keep_chunk_loaded", true).also { pop(); pop() }
    }
}
