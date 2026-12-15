package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.misc.WingDroneLauncherEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EntityGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Пусковая «Wing Drone» твёрдая по форме модели: несколько коробок одной сущности добавляются в обычные коллизии мира.
 */
@Mixin(Level.class)
public abstract class WingDroneLauncherCollisionMixin implements EntityGetter {

    @Override
    public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB box) {
        return WingDroneLauncherEntity.appendCollisionShapes(
                (Level) (Object) this, entity, box, EntityGetter.super.getEntityCollisions(entity, box));
    }
}
