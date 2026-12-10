package com.atsuishio.superbwarfare.compat.jade.providers

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.compat.jade.elements.WrenchHealthElement
import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity
import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import snownee.jade.api.EntityAccessor
import snownee.jade.api.IEntityComponentProvider
import snownee.jade.api.IServerDataProvider
import snownee.jade.api.ITooltip
import snownee.jade.api.config.IPluginConfig

/**
 * Здоровье «Wing Drone» и её пусковой в подсказке Jade: тот же элемент (гаечный ключ и «здоровье/максимум»),
 * что и у миномёта, FPV-дрона и остальной техники (см. [VehicleInfoProvider]).
 *
 * Текущее здоровье считает только сервер, поэтому оно приходит серверными данными Jade.
 * Максимум берётся из серверного конфига, который синхронизируется с клиентом (то же, что делает getMaxHealth()).
 */
object WingDroneInfoProvider : IEntityComponentProvider, IServerDataProvider<EntityAccessor> {
    private val ID = loc("wing_drone_info")
    private const val KEY_HEALTH = "WingHealth"
    private const val KEY_MAX_HEALTH = "WingMaxHealth"

    override fun appendServerData(data: CompoundTag, accessor: EntityAccessor) {
        when (val entity = accessor.entity) {
            is WingDroneEntity -> {
                data.putFloat(KEY_HEALTH, entity.getHealth())
                data.putFloat(KEY_MAX_HEALTH, entity.getMaxHealth())
            }

            is WingDroneLauncherEntity -> {
                data.putFloat(KEY_HEALTH, entity.getHealth())
                data.putFloat(KEY_MAX_HEALTH, entity.getMaxHealth())
            }
        }
    }

    override fun appendTooltip(tooltip: ITooltip, accessor: EntityAccessor, config: IPluginConfig?) {
        val data = accessor.serverData
        // Серверные данные приходят с небольшой задержкой: пока их нет, ничего не рисуем, чтобы не мелькало 0/0
        if (!data.contains(KEY_MAX_HEALTH)) return
        tooltip.add(WrenchHealthElement(data.getFloat(KEY_MAX_HEALTH), data.getFloat(KEY_HEALTH)))
    }

    override fun getUid(): ResourceLocation = ID

    override fun getDefaultPriority(): Int = -4501
}
