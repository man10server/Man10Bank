package red.man10.man10bank.util

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.plugin.java.JavaPlugin

/**
 * チャットに出す数行のまとまり。文字だけの行と、クリックできるボタンを並べた行を、足した順に送る。
 * - すべての行にプレフィックスを付ける。
 * - 非メインスレッドから送っても、全行を1回でメインスレッドへ渡すので、行の順番は入れ替わらない。
 */
class ChatLines {

    private val lines = mutableListOf<Component>()

    /** 文字だけの行（§ の色コードが使える）。空行は足さない。 */
    fun text(line: String): ChatLines {
        if (line.isNotBlank()) lines += LEGACY.deserialize(Messages.PREFIX + line)
        return this
    }

    fun texts(lines: Iterable<String>): ChatLines {
        lines.forEach { text(it) }
        return this
    }

    /** ボタンやラベルを空白区切りで横に並べた行。 */
    fun row(vararg parts: Component): ChatLines {
        if (parts.isEmpty()) return this
        var line: Component = LEGACY.deserialize(Messages.PREFIX)
        parts.forEachIndexed { index, part ->
            if (index > 0) line = line.append(Component.space())
            line = line.append(part)
        }
        lines += line
        return this
    }

    fun send(plugin: JavaPlugin, sender: CommandSender) {
        val snapshot = lines.toList()
        if (Bukkit.isPrimaryThread()) {
            snapshot.forEach(sender::sendMessage)
        } else {
            plugin.server.scheduler.runTask(plugin, Runnable { snapshot.forEach(sender::sendMessage) })
        }
    }

    companion object {
        private val LEGACY = LegacyComponentSerializer.legacySection()

        /** クリックするとコマンドをそのまま実行するボタン。 */
        fun runButton(label: String, command: String, hover: String): Component =
            LEGACY.deserialize(label)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)))

        /** クリックするとチャット欄にコマンドを入力した状態にするボタン（続きをプレイヤーが打つ）。 */
        fun suggestButton(label: String, command: String, hover: String): Component =
            LEGACY.deserialize(label)
                .clickEvent(ClickEvent.suggestCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)))

        /** ボタンの横に置く、クリックできない文字。 */
        fun label(text: String): Component = LEGACY.deserialize(text)
    }
}
