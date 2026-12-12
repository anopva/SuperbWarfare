package com.atsuishio.superbwarfare.mixins;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Доступ к счётчику ID сущностей: составной сущности (пусковая Wing Drone) нужно зарезервировать номера для частей,
 * иначе их получат следующие созданные сущности. Ваниль делает то же самое в конструкторе EnderDragon.
 */
@Mixin(Entity.class)
public interface EntityIdCounterAccessor {
    @Accessor("ENTITY_COUNTER")
    static AtomicInteger superbwarfare$getEntityCounter() {
        throw new AssertionError();
    }
}
