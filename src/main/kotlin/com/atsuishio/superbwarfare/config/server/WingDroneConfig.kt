package com.atsuishio.superbwarfare.config.server

import com.atsuishio.superbwarfare.config.buildServerConfig

/**
 * Серверный конфиг «Wing Drone» (файл superbwarfare-server.toml, секция wing_drone).
 * Значения читаются в момент использования, поэтому изменения подхватываются после перезагрузки конфига
 * без пересборки мода. Ссылка на этот объект должна стоять в списке ServerConfig, иначе значения не создадутся.
 */
object WingDroneConfig {
    @JvmField
    val SPEED_SCALE = buildServerConfig {
        push("wing_drone")
        push("flight")

        comment("World speed as a fraction of A-10 flight speeds. The flight model is the A-10 one (same formulas), only the movement through the world is scaled: 1.0 = A-10 speed (about 2.9 blocks per tick), 0.2 = about 0.58")
        comment("Скорость в мире как доля от скоростей A-10. Модель полёта та же, что у A-10 (те же формулы), масштабируется только перемещение в мире: 1.0 = скорость A-10 (около 2.9 блока в тик), 0.2 = около 0.58")
        defineInRange("speed_scale", 0.2, 0.02, 1.0)
    }

    @JvmField
    val INCREMENT = buildServerConfig {
        comment("Throttle gain multiplier (A-10 EngineInfo.Increment)")
        comment("Множитель набора тяги (EngineInfo.Increment у A-10)")
        defineInRange("increment", 1.0, 0.1, 5.0)
    }

    @JvmField
    val DECREMENT = buildServerConfig {
        comment("Throttle loss multiplier (A-10 EngineInfo.Decrement)")
        comment("Множитель сброса тяги (EngineInfo.Decrement у A-10)")
        defineInRange("decrement", 1.0, 0.1, 5.0)
    }

    @JvmField
    val PITCH_SPEED = buildServerConfig {
        comment("Pitch rate multiplier (A-10 PitchSpeed)")
        comment("Множитель скорости тангажа (PitchSpeed у A-10)")
        defineInRange("pitch_speed", 1.0, 0.1, 5.0)
    }

    @JvmField
    val YAW_SPEED = buildServerConfig {
        comment("Yaw rate multiplier (A-10 YawSpeed)")
        comment("Множитель скорости рыскания (YawSpeed у A-10)")
        defineInRange("yaw_speed", 1.0, 0.1, 5.0)
    }

    @JvmField
    val ROLL_SPEED = buildServerConfig {
        comment("Roll rate multiplier (A-10 RollSpeed)")
        comment("Множитель скорости крена (RollSpeed у A-10)")
        defineInRange("roll_speed", 1.0, 0.1, 5.0)
    }

    @JvmField
    val LIFT_SPEED = buildServerConfig {
        comment("Lift multiplier (A-10 LiftSpeed)")
        comment("Множитель подъёмной силы (LiftSpeed у A-10)")
        defineInRange("lift_speed", 1.0, 0.1, 5.0)
    }

    @JvmField
    val SPEED_RATE = buildServerConfig {
        comment("Thrust multiplier (A-10 SpeedRate). Raises cruise speed together with the world speed")
        comment("Множитель тяги (SpeedRate у A-10). Поднимает крейсерскую скорость вместе со скоростью в мире")
        defineInRange("speed_rate", 1.0, 0.1, 5.0)
    }

    @JvmField
    val RESISTANCE = buildServerConfig {
        comment("Air resistance multiplier (A-10 Resistance)")
        comment("Множитель сопротивления воздуха (Resistance у A-10)")
        defineInRange("resistance", 1.0, 0.1, 5.0)
    }

    @JvmField
    val PASS_THROUGH_LEAVES = buildServerConfig {
        comment("Set true to let the flying drone pass through any leaves (tag minecraft:leaves) without exploding. Other blocks still destroy it")
        comment("true: летящий аппарат проходит сквозь любую листву (тег minecraft:leaves) без взрыва. Остальные блоки по-прежнему его уничтожают")
        define("pass_through_leaves", true).also { pop() }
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
        comment("Wing Drone Launcher health. Any damage, including bare hands, reduces it; at 0 it breaks like the mortar and drops its item, and a drone on the rail explodes. The crowbar dismantles it safely instead")
        comment("Здоровье пусковой «Wing Drone». Любой урон, в том числе руками, отнимает здоровье; при нуле она ломается как миномёт и выпадает предметом, а аппарат на рельсе взрывается. Лом разбирает её безопасно")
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
    val CONTROL_RANGE_MULTIPLIER = buildServerConfig {
        comment("Automatic control range as a multiple of the FPV drone range ((view-distance - 1) chunks). 1.0 = same as FPV")
        comment("Автоматическая дальность управления в долях от дальности FPV ((view-distance - 1) чанков). 1.0 = как у FPV")
        defineInRange("control_range_multiplier", 2.5, 1.0, 50.0)
    }

    @JvmField
    val MAX_CONTROL_RANGE = buildServerConfig {
        comment("Fixed horizontal control range in blocks. 0 = automatic (FPV range times control_range_multiplier, min 48)")
        comment("Фиксированная дальность управления по горизонтали, блоков. 0 = автоматически (дальность FPV на control_range_multiplier, минимум 48)")
        defineInRange("max_control_range", 0, 0, 100000)
    }

    @JvmField
    val KEEP_CHUNK_LOADED = buildServerConfig {
        comment("Keep the chunk around the flying drone ticking even beyond simulation distance")
        comment("Удерживать чанк вокруг летящего аппарата тикающим даже за дистанцией симуляции")
        define("keep_chunk_loaded", true).also { pop(); pop() }
    }
}
