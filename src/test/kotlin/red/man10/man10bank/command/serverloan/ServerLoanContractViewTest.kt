package red.man10.man10bank.command.serverloan

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import red.man10.man10bank.api.model.response.ServerLoanContract
import red.man10.man10bank.api.model.response.ServerLoanLinkRequest
import red.man10.man10bank.api.model.response.ServerLoanMember
import java.util.UUID

@DisplayName("ServerLoanContractView のテスト")
class ServerLoanContractViewTest {

    private val owner = UUID.fromString("9c4161a9-0f5f-4317-835c-0bb196a7defa")
    private val member = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val other = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @Test
    @DisplayName("誰も追加していないリボは、本人のリボでサブ垢・連帯保証人なしと表示する")
    fun ownLoanWithoutMembers() {
        val contract = ServerLoanContract(ownerUuid = owner.toString(), ownerPlayer = "owner")

        assertFalse(ServerLoanContractView.isShared(contract))
        assertFalse(ServerLoanContractView.isMember(contract, owner))
        assertNull(ServerLoanContractView.inviterName(contract))
        assertEquals(
            listOf("§bリボの本垢: §fowner §7（本人）", "§bサブ垢・連帯保証人: §7なし"),
            ServerLoanContractView.lines(contract, owner, "owner"),
        )
    }

    @Test
    @DisplayName("追加された側から見ると、本垢のリボに参加中と表示する。運営が登録した場合は登録者を添える")
    fun memberSeesOwnersLoan() {
        val contract = ServerLoanContract(
            ownerUuid = owner.toString().uppercase(),
            ownerPlayer = "owner",
            members = listOf(
                ServerLoanMember(uuid = member.toString(), player = "member", linkedBy = "admin"),
                ServerLoanMember(uuid = other.toString(), player = "other", linkedBy = "other"),
            ),
        )

        assertTrue(ServerLoanContractView.isShared(contract))
        assertTrue(ServerLoanContractView.isMember(contract, member))
        assertFalse(ServerLoanContractView.isMember(contract, owner))
        assertEquals(listOf("member", "other"), ServerLoanContractView.memberNames(contract))
        assertEquals(
            listOf(
                "§bリボの本垢: §fowner §7（member は参加中）",
                "§bサブ垢・連帯保証人:",
                "§7- §fmember §8(運営 admin が登録)",
                "§7- §fother",
            ),
            ServerLoanContractView.lines(contract, member, "member"),
        )
    }

    @Test
    @DisplayName("本垢には相手の確認待ちの依頼を表示する。名前が無ければUUIDを出す")
    fun ownerSeesPendingInvites() {
        val contract = ServerLoanContract(
            ownerUuid = owner.toString(),
            ownerPlayer = "owner",
            pendingRequests = listOf(ServerLoanMember(uuid = member.toString(), player = "")),
        )

        assertEquals(listOf(member.toString()), ServerLoanContractView.pendingNames(contract))
        assertEquals(
            listOf(
                "§bリボの本垢: §fowner §7（本人）",
                "§bサブ垢・連帯保証人: §7なし",
                "§e相手の確認待ち:",
                "§7- §f$member",
            ),
            ServerLoanContractView.lines(contract, owner, "owner"),
        )
        // 取り消すボタンと並べて別に出す場合は、確認待ちの行を含めない
        assertEquals(
            listOf("§bリボの本垢: §fowner §7（本人）", "§bサブ垢・連帯保証人: §7なし"),
            ServerLoanContractView.lines(contract, owner, "owner", showPending = false),
        )
    }

    @Test
    @DisplayName("追加を依頼された側には、届いている依頼を表示する")
    fun invitedPlayerSeesInvite() {
        val contract = ServerLoanContract(
            ownerUuid = member.toString(),
            ownerPlayer = "member",
            outgoingRequest = ServerLoanLinkRequest(ownerUuid = owner.toString(), ownerPlayer = "owner"),
        )

        assertEquals("owner", ServerLoanContractView.inviterName(contract))
        assertEquals(
            listOf(
                "§bリボの本垢: §fmember §7（本人）",
                "§bサブ垢・連帯保証人: §7なし",
                "§e届いている依頼: §fowner §eのリボへの追加",
            ),
            ServerLoanContractView.lines(contract, member, "member"),
        )
    }
}
