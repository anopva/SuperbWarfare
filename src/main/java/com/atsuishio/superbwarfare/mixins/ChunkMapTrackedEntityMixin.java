package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.lang.reflect.Field;

/**
 * Ваниль не передаёт клиенту сущность дальше (view-distance - 1) чанков от игрока, как бы велик ни был трекинг-радиус типа.
 * Для Wing Drone этот потолок снимается: аппарат виден оператору, пока он в пределах дальности управления
 * (см. WingDroneEntity.currentControlRange), которая больше, чем у FPV и A-10.
 *
 * Имя метода переводится в SRG через refmap (аннотационный процессор Mixin), вручную SRG-имя не прописано.
 * Поле с сущностью берётся
 * рефлексией по типу (без @Shadow, чтобы несовпадение имени поля не роняло загрузку), require = 0: если цель не найдена,
 * миксин молча пропускается, и просто действует обычный потолок ванили.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class ChunkMapTrackedEntityMixin {

    private static Field superbwarfare$entityField;
    private static boolean superbwarfare$entityFieldSearched;

    private static Entity superbwarfare$entityOf(Object tracked) {
        try {
            if (!superbwarfare$entityFieldSearched) {
                superbwarfare$entityFieldSearched = true;
                for (Field field : tracked.getClass().getDeclaredFields()) {
                    if (field.getType() == Entity.class) {
                        field.setAccessible(true);
                        superbwarfare$entityField = field;
                        break;
                    }
                }
            }
            return superbwarfare$entityField == null ? null : (Entity) superbwarfare$entityField.get(tracked);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Redirect(
            method = "updatePlayer",
            at = @At(value = "INVOKE", target = "Ljava/lang/Math;min(II)I", remap = false),
            require = 0
    )
    private int superbwarfare$wingDroneTrackingRange(int effectiveRange, int viewLimit) {
        if (superbwarfare$entityOf(this) instanceof WingDroneEntity) return effectiveRange;
        return Math.min(effectiveRange, viewLimit);
    }
}
