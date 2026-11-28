package red.man10.man10bank

import io.ktor.client.*
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.bukkit.event.Listener
import org.bukkit.plugin.java.JavaPlugin
import red.man10.man10bank.api.HealthApiClient
import red.man10.man10bank.api.BankApiClient
import red.man10.man10bank.api.AtmApiClient
import red.man10.man10bank.api.ChequesApiClient
import red.man10.man10bank.api.PlayersApiClient
import red.man10.man10bank.command.transaction.DepositCommand
import red.man10.man10bank.command.transaction.WithdrawCommand
import red.man10.man10bank.command.transaction.PayCommand
import red.man10.man10bank.command.balance.BalanceCommand
import red.man10.man10bank.config.ConfigManager
import red.man10.man10bank.config.OverdueWorldBlockConfig
import red.man10.man10bank.net.HttpClientFactory
import red.man10.man10bank.command.op.BankOpCommand
import red.man10.man10bank.command.atm.AtmCommand
import red.man10.man10bank.command.cheque.ChequeCommand
import red.man10.man10bank.ui.UIService
import red.man10.man10bank.api.ServerLoanApiClient
import red.man10.man10bank.command.serverloan.ServerLoanCommand
import red.man10.man10bank.command.serverloan.ServerLoanInviteNotifier
import red.man10.man10bank.command.serverloan.ServerLoanLinkHandler
import red.man10.man10bank.api.LoanApiClient
import red.man10.man10bank.command.transaction.BalLogCommand
import red.man10.man10bank.service.*

class Man10Bank : JavaPlugin(), Listener {

    // 設定/HTTPクライアント/スコープ
    private lateinit var configManager: ConfigManager
    private lateinit var httpClient: HttpClient
    private lateinit var scope: CoroutineScope

    // サービス
    private lateinit var healthService: HealthService
    private lateinit var vaultManager: VaultManager
    private lateinit var bankApi: BankApiClient
    private lateinit var atmApi: AtmApiClient
    private lateinit var chequesApi: ChequesApiClient
    private lateinit var playersApi: PlayersApiClient
    private lateinit var playerRegistry: PlayerRegistryService
    private lateinit var playerLookup: PlayerLookupService
    private lateinit var serverLoanApi: ServerLoanApiClient
    private lateinit var serverEstateApi: red.man10.man10bank.api.ServerEstateApiClient
    private lateinit var estateApi: red.man10.man10bank.api.EstateApiClient
    private lateinit var cashItemManager: CashItemManager
    private lateinit var atmService: AtmService
    private lateinit var uiService: UIService
    private lateinit var chequeService: ChequeService
    private lateinit var estateService: EstateService
    private lateinit var serverLoanService: ServerLoanService
    private lateinit var serverLoanLinkHandler: ServerLoanLinkHandler
    private lateinit var overdueWorldGuard: OverdueWorldGuardService
    private lateinit var serverEstateService: ServerEstateService
    private lateinit var loanApi: LoanApiClient
    private lateinit var loanService: LoanService
    private lateinit var bankService: BankService
    private lateinit var featureToggles: FeatureToggleService
    private lateinit var recoveryLedger: RecoveryLedger

    // サーバー識別名（configの serverName が空/未設定の場合はBukkitのサーバー名を使用）
    lateinit var serverName: String
        private set

    /**
     * 互換用 BankAPI 等から共有 BankApiClient を再利用するための公開アクセサ。
     * - 本体が保持する単一の HttpClient を使う BankApiClient を返す。
     * - 初期化前（onEnable 未完了）は null を返す。
     * - 独自に HttpClient を生成させないことでコネクション/スレッドプールのリークを防ぐ。
     */
    val sharedBankApiClient: BankApiClient?
        get() = if (this::bankApi.isInitialized) bankApi else null

    override fun onEnable() {
        // 初期化フロー
        configManager = ConfigManager(this)
        val apiConfig = loadApiConfigOrDisable() ?: return
        initRuntime(apiConfig)
        initServerName()
        initServices(apiConfig)
        registerCommands()
        registerEvents()
        registerProviders()
        // リロード等で既にオンラインのプレイヤーも名簿へ登録し、保留分の再試行を開始する
        playerRegistry.start()
        overdueWorldGuard.start()
        runStartupHealthCheck()
    }

    override fun onDisable() {
        // 開いているGUIの後処理（担保の返却・ATM入金など）を済ませてから閉じる
        if (this::uiService.isInitialized) uiService.closeAllForShutdown()
        // 結果不確定のまま再照会中の取引があれば、スコープを止める前に要確認ログへ残す
        if (this::bankService.isInitialized) bankService.logUnresolvedOnShutdown()
        // スコープとクライアントをクリーンアップ
        if (this::scope.isInitialized) scope.cancel()
        if (this::httpClient.isInitialized) httpClient.close()
    }

    // 初期化ヘルパー
    private fun loadApiConfigOrDisable(): ConfigManager.ApiConfig? {
        return try {
            configManager.load()
        } catch (e: Exception) {
            logger.severe("config.yml の読み込みに失敗しました: ${e.message}")
            server.pluginManager.disablePlugin(this)
            null
        }
    }

    private fun initRuntime(apiConfig: ConfigManager.ApiConfig) {
        httpClient = HttpClientFactory.create(apiConfig)
        // 未捕捉例外（runCatching外のlaunch等）を握り潰さずログへ残す（DESIGN 3.5）。
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            logger.severe("コルーチンで未捕捉の例外が発生しました: ${throwable.message}")
            throwable.printStackTrace()
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    }

