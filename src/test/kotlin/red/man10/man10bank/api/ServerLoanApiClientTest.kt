package red.man10.man10bank.api

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import red.man10.man10bank.api.model.response.ServerLoanContract
import red.man10.man10bank.config.ConfigManager.ApiConfig
import red.man10.man10bank.config.ConfigManager.ApiTimeouts
import red.man10.man10bank.net.HttpClientFactory
import java.util.UUID

/**
 * ServerLoanApiClient のテスト（Ktor MockEngine）。
 * - 延滞状態の照会が GET /api/ServerLoan/{uuid}/overdue を呼び、overdue をデコードすること。
 * - 契約の共有（リンク）の各操作が、決められたパスとクエリで呼ばれ、契約の状態をデコードすること。
 * - 旧リボかどうか（legacy）をデコードし、無ければ新しいリボとして扱うこと。
 * - リボ全体の統計が GET /api/ServerLoan/statistics を呼び、累計と支払率をデコードすること。
 * - 延滞中・滞納中のリボの一覧が GET /api/ServerLoan/arrears を呼び、2 つの一覧をデコードすること。
 */
@DisplayName("ServerLoanApiClient のテスト")
class ServerLoanApiClientTest {

    private val uuid = UUID.fromString("9c4161a9-0f5f-4317-835c-0bb196a7defa")
    private val json = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun config(): ApiConfig =
        ApiConfig(
            baseUrl = "http://localhost",
            apiKey = null,
            timeouts = ApiTimeouts(requestMs = 2_000, connectMs = 1_000, socketMs = 2_000),
            retries = 0,
        )

    @Test
    @DisplayName("isOverdueがGET /api/ServerLoan/{uuid}/overdueを呼び、overdueを返す")
    fun isOverdueReadsFlag() = runBlocking {
        var method: HttpMethod? = null
        var path = ""
        val engine = MockEngine { request ->
            method = request.method
            path = request.url.encodedPath
            respond("{\"overdue\":true}", HttpStatusCode.OK, json)
        }
        HttpClientFactory.create(config(), engine).use {
            val result = ServerLoanApiClient(it).isOverdue(uuid)
            assertTrue(result.isSuccess)
            assertEquals(true, result.getOrNull())
        }
        assertEquals(HttpMethod.Get, method)
        assertEquals("/api/ServerLoan/$uuid/overdue", path)
    }

    private val other = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private val contractJson = """
        {"ownerUuid":"$uuid","ownerPlayer":"owner",
         "members":[{"uuid":"$other","player":"member","linkedBy":"admin","requestedAt":"2026-11-27T00:00:00","approvedAt":"2026-11-27T00:00:00"}],
         "pendingRequests":[],
         "outgoingRequest":null}
    """.trimIndent()

    /** リンク系の API を1回呼び、HTTP メソッド・パス・クエリと、デコード結果を返す。 */
    private fun callLinkApi(
        call: suspend ServerLoanApiClient.() -> Result<ServerLoanContract>,
    ): Triple<HttpMethod?, String, Map<String, String>> = runBlocking {
        var method: HttpMethod? = null
        var path = ""
        var query = emptyMap<String, String>()
        val engine = MockEngine { request ->
            method = request.method
            path = request.url.encodedPath
            query = request.url.parameters.names().associateWith { request.url.parameters[it].orEmpty() }
            respond(contractJson, HttpStatusCode.OK, json)
        }
        HttpClientFactory.create(config(), engine).use {
            val contract = ServerLoanApiClient(it).call().getOrThrow()
            assertEquals(uuid.toString(), contract.ownerUuid)
            assertEquals("owner", contract.ownerPlayer)
            assertEquals(listOf("member" to "admin"), contract.members.map { m -> m.player to m.linkedBy })
            assertEquals(null, contract.outgoingRequest)
        }
        Triple(method, path, query)
    }

    @Test
    @DisplayName("contractがGET /api/ServerLoan/{uuid}/contractを呼び、契約の状態を返す")
    fun contractReadsContract() {
        assertEquals(
            Triple(HttpMethod.Get, "/api/ServerLoan/$uuid/contract", emptyMap<String, String>()),
            callLinkApi { contract(uuid) },
        )
    }

    @Test
    @DisplayName("申請・承認・拒否・取り消し・脱退が、対応するパスとクエリでPOSTされる")
    fun linkOperationsPostToExpectedPaths() {
        val base = "/api/ServerLoan/$uuid/link"
        assertEquals(Triple(HttpMethod.Post, "$base/request", mapOf("target" to other.toString())), callLinkApi { requestLink(uuid, other) })
        assertEquals(Triple(HttpMethod.Post, "$base/approve", mapOf("member" to other.toString())), callLinkApi { approveLink(uuid, other) })
        assertEquals(Triple(HttpMethod.Post, "$base/reject", mapOf("member" to other.toString())), callLinkApi { rejectLink(uuid, other) })
        assertEquals(Triple(HttpMethod.Post, "$base/cancel", emptyMap<String, String>()), callLinkApi { cancelLinkRequest(uuid) })
        assertEquals(Triple(HttpMethod.Post, "$base/leave", emptyMap<String, String>()), callLinkApi { leaveLink(uuid) })
    }

