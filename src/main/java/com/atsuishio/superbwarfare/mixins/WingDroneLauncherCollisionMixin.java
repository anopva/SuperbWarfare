package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.level.EntityGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Пусковая «Wing Drone» твёрдая по форме модели: несколько коробок одной сущности добавляются в обычные коллизии мира.
 *
 * Вызов EntityGetter.super.getEntityCollisions(...) здесь нельзя: после переноса миксина в Level он превращается в
 * invokespecial с интерфейсным символом и роняет игру с IncompatibleClassChangeError. Поэтому ванильная часть
 * (коробки обычных сущностей) повторена прямо в методе.
 */
@Mixin(Level.class)
public abstract class WingDroneLauncherCollisionMixin implements EntityGetter {

    @Override
    public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB box) {
        List<VoxelShape> vanilla;
        if (box.getSize() < 1.0E-7D) {
            vanilla = List.of();
        } else {
            Predicate<Entity> predicate = entity == null
                    ? EntitySelector.CAN_BE_COLLIDED_WITH
                    : EntitySelector.NO_SPECTATORS.and(entity::canCollideWith);
            List<? extends Entity> found = this.getEntities(entity, box.inflate(1.0E-7D), predicate);
            if (found.isEmpty()) {
                vanilla = List.of();
            } else {
                List<VoxelShape> shapes = new ArrayList<>(found.size());
                for (Entity other : found) {
                    shapes.add(Shapes.create(other.getBoundingBox()));
                }
                vanilla = shapes;
            }
        }
        return WingDroneLauncherEntity.appendCollisionShapes((Level) (Object) this, entity, box, vanilla);
    }
}
