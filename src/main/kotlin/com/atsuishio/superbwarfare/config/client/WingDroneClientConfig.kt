package com.atsuishio.superbwarfare.config.client

import com.atsuishio.superbwarfare.config.buildClientConfig

/**
 * Клиентский конфиг «Wing Drone» (файл superbwarfare-client.toml, секция wing_drone).
 * У каждого игрока свои значения, на сервере ничего менять не нужно. Читаются каждый тик,
 * поэтому правки файла подхватываются без пересборки и перезапуска.
 * Ссылка на этот объект должна стоять в списке ClientConfig, иначе значения не создадутся.
 */
object WingDroneClientConfig {
    @JvmField
    val LOW_ALTITUDE_WARNING = buildClientConfig {
        push("wing_drone")
        push("warnings")

        comment("Height above ground or water in blocks below which LOW ALTITUDE is shown. 0 = disabled")
        comment("Высота над землёй или водой в блоках, ниже которой показывается НИЗКАЯ ВЫСОТА. 0 = выключено")
        defineInRange("low_altitude_warning", 10.0, 0.0, 128.0)
    }

    @JvmField
    val WARNING_SOUND = buildClientConfig {
        comment("Beep while a warning is shown")
        comment("Пищать, пока показывается предупреждение")
        define("warning_sound", true).also { pop() }
    }

    @JvmField
    val SHOW_COMPASS = buildClientConfig {
        push("hud")

        comment("Show the A-10 style compass strip with the numeric heading above the crosshair, and the pitch readout")
        comment("Показывать полосу компаса как у A-10 с курсом числом над прицелом и значение тангажа")
        define("show_compass", true).also { pop(); pop() }
    }

    @JvmField
    val THERMAL_IMAGER = buildClientConfig {
        push("wing_drone")
        push("camera")

        comment("Allow switching the drone camera to thermal imaging (key H while the monitor is on)")
        comment("Разрешить переключать камеру дрона на тепловизор (клавиша H при включённом мониторе)")
        define("thermal_imager", true).also { pop(); pop() }
    }

    @JvmField
    val CAMERA_ROLL = buildClientConfig {
        push("wing_drone")
        push("camera")

        comment("How much the onboard camera picture banks with the aircraft (FPV-like). 0 = stabilised horizon, 1 = full bank, negative = inverted direction")
        comment("Насколько картинка бортовой камеры кренится вместе с аппаратом (как у FPV). 0 = стабилизированный горизонт, 1 = полный крен, отрицательное значение меняет направление")
        defineInRange("camera_roll", 1.0, -1.0, 1.0).also { pop(); pop() }
    }

    @JvmField
    val CAMERA_SMOOTHING = buildClientConfig {
        push("wing_drone")
        push("camera")

        comment("Smoothing of the camera position against network jitter (spring stiffness, 1/s). Higher = tighter and less lag, lower = smoother but more lag. 0 = off (raw entity position, as the FPV drone)")
        comment("Сглаживание позиции камеры от сетевых рывков (жёсткость пружины, 1/с). Больше = жёстче и меньше отставание, меньше = плавнее, но с отставанием. 0 = выключено (сырая позиция сущности, как у FPV-дрона)")
        defineInRange("camera_smoothing", 28.0, 0.0, 120.0).also { pop(); pop() }
    }

    @JvmField
    val EXHAUST_SMOKE = buildClientConfig {
        push("wing_drone")
        push("effects")

        comment("Exhaust smoke from the engine pipe on the launcher and in flight. Damage and crash smoke are not affected")
        comment("Дым из выхлопной трубы на пусковой и в полёте. Дым при повреждении и падении не затрагивается")
        define("exhaust_smoke", false).also { pop(); pop() }
    }

    @JvmField
    val INTERFERENCE_INTENSITY = buildClientConfig {
        push("wing_drone")
        push("effects")

        comment("Strength of the picture distortion (blur, shifted lines, colour split) near the end of the signal range. 0 = no interference, 1 = full")
        comment("Сила искажения картинки (размытие, сдвиг строк, цветовое расслоение) у предела связи. 0 = без помех, 1 = полная")
        defineInRange("interference_intensity", 1.0, 0.0, 1.0).also { pop(); pop() }
    }
}
