package net.teamfruit.sneakgrow

import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.AgeableMob
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.BonemealableBlock
import net.minecraft.world.level.block.GrassBlock
import net.minecraft.world.level.block.MossBlock
import net.minecraft.world.level.block.NetherrackBlock
import net.minecraft.world.level.block.NyliumBlock
import net.minecraft.world.level.block.SaplingBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.player.BonemealEvent
import net.minecraftforge.event.entity.player.PlayerEvent
import net.minecraftforge.event.server.ServerStoppedEvent
import net.minecraftforge.eventbus.api.Event
import java.util.UUID

/**
 * スニークを検知して周囲の成長を進める本体。
 *
 * Paper 版は `PlayerToggleSneakEvent` を起点にしていたが、Forge に同等のイベントが
 * ないため [TickEvent.PlayerTickEvent] (END フェーズ) でスニーク状態をポーリングし、
 * 状態の変化をトグルとして扱う。クールダウンとトグル消費の構造は Paper 版と同じなので、
 * 「スニークの切り替え1回につき最大1回、クールダウン間隔で成長が起きる」挙動が保たれる。
 */
object SneakHandler {
    private class PlayerState {
        var isSneaking = false
        var isSneaked = false
        var ticksLastCheck = 0L
    }

    private val states = HashMap<UUID, PlayerState>()

    fun onPlayerTick(event: TickEvent.PlayerTickEvent) {
        // NeoForge 版の PlayerTickEvent.Post に相当する
        if (event.phase != TickEvent.Phase.END) return
        val player = event.player as? ServerPlayer ?: return
        onAction(player)
    }

    fun onPlayerLoggedOut(event: PlayerEvent.PlayerLoggedOutEvent) {
        states.remove(event.entity.uuid)
    }

    fun onServerStopped(@Suppress("UNUSED_PARAMETER") event: ServerStoppedEvent) {
        states.clear()
    }

    private fun onAction(player: ServerPlayer) {
        val level = player.level() as? ServerLevel ?: return
        val settings = Config.settings
        val state = states.getOrPut(player.uuid) { PlayerState() }

        val ticksNow = level.gameTime
        if (ticksNow - state.ticksLastCheck >= settings.cooldownTicks) {
            state.ticksLastCheck = ticksNow

            if (state.isSneaked) {
                grow(player, level, settings)
                state.isSneaked = false
            }
        }

        val isSneaking = player.isShiftKeyDown
        if (state.isSneaking != isSneaking) {
            state.isSneaking = isSneaking
            state.isSneaked = true
        }
    }

    private fun grow(player: ServerPlayer, level: ServerLevel, settings: Settings) {
        if (settings.growSaplings || settings.growCrops) {
            growBlocks(player, level, settings)
        }
        if (settings.growMobs) {
            growMobs(player, level, settings)
        }
    }

    private fun growBlocks(player: ServerPlayer, level: ServerLevel, settings: Settings) {
        if (settings.blockPercentage <= 0.0) return

        val random = level.random
        val origin = player.blockPosition()
        val cursor = BlockPos.MutableBlockPos()
        var grown = 0

        for (dx in -settings.blockRadius..settings.blockRadius) {
            for (dy in -settings.blockHeight..settings.blockHeight) {
                for (dz in -settings.blockRadius..settings.blockRadius) {
                    // Paper 版は候補ブロックを列挙してから確率を引いていたが、抽選と
                    // 判定は互いに独立なので順序を入れ替えても分布は変わらない。
                    // 先に引くことで大半の座標で BlockState の取得自体を省ける。
                    if (random.nextFloat() >= settings.blockPercentage) continue

                    cursor.set(origin.x + dx, origin.y + dy, origin.z + dz)
                    // 未ロードチャンクへ触れてチャンク生成を誘発しないようにする
                    if (!level.isLoaded(cursor)) continue

                    if (!tryGrowBlock(player, level, cursor.immutable(), level.getBlockState(cursor), settings)) {
                        continue
                    }

                    if (++grown >= settings.maxBlocksPerTrigger) return
                }
            }
        }
    }

    /**
     * 1.21.1 の `BonemealableBlock.Type.NEIGHBOR_SPREADER` に相当するブロックか。
     *
     * 1.20.1 の [BonemealableBlock] には `getType()` が存在しないため、1.21.1 で
     * `getType()` を NEIGHBOR_SPREADER に上書きしているバニラのクラス
     * (草ブロック・苔ブロック・ネザーラック・ナイリウム) で判定する。
     */
    private fun isNeighborSpreader(block: Block): Boolean =
        block is GrassBlock || block is MossBlock || block is NetherrackBlock || block is NyliumBlock