    @Test
    @DisplayName("運営の強制リンク・解除が、操作者と枠の初期化の指定を付けてPOSTされる")
    fun forceLinkOperationsSendOperator() {
        val base = "/api/ServerLoan/$uuid/link"
        assertEquals(
            Triple(HttpMethod.Post, "$base/force", mapOf("owner" to other.toString(), "operator" to "admin", "resetLimit" to "true")),
            callLinkApi { forceLink(uuid, other, "admin", resetLimit = true) },
        )
        assertEquals(
            Triple(HttpMethod.Post, "$base/remove", mapOf("operator" to "admin")),
            callLinkApi { forceUnlink(uuid, "admin") },
        )
    }

    @Test
    @DisplayName("getが旧リボのレスポンス（legacy=true）をデコードする")
    fun getDecodesLegacyLoan() = runBlocking {
        val body = """{"id":3,"player":"Alice","uuid":"$uuid","lastPayDate":"2026-11-23T03:00:00","borrowAmount":500000,"principal":500000,"paymentAmount":10000,"stopInterest":true,"legacy":true}"""
        val engine = MockEngine { respond(body, HttpStatusCode.OK, json) }
        HttpClientFactory.create(config(), engine).use {
            val loan = ServerLoanApiClient(it).get(uuid).getOrThrow()
            assertTrue(loan.legacy)
            assertEquals(500000.0, loan.borrowAmount)
            assertEquals(10000.0, loan.paymentAmount)
        }
    }

    @Test
    @DisplayName("getはlegacyが無いレスポンス（以前の銀行サーバー）を新しいリボとして扱う")
    fun getTreatsMissingLegacyAsCurrentLoan() = runBlocking {
        val body = """{"id":3,"player":"Alice","uuid":"$uuid","borrowDate":"2026-11-01T00:00:00","lastPayDate":"2026-11-23T03:00:00","borrowAmount":12000,"paymentAmount":1,"stopInterest":false}"""
        val engine = MockEngine { respond(body, HttpStatusCode.OK, json) }
        HttpClientFactory.create(config(), engine).use {
            val loan = ServerLoanApiClient(it).get(uuid).getOrThrow()
            assertEquals(false, loan.legacy)
            assertEquals(12000.0, loan.borrowAmount)
            assertEquals(null, loan.principal)
        }
    }

    @Test
    @DisplayName("日利の変更と一括適用が、決められたパスとクエリでPOSTされ、結果をデコードする")
    fun interestRateOperations() = runBlocking {
        val calls = mutableListOf<Triple<HttpMethod, String, String?>>()
        val engine = MockEngine { request ->
            calls += Triple(request.method, request.url.encodedPath, request.url.parameters["rate"])
            if (request.url.encodedPath.endsWith("/apply-interest-rate")) {
                respond("{\"updated\":3}", HttpStatusCode.OK, json)
            } else {
                respond("""{"id":3,"player":"Alice","uuid":"$uuid","borrowAmount":1100,"principal":1000,"interest":100,"paymentAmount":1,"dailyInterestRate":0.005,"legacy":false}""", HttpStatusCode.OK, json)
            }
        }
        HttpClientFactory.create(config(), engine).use {
            val api = ServerLoanApiClient(it)
            val loan = api.setInterestRate(uuid, 0.005).getOrThrow()
            assertEquals(0.005, loan.dailyInterestRate)
            assertEquals(100.0, loan.interest)
            assertEquals(3, api.applyInterestRate().getOrThrow())
        }
        assertEquals(
            listOf(
                Triple(HttpMethod.Post, "/api/ServerLoan/$uuid/interest-rate", "0.005"),
                Triple(HttpMethod.Post, "/api/ServerLoan/apply-interest-rate", null),
            ),
            calls,
        )
    }

