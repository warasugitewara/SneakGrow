package net.teamfruit.sneakgrow

import com.mojang.logging.LogUtils
import net.minecraftforge.event.RegisterCommandsEvent
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.player.PlayerEvent
import net.minecraftforge.event.server.ServerStoppedEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.fml.IExtensionPoint
import net.minecraftforge.fml.ModLoadingContext
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.config.ModConfig
import net.minecraftforge.fml.event.config.ModConfigEvent
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent
import org.slf4j.Logger
import thedarkcolour.kotlinforforge.forge.FORGE_BUS
import thedarkcolour.kotlinforforge.forge.MOD_BUS
import java.util.function.Supplier

/**
 * SneakGrow (Forge / Minecraft 1.20.1) のエントリポイント。
 *
 * ブロック・アイテム・エンティティ・カスタムパケットを一切登録しないため、
 * サーバーにのみ導入すれば動作し、クライアント側への追加は不要。
 */
@Mod(SneakGrow.ID)
object SneakGrow {
    const val ID = "sneakgrow"

    val LOGGER: Logger = LogUtils.getLogger()

    init {
        val context = ModLoadingContext.get()
        context.registerConfig(ModConfig.Type.SERVER, Config.SPEC)

        // サーバー専用MODとして、クライアント側に本MODが無くてもサーバー一覧で
        // 非互換表示にならないようにする (Forge 推奨の IGNORESERVERONLY パターン)。
        context.registerExtensionPoint(
            IExtensionPoint.DisplayTest::class.java,
            Supplier {
                IExtensionPoint.DisplayTest(IExtensionPoint.DisplayTest.IGNORESERVERONLY) { _, _ -> true }
            },
        )

        // Kotlin のメソッド参照は SAM 変換でジェネリクスが失われるため、イベント型を
        // 明示する addListener(EventPriority, Boolean, Class, Consumer) を使う
        // (Forge の EventBus には NeoForge の addListener(Class, Consumer) が無い)。
        MOD_BUS.addListener(EventPriority.NORMAL, false, ModConfigEvent.Loading::class.java, Config::onLoad)
        MOD_BUS.addListener(EventPriority.NORMAL, false, ModConfigEvent.Reloading::class.java, Config::onReload)
        MOD_BUS.addListener(EventPriority.NORMAL, false, FMLCommonSetupEvent::class.java, ::onCommonSetup)

        FORGE_BUS.addListener(EventPriority.NORMAL, false, TickEvent.PlayerTickEvent::class.java, SneakHandler::onPlayerTick)
        FORGE_BUS.addListener(
            EventPriority.NORMAL,
            false,
            PlayerEvent.PlayerLoggedOutEvent::class.java,
            SneakHandler::onPlayerLoggedOut,
        )
        FORGE_BUS.addListener(EventPriority.NORMAL, false, ServerStoppedEvent::class.java, SneakHandler::onServerStopped)
        FORGE_BUS.addListener(
            EventPriority.NORMAL,
            false,
            RegisterCommandsEvent::class.java,
            SneakGrowCommand::onRegisterCommands,
        )
    }

    /** 全MODのロード後に、任意連携が使えるかを確認する。 */
    private fun onCommonSetup(@Suppress("UNUSED_PARAMETER") event: FMLCommonSetupEvent) {
        BotanyPotsIntegration.probe()
    }
}