    /** @return 骨粉が適用された (あるいは他MODが適用済みとして処理した) 場合 true */
    private fun tryGrowBlock(
        player: ServerPlayer,
        level: ServerLevel,
        pos: BlockPos,
        blockState: BlockState,
        settings: Settings,
    ): Boolean {
        val block = blockState.block

        // BLOCK は DefaultedRegistry なので、未登録でも既定キーが返り null にはならない
        val id = BuiltInRegistries.BLOCK.getKey(block)
        if (!settings.isAllowed(id)) return false

        val bonemealable = block as? BonemealableBlock
            // Botany Pots のように BonemealableBlock を実装しない栽培ブロックの受け皿
            ?: return tryGrowBotanyPot(player, level, pos, blockState, settings)

        val isSapling = block is SaplingBlock
        if (isSapling && !settings.growSaplings) return false
        if (!isSapling && !settings.growCrops) return false

        // 草ブロックのように「周囲に生やす」タイプを除外する
        if (settings.requireGrowerType && isNeighborSpreader(block)) return false

        if (settings.fireBonemealEvent) {
            val event = BonemealEvent(player, level, pos, blockState, ItemStack.EMPTY)
            // Forge の BonemealEvent は「キャンセル = 骨粉の使用拒否」「Result.ALLOW = 他MODが
            // 処理済み」を表す (ForgeEventFactory#onApplyBonemeal と同じ解釈)。
            // NeoForge 版の「isCanceled なら isSuccessful を返す」に相当する。
            if (MinecraftForge.EVENT_BUS.post(event)) return false
            if (event.result == Event.Result.ALLOW) return true
        }

        // Paper 版の Block#applyBoneMeal と同じ手順
        if (!bonemealable.isValidBonemealTarget(level, pos, blockState, false)) return false
        // Mystical Agriculture の作物のように isBonemealSuccess が常に false のブロックは、
        // force 設定に載っている場合のみ成功判定を飛ばす。
        // isValidBonemealTarget は飛ばさないので、MOD 独自の成長条件は守られる。
        if (!settings.isForced(id) &&
            !bonemealable.isBonemealSuccess(level, level.random, pos, blockState)
        ) {
            return false
        }
        bonemealable.performBonemeal(level, level.random, pos, blockState)

        spawnGrowParticles(level, pos, settings)
        return true
    }

    /** @return Botany Pots のポットを成長させた場合のみ true */
    private fun tryGrowBotanyPot(
        player: ServerPlayer,
        level: ServerLevel,
        pos: BlockPos,
        blockState: BlockState,
        settings: Settings,
    ): Boolean {
        if (!settings.growCrops || !settings.botanyPotsEnabled) return false
        if (!BotanyPotsIntegration.isAvailable) return false

        // 骨粉が効くブロックとして扱うため、保護MOD等に拒否の機会を与える点は同じにする
        if (settings.fireBonemealEvent) {
            val event = BonemealEvent(player, level, pos, blockState, ItemStack.EMPTY)
            if (MinecraftForge.EVENT_BUS.post(event)) return false
            if (event.result == Event.Result.ALLOW) return true
        }

        if (!BotanyPotsIntegration.tryGrow(level, pos, settings)) return false

        spawnGrowParticles(level, pos, settings)
        return true
    }

    private fun spawnGrowParticles(level: ServerLevel, pos: BlockPos, settings: Settings) {
        if (!settings.showParticles) return
        level.sendParticles(
            ParticleTypes.HAPPY_VILLAGER,
            pos.x + 0.5,
            pos.y + 0.5,
            pos.z + 0.5,
            5,
            0.3,
            0.3,
            0.3,
            0.0,
        )
    }

    private fun growMobs(player: ServerPlayer, level: ServerLevel, settings: Settings) {
        if (settings.mobPercentage <= 0.0) return

        val diameter = settings.mobRadius.toDouble() * 2.0
        val area = AABB.ofSize(player.position(), diameter, diameter, diameter)
        // Paper 版の「!isAdult() || !canBreed()」は CraftBukkit 実装上「age != 0」と等価
        val mobs = level.getEntitiesOfClass(AgeableMob::class.java, area) { it.age != 0 }

        for (mob in mobs) {
            if (level.random.nextFloat() >= settings.mobPercentage) continue

            val age = mob.age
            mob.age = when {
                // CraftBukkit の setBreed(true) は setAge(0) なので、
                // Paper 版は成功時に即座に成体化 + 繁殖可能化していた
                settings.mobInstantGrow -> 0
                age < 0 -> minOf(0, age + settings.mobAgeStep)
                else -> maxOf(0, age - settings.mobAgeStep)
            }

            if (settings.showParticles) {
                level.sendParticles(
                    ParticleTypes.HAPPY_VILLAGER,
                    mob.x,
                    mob.y + mob.bbHeight * 0.5,
                    mob.z,
                    5,
                    0.2,
                    0.2,
                    0.2,
                    0.0,
                )
            }
        }
    }
}