    private fun initServices(apiConfig: ConfigManager.ApiConfig) {
        healthService = HealthService(HealthApiClient(httpClient), apiConfig)
        // 入出金・送金は結果不確定(タイムアウト等)の場合のみ同一 requestId で再送する(回数は api.retries)。
        bankApi = BankApiClient(httpClient, apiConfig.retries)
        atmApi = AtmApiClient(httpClient)
        chequesApi = ChequesApiClient(httpClient)
        playersApi = PlayersApiClient(httpClient)
        serverLoanApi = ServerLoanApiClient(httpClient)
        serverEstateApi = red.man10.man10bank.api.ServerEstateApiClient(httpClient)
        estateApi = red.man10.man10bank.api.EstateApiClient(httpClient)
        loanApi = LoanApiClient(httpClient)

        vaultManager = VaultManager(this)
        cashItemManager = CashItemManager(this)
        featureToggles = FeatureToggleService(this)
        // 返せなかった手形・小切手・担保の復元台帳（/bankop loan recovery で確認・復元する）
        recoveryLedger = RecoveryLedger(java.io.File(dataFolder, "recovery"), logger)

        chequeService = ChequeService(this, scope, chequesApi, featureToggles, recoveryLedger)
        playerRegistry = PlayerRegistryService(this, scope, playersApi)
        playerLookup = PlayerLookupService(this, playersApi)
        serverLoanService = ServerLoanService(this, serverLoanApi, featureToggles)
        serverLoanLinkHandler = ServerLoanLinkHandler(this, scope, serverLoanService, playerLookup)
        overdueWorldGuard = OverdueWorldGuardService(this, scope, serverLoanApi, OverdueWorldBlockConfig.from(config))
        serverEstateService = ServerEstateService(this, serverEstateApi)
        estateService = EstateService(this, scope, estateApi, vaultManager, cashItemManager, chequeService, playerRegistry)
        loanService = LoanService(this, scope, loanApi, featureToggles, recoveryLedger)
        bankService = BankService(this, scope, bankApi, vaultManager, featureToggles)
        uiService = UIService(this)
        atmService = AtmService(this, scope, atmApi, vaultManager, cashItemManager)

        // 起動時に現金アイテム設定を読み込む
        val loadedCash = cashItemManager.load()
        if (loadedCash.isNotEmpty()) {
            logger.info("現金アイテム設定を ${loadedCash.size} 件読み込みました。")
        }
        val hooked = vaultManager.hook()
        if (!hooked) {
            logger.warning("Vault(Economy) が見つかりません。経済連携機能は無効です。")
        } else {
            logger.info("Vault(Economy) に接続しました: ${vaultManager.provider()?.name}")
        }
    }

    private fun initServerName() {
        val cfg = config.getString("serverName")?.trim().orEmpty()
        serverName = cfg.ifBlank { server.name }
        logger.info("ServerName: $serverName")
    }

    private fun runStartupHealthCheck() {
        scope.launch {
            val msg = healthService.buildHealthMessage()
            logger.info(msg)
        }
    }

    private fun registerCommands() {
        getCommand("deposit")?.setExecutor(DepositCommand(this, scope, bankService))
        getCommand("withdraw")?.setExecutor(WithdrawCommand(this, scope, bankService))
        getCommand("mpay")?.setExecutor(PayCommand(this, scope, bankService, playerLookup, featureToggles))
        getCommand("ballog")?.setExecutor(BalLogCommand(scope, bankService))
        getCommand("mbaltop")?.setExecutor(red.man10.man10bank.command.balance.BalTopCommand(this, scope, estateService, serverEstateService))
        getCommand("bankop")?.setExecutor(BankOpCommand(this, scope, healthService, cashItemManager, estateService, featureToggles, bankService, serverLoanService, vaultManager, playerLookup, loanService, recoveryLedger, overdueWorldGuard))
        getCommand("atm")?.setExecutor(AtmCommand(this, scope, atmService, vaultManager, cashItemManager, featureToggles, playerLookup))
        getCommand("mcheque")?.setExecutor(ChequeCommand(this, scope, chequeService))
        getCommand("mchequeop")?.setExecutor(ChequeCommand(this, scope, chequeService))
        getCommand("mrevo")?.setExecutor(ServerLoanCommand(this, scope, serverLoanService, serverLoanLinkHandler))
        getCommand("mlend")?.setExecutor(red.man10.man10bank.command.loan.LendCommand(this, scope, loanService, featureToggles, recoveryLedger))

        // 残高系（/bal, /balance ほか別名にも割り当て）
        // Bukkit/Vault 依存値はメインスレッドで先に収集するため Vault/現金マネージャを渡す（DESIGN 3.5）。
        listOf("mbal", "bal", "balance", "money", "bank").forEach { cmd ->
            getCommand(cmd)?.setExecutor(BalanceCommand(this, scope, vaultManager, cashItemManager))
        }
    }

    private fun registerEvents() {
        // GUIのイベントをハンドル
        server.pluginManager.registerEvents(uiService, this)
        server.pluginManager.registerEvents(playerRegistry, this)
        server.pluginManager.registerEvents(chequeService, this)
        server.pluginManager.registerEvents(loanService, this)
        server.pluginManager.registerEvents(estateService, this)
        server.pluginManager.registerEvents(cashItemManager, this)
        server.pluginManager.registerEvents(overdueWorldGuard, this)
        server.pluginManager.registerEvents(ServerLoanInviteNotifier(this, scope, serverLoanService, serverLoanLinkHandler), this)
    }

    private fun registerProviders() {
        // デフォルトの表示プロバイダを登録（実装側で登録）
        cashItemManager.registerBalanceProvider()
        vaultManager.registerBalanceProvider()
        bankService.registerBalanceProvider()
        serverLoanService.registerBalanceProvider()
    }
}
