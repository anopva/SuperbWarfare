package com.atsuishio.superbwarfare.tools

import com.mojang.logging.LogUtils
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.piston.*
import net.minecraft.world.level.block.state.BlockState
import net.minecraftforge.registries.ForgeRegistries
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Избирательная защита редстоун-блоков от взрывов гранат, RPG-снарядов и уничтожения дрона.
 *
 * Защита включается только для этих взрывов (см. [isProtectedAmmo] и флаг
 * `CustomExplosion.Builder.protectRedstone`). Все остальные взрывы мода работают как раньше.
 *
 * Решение принимается по мощности взрыва, а не по расстоянию до блока: если взрыв не способен
 * разрушить оба эталонных блока (steel и lead), блоки из [isProtectedBlock] не разрушаются;
 * если способен, разрушаются как обычно.
 */
object RedstoneBlastProtection {
    private val LOGGER = LogUtils.getLogger()

    /**
     * Простые имена классов боеприпасов, чьи взрывы защищают редстоун.
     * Проверка идёт по имени класса и всех его родителей, поэтому наследники тоже подходят.
     * Если какой-то боеприпас не защищает блоки, проверьте здесь написание его класса.
     */
    private val PROTECTED_AMMO_CLASS_NAMES = setOf(
        "HandGrenadeEntity",
        "RgoGrenadeEntity",
        "GunGrenadeEntity",
        "RpgRocketStandardEntity",
        "RpgRocketTBGEntity",
    )

    /** Эталонные блоки. Если id другие, исправьте здесь. */
    private val REFERENCE_BLOCK_IDS = listOf(
        ResourceLocation("superbwarfare", "steel_block"),
        ResourceLocation("superbwarfare", "lead_block"),
    )

    /**
     * Коэффициент силы в эпицентре: в CustomExplosion.explodeBlocks сила блока равна
     * radius * (0.25 + random * 0.15) * 0.02 * damage. Для детерминированной оценки берём
     * середину диапазона случайного множителя: (0.25 + 0.40) / 2.
     */
    private const val FORCE_FACTOR = 0.325f
    private const val FORCE_SCALE = 0.02f

    private val ammoCache = ConcurrentHashMap<Class<*>, Boolean>()

    /** Сила, которую взрыв должен превысить, чтобы разрушить оба эталонных блока. null, если эталоны не найдены. */
    private val requiredPower: Float? by lazy { computeRequiredPower() }

    /** Это граната или RPG-снаряд из списка защищённых боеприпасов. */
    @JvmStatic
    fun isProtectedAmmo(entity: Entity?): Boolean {
        if (entity == null) return false
        return ammoCache.computeIfAbsent(entity.javaClass) { clazz ->
            var current: Class<*>? = clazz
            var found = false
            while (current != null && current != Any::class.java) {
                if (current.simpleName in PROTECTED_AMMO_CLASS_NAMES) {
                    found = true
                    break
                }
                current = current.superclass
            }
            found
        }
    }

    /** Блоки, которые защищаются от слабых взрывов. */
    @JvmStatic
    fun isProtectedBlock(state: BlockState): Boolean {
        val block = state.block
        return block is RedStoneWireBlock            // редстоуновая пыль
                || block === Blocks.REDSTONE_BLOCK   // редстоуновый блок
                || block is RepeaterBlock            // повторители
                || block is ComparatorBlock          // компараторы
                || block is RedstoneTorchBlock       // факелы, включая настенные
                || block is PistonBaseBlock          // обычные и липкие поршни
                || block is PistonHeadBlock          // головки поршней
                || block is MovingPistonBlock        // движущиеся поршни
                || block is ButtonBlock              // кнопки
                || block is LeverBlock               // рычаги
                || block is SignBlock                // таблички: обычные, настенные, подвесные
                || block is BasePressurePlateBlock   // нажимные плиты (обычные и весовые)
                || block is ObserverBlock            // наблюдатели
                || block is DaylightDetectorBlock    // датчики дневного света
                || block is TripWireHookBlock        // крюки натяжения
                || block is DispenserBlock           // раздатчики и выбрасыватели
                || block is ChestBlock               // сундуки, включая сундуки-ловушки
                || block === Blocks.IRON_BARS        // железные решётки
    }

    /**
     * Способен ли взрыв с такими радиусом и уроном разрушить оба эталонных блока.
     * Если эталоны не найдены, возвращает true, то есть защита отключается и поведение остаётся прежним.
     */
    @JvmStatic
    fun breaksReferenceBlocks(radius: Float, damage: Float): Boolean {
        val required = requiredPower ?: return true
        return radius * FORCE_FACTOR * FORCE_SCALE * damage > required
    }

    private fun computeRequiredPower(): Float? {
        var required = 0f
        val parts = ArrayList<String>()
        for (id in REFERENCE_BLOCK_IDS) {
            if (!ForgeRegistries.BLOCKS.containsKey(id)) {
                LOGGER.warn("[SBW redstone protection] reference block {} not found, protection is disabled", id)
                return null
            }
            val block = ForgeRegistries.BLOCKS.getValue(id) ?: return null
            val resistance = CustomExplosion.blockResistance(block.defaultBlockState())
            parts.add("$id=$resistance")
            // Отрицательное сопротивление значит неразрушимый блок: порог недостижим
            required = if (resistance < 0f) Float.POSITIVE_INFINITY else max(required, resistance)
        }
        LOGGER.info(
            "[SBW redstone protection] reference resistance: {}; explosion power must exceed {} to break protected blocks",
            parts.joinToString(", "), required
        )
        return required
    }
}
