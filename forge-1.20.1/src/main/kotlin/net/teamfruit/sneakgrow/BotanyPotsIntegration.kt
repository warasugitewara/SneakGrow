package net.teamfruit.sneakgrow

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraftforge.fml.ModList
import java.lang.reflect.Method

/**
 * Botany Pots (Forge 1.20.1 / 13.x) のポットを成長させるための連携。
 *
 * ポットのブロック (`BlockBotanyPot`) は [net.minecraft.world.level.block.BonemealableBlock] を
 * 実装しておらず、成長 tick は BlockEntity 側で管理されている。そのため通常の骨粉処理では反応しない。
 *
 * ここでは本家 `BlockBotanyPot#use` が肥料を受け付ける条件と、骨粉の肥料
 * (`BasicFertilizer#apply`、`data/botanypots/recipes/minecraft/fertilizer/bonemeal.json`) と同じ
 * 成長量の加算を、`BlockEntityBotanyPot` の公開メソッド経由で再現する。
 * ただし本家は「手に持っている骨粉を 1 個消費する」実装なので、その部分だけは行わない。
 *
 * 13.x は NeoForge 1.21.1 版 (21.x) と API が別物で、クールダウンや「最後の 20 tick を残す」
 * 仕組みは無い。手で骨粉を使ったときと同じく、成長を収穫状態まで進められる。
 *
 * ビルド時に Botany Pots へ依存しないよう、呼び出しはリフレクションで行う。
 * [probe] でメソッドの存在を先に確認し、1 つでも欠けていれば警告を出して連携ごと無効化する
 * (成長処理そのものは止めない)。
 */
object BotanyPotsIntegration {
    const val MOD_ID = "botanypots"

    private const val POT_BLOCK_ENTITY_CLASS = "net.darkhax.botanypots.block.BlockEntityBotanyPot"

    /** 解決済みのリフレクション情報。全て揃ったときだけ生成される。 */
    private class Api(
        val potClass: Class<*>,
        val areGrowthConditionsMet: Method,
        val getGrowthTime: Method,
        val isCropHarvestable: Method,
        val addGrowth: Method,
    )

    @Volatile
    private var api: Api? = null

    /** 連携が有効か。Botany Pots 未導入、または API が想定と異なる場合は false。 */
    val isAvailable: Boolean
        get() = api != null

    /**
     * Botany Pots の API を解決する。全MODのロード後に 1 度だけ呼ぶ。
     */
    fun probe() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            SneakGrow.LOGGER.info("Botany Pots が見つからないため、連携を無効のままにします")
            return
        }

        api = try {
            val potClass = Class.forName(POT_BLOCK_ENTITY_CLASS)
            Api(
                potClass = potClass,
                areGrowthConditionsMet = potClass.getMethod("areGrowthConditionsMet"),
                getGrowthTime = potClass.getMethod("getGrowthTime"),
                isCropHarvestable = potClass.getMethod("isCropHarvestable"),
                addGrowth = potClass.getMethod("addGrowth", Int::class.javaPrimitiveType),
            )
        } catch (e: ReflectiveOperationException) {
            warnUnavailable(e)
            null
        } catch (e: LinkageError) {
            warnUnavailable(e)
            null
        }

        if (api != null) {
            SneakGrow.LOGGER.info("Botany Pots を検出したため、ポットの成長に対応します")
        }
    }

    private fun warnUnavailable(cause: Throwable) {
        SneakGrow.LOGGER.warn(
            "Botany Pots は導入されていますが API が想定と異なるため、連携を無効化します: {}",
            cause.toString(),
        )
    }

    /**
     * [pos] のブロックが Botany Pots のポットであれば成長を進める。
     *
     * @return 成長させた場合のみ true
     */
    fun tryGrow(level: ServerLevel, pos: BlockPos, settings: Settings): Boolean {
        val api = this.api ?: return false
        val pot = level.getBlockEntity(pos) ?: return false
        if (!api.potClass.isInstance(pot)) return false

        return try {
            // 本家 BlockBotanyPot#use が肥料を受け付ける条件と同じ
            if (api.areGrowthConditionsMet.invoke(pot) != true) return false
            if ((api.getGrowthTime.invoke(pot) as Int) <= 0) return false
            if (api.isCropHarvestable.invoke(pot) == true) return false

            val minGrowth = settings.botanyPotsMinGrowthTicks
            val maxGrowth = maxOf(minGrowth, settings.botanyPotsMaxGrowthTicks)
            // BasicFertilizer#apply と同じく両端を含む一様乱数
            val growth = level.random.nextIntBetweenInclusive(minGrowth, maxGrowth)

            // addGrowth は内部で markDirty を呼び、クライアントへの同期まで行う
            api.addGrowth.invoke(pot, growth)
            true
        } catch (e: ReflectiveOperationException) {
            disableAfterFailure(e)
            false
        } catch (e: LinkageError) {
            disableAfterFailure(e)
            false
        }
    }

    private fun disableAfterFailure(cause: Throwable) {
        api = null
        SneakGrow.LOGGER.error("Botany Pots の成長処理に失敗したため、連携を無効化します", cause)
    }
}
