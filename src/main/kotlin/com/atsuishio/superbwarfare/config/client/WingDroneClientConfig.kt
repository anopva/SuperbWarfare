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
    val WEAK_SIGNAL_RANGE_PERCENT = buildClientConfig {
        comment("Percent of the control range at which WEAK SIGNAL is shown. 100 = only during the link-loss countdown")
        comment("С какого процента дальности связи показывается СЛАБЫЙ СИГНАЛ. 100 = только во время отсчёта потери связи")
        defineInRange("weak_signal_range_percent", 80, 1, 100)
    }

    @JvmField
    val WARNING_SOUND = buildClientConfig {
        comment("Beep while a warning is shown")
        comment("Пищать, пока показывается предупреждение")
        define("warning_sound", true).also { pop(); pop() }
    }
}
