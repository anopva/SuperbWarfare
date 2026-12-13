package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.WingDroneEntity;
import com.atsuishio.superbwarfare.event.WingDroneChunkStreamer;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.util.Set;

/**
 * Ваниль не передаёт клиенту сущность дальше (view-distance - 1) чанков от игрока, как бы велик ни был трекинг-радиус типа.
 * Для Wing Drone этот потолок снимается: аппарат виден оператору, пока он в пределах дальности управления
 * (см. WingDroneEntity.currentControlRange), которая больше, чем у FPV и A-10.
 *
 * Имя метода переводится в SRG через refmap (аннотационный процессор Mixin), вручную SRG-имя не прописано.
 * Поле с сущностью берётся
 * рефлексией по типу (без @Shadow, чтобы несовпадение имени поля не роняло загрузку), require = 0: если цель не найдена,
 * миксин молча пропускается, и просто действует обычный потолок ванили.
 *
 * Вторая часть: пока оператор смотрит в монитор Wing Drone, мобы, игроки и техника вокруг аппарата тоже считаются
 * видимыми ему (см. WingDroneChunkStreamer.isInDroneView), а не только те, что рядом с самим оператором.
 * Для них видимость добавляется здесь, всё остальное (и удаление тех, что вышли из обоих радиусов) делает ваниль.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class ChunkMapTrackedEntityMixin {

    private static Field superbwarfare$entityField;
    private static boolean superbwarfare$entityFieldSearched;
    private static Field superbwarfare$seenByField;
    private static Field superbwarfare$serverEntityField;
    private static boolean superbwarfare$trackFieldsSearched;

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

    @SuppressWarnings("unchecked")
    private static boolean superbwarfare$pair(Object tracked, ServerPlayer player) {
        try {
            if (!superbwarfare$trackFieldsSearched) {
                superbwarfare$trackFieldsSearched = true;
                for (Field field : tracked.getClass().getDeclaredFields()) {
                    if (superbwarfare$seenByField == null && field.getType() == Set.class) {
                        field.setAccessible(true);
                        superbwarfare$seenByField = field;
                    } else if (superbwarfare$serverEntityField == null && field.getType() == ServerEntity.class) {
                        field.setAccessible(true);
                        superbwarfare$serverEntityField = field;
                    }
                }
            }
            if (superbwarfare$seenByField == null || superbwarfare$serverEntityField == null) return false;
            Set<ServerPlayerConnection> seenBy = (Set<ServerPlayerConnection>) superbwarfare$seenByField.get(tracked);
            ServerEntity serverEntity = (ServerEntity) superbwarfare$serverEntityField.get(tracked);
            if (seenBy == null || serverEntity == null) return false;
            if (seenBy.add(player.connection)) {
                serverEntity.addPairing(player);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Inject(method = "updatePlayer", at = @At("HEAD"), cancellable = true, require = 0)
    private void superbwarfare$droneViewTracking(ServerPlayer player, CallbackInfo ci) {
        Entity entity = superbwarfare$entityOf(this);
        if (entity == null || entity == player || entity instanceof WingDroneEntity) return;
        if (!WingDroneChunkStreamer.isInDroneView(player, entity)) return;
        if (superbwarfare$pair(this, player)) ci.cancel();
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