    @Test
    @DisplayName("statisticsが GET /api/ServerLoan/statistics を呼び、累計と支払率をデコードする（率は無ければ null）")
    fun statisticsDecodesTotalsAndRates() = runBlocking {
        var body = """{"borrowedPrincipal":150000,"accruedInterest":2000,"repaidPrincipal":100000,"paidInterest":2000,"principalRepaymentRate":0.6667,"interestPaymentRate":1,"adjustedPrincipal":5000,"adjustedInterest":-300,"outstandingPrincipal":50000,"outstandingInterest":0,"activeContracts":1}"""
        val calls = mutableListOf<Pair<HttpMethod, String>>()
        val engine = MockEngine { request ->
            calls += request.method to request.url.encodedPath
            respond(body, HttpStatusCode.OK, json)
        }
        HttpClientFactory.create(config(), engine).use {
            val api = ServerLoanApiClient(it)
            val stats = api.statistics().getOrThrow()
            assertEquals(150000.0, stats.borrowedPrincipal)
            assertEquals(2000.0, stats.accruedInterest)
            assertEquals(100000.0, stats.repaidPrincipal)
            assertEquals(2000.0, stats.paidInterest)
            assertEquals(0.6667, stats.principalRepaymentRate)
            assertEquals(1.0, stats.interestPaymentRate)
            assertEquals(5000.0, stats.adjustedPrincipal)
            assertEquals(-300.0, stats.adjustedInterest)
            assertEquals(50000.0, stats.outstandingPrincipal)
            assertEquals(1, stats.activeContracts)

            body = """{"borrowedPrincipal":0,"accruedInterest":0,"repaidPrincipal":0,"paidInterest":0,"principalRepaymentRate":null,"interestPaymentRate":null,"adjustedPrincipal":0,"adjustedInterest":0,"outstandingPrincipal":0,"outstandingInterest":0,"activeContracts":0}"""
            val empty = api.statistics().getOrThrow()
            assertEquals(null, empty.principalRepaymentRate)
            assertEquals(null, empty.interestPaymentRate)
        }
        assertEquals(List(2) { HttpMethod.Get to "/api/ServerLoan/statistics" }, calls)
    }

    @Test
    @DisplayName("paymentInfoが日利・金利が変わったかどうか・最低返済額をデコードする（無ければ変わっていない扱い）")
    fun paymentInfoDecodesInterestRate() = runBlocking {
        var body = """{"nextRepayDate":"2026-11-30T03:00:00Z","dailyInterestPerDay":240,"nextPaymentAmount":10000,"minimumPaymentAmount":8000,"dailyInterestRate":0.02,"currentDailyInterestRate":0.03,"interestRateChanged":true}"""
        val engine = MockEngine { respond(body, HttpStatusCode.OK, json) }
        HttpClientFactory.create(config(), engine).use {
            val api = ServerLoanApiClient(it)
            val info = api.paymentInfo(uuid).getOrThrow()
            assertEquals(0.02, info.dailyInterestRate)
            assertEquals(0.03, info.currentDailyInterestRate)
            assertTrue(info.interestRateChanged)
            assertEquals(8000.0, info.minimumPaymentAmount)

            body = """{"nextRepayDate":"2026-11-30T03:00:00Z","dailyInterestPerDay":240,"nextPaymentAmount":10000}"""
            val old = api.paymentInfo(uuid).getOrThrow()
            assertEquals(null, old.dailyInterestRate)
            assertEquals(false, old.interestRateChanged)
            assertEquals(null, old.minimumPaymentAmount)
        }
    }

    @Test
    @DisplayName("isOverdueはサーバーエラー時に失敗を返す")
    fun isOverdueFailsOnServerError() = runBlocking {
        val engine = MockEngine { respond("{\"title\":\"error\"}", HttpStatusCode.InternalServerError, json) }
        HttpClientFactory.create(config(), engine).use {
            val result = ServerLoanApiClient(it).isOverdue(uuid)
            assertTrue(result.isFailure)
        }
    }

    @Test
    @DisplayName("arrearsが GET /api/ServerLoan/arrears を呼び、延滞中と滞納中の一覧をデコードする")
    fun arrearsDecodesOverdueAndDelinquent() = runBlocking {
        val body = """{"overdue":[{"uuid":"e14c1ddc-087f-4942-8cb4-3d369f979b15","player":"Tes","principal":50000,"interest":15973,"borrowAmount":65973,"since":"2026-11-24T03:00:04"}],"delinquent":[{"uuid":"d8d5a923-7b20-43d8-883b-1150148d6955","player":"Test","principal":100000,"interest":200000,"borrowAmount":300000,"since":"2026-12-01T02:00:07"}]}"""
        val calls = mutableListOf<Pair<HttpMethod, String>>()
        val engine = MockEngine { request ->
            calls += request.method to request.url.encodedPath
            respond(body, HttpStatusCode.OK, json)
        }
        HttpClientFactory.create(config(), engine).use {
            val arrears = ServerLoanApiClient(it).arrears().getOrThrow()

            assertEquals(listOf("Tes"), arrears.overdue.map { item -> item.player })
            assertEquals(50000.0, arrears.overdue.single().principal)
            assertEquals(15973.0, arrears.overdue.single().interest)
            assertEquals("2026-11-24T03:00:04", arrears.overdue.single().since)
            assertEquals(listOf("Test"), arrears.delinquent.map { item -> item.player })
            assertEquals(300000.0, arrears.delinquent.single().borrowAmount)
        }
        assertEquals(listOf(HttpMethod.Get to "/api/ServerLoan/arrears"), calls)
    }
}
