package com.atsuishio.superbwarfare.entity.misc

import net.minecraft.nbt.CompoundTag
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraftforge.entity.PartEntity

/**
 * Твёрдая часть пусковой установки (Stage 63).
 *
 * Миномёт твёрдый потому, что движок сам не пускает игрока в его коробку (canBeCollidedWith у сущности с AABB):
 * столкновение решается внутри движения самого игрока, и на клиенте, и на сервере. У установки длинная наклонная
 * рельса, поэтому одной коробки мало: установка состоит из нескольких таких частей (основание, рельса по участкам, сошки),
 * каждая твёрдая точно так же, как миномёт. Части не сохраняются, не выбираются прицелом и не получают урон:
 * удары и взаимодействие по-прежнему идут в саму установку.
 */
class WingDroneLauncherPart(val launcher: WingDroneLauncherEntity) : PartEntity<WingDroneLauncherEntity>(launcher) {

    /** Пока часть не поставлена на место (первый тик установки), она стоит в начале координат и не должна мешать. */
    private var placed = false

    override fun defineSynchedData() {}

    override fun readAdditionalSaveData(compound: CompoundTag) {}

    override fun addAdditionalSaveData(compound: CompoundTag) {}

    override fun canBeCollidedWith(): Boolean = placed && !launcher.isRemoved

    override fun isPickable(): Boolean = false

    override fun isPushable(): Boolean = false

    override fun shouldBeSaved(): Boolean = false

    override fun ignoreExplosion(): Boolean = true

    override fun isInvulnerableTo(source: DamageSource): Boolean = true

    override fun hurt(source: DamageSource, amount: Float): Boolean = false

    /** Клик по твёрдой части (например по плите) работает как клик по самой установке, как у миномёта. */
    override fun interact(player: net.minecraft.world.entity.player.Player, hand: net.minecraft.world.InteractionHand): net.minecraft.world.InteractionResult =
        launcher.interact(player, hand)

    override fun `is`(entity: Entity): Boolean = this === entity || launcher === entity

    /** Стоит ли часть на месте (часть аппарата на рельсе снимается, пока аппарата на пусковой нет). */
    val isPlaced: Boolean get() = placed

    /** Убрать часть: она перестаёт быть твёрдой. */
    fun clear() {
        placed = false
    }

    /** Поставить часть в мировую коробку [box]. */
    fun setBox(box: AABB) {
        val cx = (box.minX + box.maxX) * 0.5
        val cz = (box.minZ + box.maxZ) * 0.5
        this.setPosRaw(cx, box.minY, cz)
        this.xo = cx
        this.yo = box.minY
        this.zo = cz
        this.boundingBox = box
        placed = true
    }
}
