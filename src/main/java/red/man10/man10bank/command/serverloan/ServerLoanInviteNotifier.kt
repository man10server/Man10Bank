package red.man10.man10bank.command.serverloan

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import red.man10.man10bank.Man10Bank
import red.man10.man10bank.service.ServerLoanService

/**
 * ログインしたプレイヤーに、リボへの追加（サブ垢の登録・連帯保証人の追加）の依頼が届いていれば知らせる。
 * 依頼は、本垢と追加される側が別のサーバーにいたり、同時にログインしていなかったりしても届くように、
 * 銀行サーバーに保存されている。追加される側は、次にログインしたときにここで気づける。
 */
class ServerLoanInviteNotifier(
    private val plugin: Man10Bank,
    private val scope: CoroutineScope,
    private val service: ServerLoanService,
    private val linkHandler: ServerLoanLinkHandler,
) : Listener {

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        val player = e.player
        if (!service.isEnabled() || !player.hasPermission(PERMISSION)) return

        // ログイン直後の他のメッセージに埋もれないよう、少し待ってから知らせる。
        plugin.server.scheduler.runTaskLater(plugin, Runnable {
            if (!player.isOnline) return@Runnable
            scope.launch {
                // 取得に失敗した場合は知らせない（/mrevo を開けば表示される）。
                val contract = service.contract(player.uniqueId).getOrNull() ?: return@launch
                val inviter = ServerLoanContractView.inviterName(contract) ?: return@launch
                linkHandler.notifyInvite(player, inviter, linkHandler.inviterDebt(contract))
            }
        }, NOTIFY_DELAY_TICKS)
    }

    private companion object {
        const val PERMISSION = "man10bank.serverloan"
        const val NOTIFY_DELAY_TICKS = 20L * 3
    }
}
