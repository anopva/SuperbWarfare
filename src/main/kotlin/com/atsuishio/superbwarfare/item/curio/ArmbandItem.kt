package com.atsuishio.superbwarfare.item.curio

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.BannerItem
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.block.Block
import top.theillusivec4.curios.api.CuriosApi
import top.theillusivec4.curios.api.SlotContext
import top.theillusivec4.curios.api.type.capability.ICurioItem

/**
 * Нарукавная повязка (шеврон). Наследует BannerItem, поэтому ткацкий станок
 * принимает её как обычный флаг: цвет красителя и узоры меняются так же.
 * Носится в Curios-слоте armband (вкладка рядом с «Жетоном»).
 */
class ArmbandItem(dye: DyeColor) : BannerItem(standing(dye), wall(dye), Properties().stacksTo(16)), ICurioItem {

    // Повязку нельзя поставить как флаг
    override fun useOn(context: UseOnContext): InteractionResult = InteractionResult.PASS

    // Блоки принадлежат ванильным флагам: не трогаем карту Block -> Item
    override fun registerBlocks(map: MutableMap<Block, Item>, item: Item) {}

    override fun removeFromBlockToItemMap(map: MutableMap<Block, Item>, item: Item) {}

    // Иначе BlockItem берёт название у блока («Белый флаг»)
    override fun getDescriptionId(): String = getOrCreateDescriptionId()

    override fun canEquip(slotContext: SlotContext, stack: ItemStack?): Boolean {
        return CuriosApi.getCuriosInventory(slotContext.entity)
            .map { it.findFirstCurio { s -> s.item is ArmbandItem }.isEmpty }
            .orElse(true)
    }

    override fun canEquipFromUse(slotContext: SlotContext, stack: ItemStack?): Boolean = true

    companion object {
        private fun standing(dye: DyeColor): Block =
            BuiltInRegistries.BLOCK.get(ResourceLocation("minecraft", "${dye.serializedName}_banner"))

        private fun wall(dye: DyeColor): Block =
            BuiltInRegistries.BLOCK.get(ResourceLocation("minecraft", "${dye.serializedName}_wall_banner"))
    }
}
