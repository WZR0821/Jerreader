package com.jerreader.android.parity

import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.jerreader.android.AppGraph
import com.jerreader.android.MainActivity
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.android.translation.AIProviderEntry
import com.jerreader.android.translation.AIProviderKind
import com.jerreader.android.translation.AIProviderSettings
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanAccount
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanAuthorization
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanModel
import com.jerreader.android.ui.AIWithSheet
import com.jerreader.android.ui.ChatGPTPlanWelcome
import com.jerreader.android.ui.JerreaderSystemBars
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.ui.JerreaderTheme
import com.jerreader.shared.ui.jerreaderCanvasBackground
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.net.URLStreamHandlerFactory
import org.junit.Before
import org.junit.Test

private const val DEMO = "custom-u6"
private const val PLAN = "chatGPTPlan"

/** 401 and the lists, the same answers as iOS's `U6CannedAI`. */
private fun answer(url: URL, status: Int): Pair<Int, String> {
    val refused = """{"error":{"message":"Incorrect API key provided.","type":"invalid_request_error"}}"""
    val path = url.path
    return when {
        url.host == "auth.openai.com" && path.endsWith("/oauth/token") -> {
            val claims = """{"email":"reader@example.com","https://api.openai.com/auth":{"chatgpt_plan_type":"plus"}}"""
            val middle = Base64.encodeToString(claims.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            200 to """{"access_token":"u6-fake-access","refresh_token":"u6-fake-refresh","expires_in":2592000,
                |"scope":"chatgpt.tokens.use.direct","id_token":"u6.$middle.u6"}""".trimMargin()
        }
        path.endsWith("/user/balance") -> 200 to
            """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"23.45","granted_balance":"0.00","topped_up_balance":"23.45"}]}"""
        path.endsWith("/models") -> {
            val ids = if (url.host == "api.openai.com") listOf("gpt-6.1-sol", "gpt-6-luna")
            else listOf("demo-mini", "demo-pro", "demo-lite")
            val rows = ids.joinToString(",") { """{"id":"$it","visibility":"list"}""" }
            status to if (status == 200) """{"data":[$rows]}""" else refused
        }
        path.endsWith("/chat/completions") -> status to if (status == 200)
            """{"choices":[{"index":0,"message":{"role":"assistant","content":"你好。"},"finish_reason":"stop"}]}"""
        else refused
        else -> 404 to "{}"
    }
}

private class U6Connection(target: URL, private val status: Int) : HttpURLConnection(target) {
    private val reply by lazy { answer(getURL(), status) }
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
    override fun getResponseCode() = reply.first
    override fun getInputStream(): InputStream {
        if (reply.first >= 400) throw IOException("HTTP ${reply.first}")
        return reply.second.byteInputStream()
    }
    override fun getErrorStream(): InputStream? = if (reply.first >= 400) reply.second.byteInputStream() else null
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun getHeaderField(name: String?): String? =
        if (name.equals("Content-Type", ignoreCase = true)) "application/json" else null
}

/**
 * Every https request of the test process is answered here, so none reaches a network. It can be set only once in a
 * process and stays until the process ends.
 */
private object U6Network : URLStreamHandlerFactory {
    @Volatile var status = 200
    private var installed = false

    fun install() {
        if (installed) return
        URL.setURLStreamHandlerFactory(this)
        installed = true
    }

    override fun createURLStreamHandler(protocol: String): URLStreamHandler? =
        if (protocol != "https") null else object : URLStreamHandler() {
            override fun openConnection(url: URL): URLConnection = U6Connection(url, status)
        }
}

/**
 * 3.0.0 U6, 设置 → AI 大模型 (checklist M). iOS's twin is U6AIModelsShotsUITests: the same ids, names and states.
 */
class U6AIModelsShotsTest : U6ShotsCase() {
    private val nodes by lazy { AccessibilityDriver(instrumentation, "u6-ai") }
    private val fakeKey get() = seed.json.getJSONObject("provider").getString("fakeKey")

    /** Before any launch: a failure here ends the test with nothing sent. */
    @Before
    fun answerRequests() = U6Network.install()

    // ----- entrances -------------------------------------------------------------------------------

    /** `extra`, `extra-active`, `plan`, `plan-active`, `plan-out`: what stands beside the seed's provider, as iOS. */
    private suspend fun AppGraph.arrange(variant: String) {
        val store = translationSettings
        val demo = checkNotNull(store.aiProviders.value.entry(DEMO))
        if (variant.startsWith("extra")) {
            val flash = AIProviderEntry.preset(AIProviderKind.DEEPSEEK, listOf("deepseek-flash"))
            val claude = AIProviderEntry.preset(AIProviderKind.ANTHROPIC)
            val active = if (variant == "extra-active") flash.id else demo.id
            store.changeProviders { AIProviderSettings(active, listOf(demo, flash, claude)) }
            store.saveKey(fakeKey, flash.id)
        } else if (variant.startsWith("plan")) {
            if (variant != "plan-out") {
                store.chatGPTPlanSession.completeSignIn(
                    "u6-code", ChatGPTPlanAuthorization("u6-client", "urn:uuid:u6", 1), "u6-client"
                )
            }
            store.chatGPTPlanSignedIn(
                ChatGPTPlanAccount("reader@example.com", "plus"),
                listOf(ChatGPTPlanModel("gpt-6.1-sol", "GPT-6.1 Sol"), ChatGPTPlanModel("gpt-6-luna", "GPT-6 Luna"))
            )
            if (variant == "plan-out") store.chatGPTPlanSignedOut()
            store.changeProviders { it.activating(if (variant == "plan-active") PLAN else DEMO) }
        }
    }

    private fun start(
        variant: String? = null,
        status: Int = 200,
        mode: TranslationProviderMode = TranslationProviderMode.ON_DEVICE,
        configure: suspend AppGraph.() -> Unit = {}
    ) {
        U6Network.status = status
        launch {
            translationSettings.updateProviderMode(mode)
            variant?.let { arrange(it) }
            configure()
        }
    }

    /** The settings tab, then AI 大模型. */
    private fun open(
        variant: String? = null,
        status: Int = 200,
        mode: TranslationProviderMode = TranslationProviderMode.ON_DEVICE,
        configure: suspend AppGraph.() -> Unit = {}
    ) {
        start(variant, status, mode, configure)
        tap("设置")
        waitFor("界面主题")
        openModels()
        waitFor("换模型")
    }

    private fun <T : Any> soon(seconds: Int, read: () -> T?): T? {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (true) {
            instrumentation.waitForIdleSync()
            read()?.let { return it }
            if (SystemClock.uptimeMillis() > end) return null
            SystemClock.sleep(250)
        }
    }

    private fun AccessibilityNodeInfo.saysDeep(label: String): Boolean =
        with(nodes) { says(label) } || (0 until childCount).any { getChild(it)?.saysDeep(label) == true }

    /** The AI 大模型 plate. 翻译与 AI's own value can read AI 大模型 too, so that plate is passed over. */
    private fun openModels() {
        val plate = soon(10) {
            var item = nodes.findNode { node ->
                if (!with(nodes) { node.says("AI 大模型") }) return@findNode false
                var parent: AccessibilityNodeInfo? = node
                while (parent != null && !parent.isClickable) parent = parent.parent
                parent != null && !parent.saysDeep("翻译与 AI")
            }
            while (item != null && !item.isClickable) item = item.parent
            item
        }
        if (plate?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) miss("AI 大模型", "not on screen")
        SystemClock.sleep(600)
    }

    private fun waitStarting(prefix: String): Boolean {
        if (soon(15) { findStarting(prefix) } != null) return true
        miss(prefix, "not on screen")
        return false
    }

    private fun bottom() {
        for (swipe in 0 until 8) if (!scroll()) break
    }

    private fun pages(id: String, name: String) {
        for (page in 2..6) {
            if (!scroll()) break
            shot(id, name, "scroll-$page")
        }
    }

    // ----- text fields -----------------------------------------------------------------------------

    // A merged field can expose its spoken label on a virtual child. Never
    // match a neighbouring title, an arbitrary EditText, or the field's value.
    private fun field(label: String): AccessibilityNodeInfo? {
        fun named(node: AccessibilityNodeInfo): Boolean =
            node.contentDescription?.toString() == label ||
                (0 until node.childCount).any { node.getChild(it)?.let(::named) == true }
        return nodes.findNode { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable && named(node) &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT } &&
                (label != "API Key" || node.isPassword)
        }
    }

    private fun waitField(label: String): Boolean {
        if (soon(15) { field(label) } != null) return true
        miss(label, "no text field")
        return false
    }

    /** Puts [words] in the field called [label], in place of what it holds; the keyboard stays up. */
    private fun fill(label: String, words: String): Boolean {
        val node = reveal(label) { field(label)?.takeIf { it.isVisibleToUser } } ?: return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        SystemClock.sleep(1_200)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, words)
        }
        if ((field(label) ?: node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments) != true) {
            miss(label, "could not type")
            return false
        }
        SystemClock.sleep(600)
        if (soon(4) {
                field(label)?.takeIf { it.isFocused && (it.isPassword || it.text?.toString() == words) }
            } == null) {
            miss(label, "focus, password state or edited value not confirmed")
            return false
        }
        return true
    }

    private fun resumed(): MainActivity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()

    /** Not the back key: with no keyboard up it would close the sheet. */
    private fun hideKeyboard() {
        instrumentation.runOnMainSync {
            resumed()?.let { activity ->
                activity.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
        }
        SystemClock.sleep(700)
    }

    // ----- M01 -------------------------------------------------------------------------------------

    @Test
    fun home() = eachAppearance {
        open()
        shot("M01", "ai-models")
        if (!dark && tap("用它翻译")) {
            waitFor("翻译服务已换成 AI 大模型。")
            shot("M01", "ai-models", "switched-service")
        }
        if (!dark) {
            open(mode = TranslationProviderMode.DIRECT_API)
            shot("M01", "ai-models", "in-use")
        }
        open { translationSettings.saveKey("", DEMO) }
        waitFor("这个供应商还没有填 API Key，填好后才能翻译。")
        shot("M01", "ai-models", "missing-key", darkToo = true)
        if (!dark) {
            open("extra")
            waitFor("DeepSeek")
            shot("M01", "ai-models", "providers")
            open("extra-active")
            waitFor("余额 ¥23.45")
            shot("M01", "ai-models", "balance")
        }
    }

    // ----- M02, M03 --------------------------------------------------------------------------------

    @Test
    fun switcherAndHelp() = eachAppearance {
        open()
        if (tap("换模型") && waitFor("完成")) shot("M02", "model-switcher")
        if (!dark) {
            open { translationSettings.saveKey("", DEMO) }
            if (tap("换模型") && waitFor("完成")) shot("M02", "model-switcher", "no-key")
            open("extra")
            if (tap("换模型") && waitFor("完成")) {
                shot("M02", "model-switcher", "multi")
                bottom()
                shot("M02", "model-switcher", "multi-bottom")
            }
            open()
            if (tap("换模型") && tap("demo-pro") && waitFor("已换成 演示服务 的 demo-pro。")) {
                shot("M01", "ai-models", "switched-model")
            }
        }
        open()
        if (tap("说明") && waitFor("供应商是什么")) {
            shot("M03", "ai-help")
            if (!dark) {
                bottom()
                shot("M03", "ai-help", "bottom")
            }
        }
    }

    // ----- M04 -------------------------------------------------------------------------------------

    private fun openAdd(variant: String? = null, status: Int = 200) {
        open(variant, status)
        tap("添加供应商")
        waitFor("深度求索")
    }

    private fun openPreset(status: Int = 200) {
        openAdd(status = status)
        tap("DeepSeek")
        waitField("API Key")
    }

    @Test
    fun addPreset() = eachAppearance {
        openAdd()
        shot("M04", "add-provider")
        if (!dark) {
            bottom()
            shot("M04", "add-provider", "bottom")
        }
        openPreset()
        shot("M04", "add-provider", "preset-form", darkToo = true)
        if (!dark) {
            if (fill("API Key", "sk-u6-fake-key")) {
                shot("M04", "add-provider", "preset-keyboard")
                hideKeyboard()
            }
            if (tap("高级")) {
                bottom()
                shot("M04", "add-provider", "preset-advanced")
                if (tap("接口格式")) {
                    shot("M04", "add-provider", "preset-menu")
                    back()
                }
            }
            if (tap("测试连接") && waitStarting("连接正常")) shot("M04", "add-provider", "preset-passed")
            openPreset(status = 401)
            if (fill("API Key", "sk-u6-fake-key")) {
                hideKeyboard()
                if (tap("测试连接") && waitStarting("翻译服务拒绝了访问")) shot("M04", "add-provider", "preset-error")
            }
            openAdd("extra")
            shot("M04", "add-provider", "added")
        }
    }

    private fun openCustom(status: Int = 200) {
        openAdd(status = status)
        tap("自定义")
        waitField("名称（可不填）")
    }

    private fun fillCustom(address: String) {
        if (fill("API 地址", address)) hideKeyboard()
        if (fill("API Key", "sk-u6-fake-key")) hideKeyboard()
    }

    @Test
    fun addCustom() = eachAppearance {
        openCustom()
        shot("M04", "add-provider", "custom", darkToo = true)
        if (!dark) {
            bottom()
            shot("M04", "add-provider", "custom-bottom")
            openCustom()
            if (tap("接口格式")) {
                shot("M04", "add-provider", "custom-menu")
                back()
            }
            fillCustom("http://fixture.invalid/v1")
            if (fill("模型 ID", "demo-mini")) {
                shot("M04", "add-provider", "custom-keyboard")
                hideKeyboard()
            }
            if (tap("测试连接") && waitFor("API 地址必须是带完整主机名的 HTTPS 地址。")) {
                shot("M04", "add-provider", "custom-error")
            }
        }
    }

    @Test
    fun customFetch() = eachAppearance(false) {
        openCustom()
        fillCustom("https://fixture.invalid/v1")
        if (tap("获取可用模型") && waitFor("demo-lite")) shot("M04", "add-provider", "custom-fetched")
        openCustom(status = 401)
        fillCustom("https://fixture.invalid/v1")
        if (tap("获取可用模型") && waitStarting("模型列表验证失败")) {
            shot("M04", "add-provider", "custom-fetch-error")
        }
    }

    // ----- M05, M06 --------------------------------------------------------------------------------

    private fun openProvider(title: String, variant: String? = null, status: Int = 200) {
        open(variant, status)
        tap(title)
        waitFor("密钥与地址")
    }

    @Test
    fun providerDetail() = eachAppearance {
        openProvider("演示服务")
        shot("M05", "provider-detail")
        if (!dark) {
            if (section("模型")) shot("M05", "provider-detail", "models")
            bottom()
            shot("M05", "provider-detail", "bottom")
        }
        openProvider("DeepSeek", "extra")
        waitFor("¥23.45")
        shot("M05", "provider-detail", "balance", darkToo = true)
        if (!dark) {
            bottom()
            shot("M05", "provider-detail", "balance-bottom")
        }
    }

    private fun openCredentials(title: String, variant: String? = null) {
        openProvider(title, variant)
        tap("API Key")
        waitField("API 地址")
    }

    @Test
    fun credentials() = eachAppearance {
        openCredentials("演示服务")
        shot("M06", "provider-credentials")
        if (!dark) {
            if (tap("显示密钥")) shot("M06", "provider-credentials", "revealed")
            if (fill("API 地址", "http://fixture.invalid/v1")) {
                shot("M06", "provider-credentials", "keyboard")
                hideKeyboard()
                if (tap("保存") && waitFor("API 地址必须是带完整主机名的 HTTPS 地址。")) {
                    shot("M06", "provider-credentials", "error")
                }
            }
            openCredentials("DeepSeek", "extra")
            shot("M06", "provider-credentials", "preset")
            if (fill("API 地址", "https://api.deepseek.com/v1")) {
                hideKeyboard()
                if (waitFor("恢复官方地址")) shot("M06", "provider-credentials", "preset-reset")
            }
        }
    }

    // ----- M07 -------------------------------------------------------------------------------------

    private fun openAddModel(title: String, variant: String? = null, status: Int = 200) {
        openProvider(title, variant, status)
        tap("添加模型")
        waitField("模型 ID")
    }

    @Test
    fun addModel() = eachAppearance {
        openAddModel("演示服务")
        shot("M07", "add-model")
        if (!dark) {
            if (fill("模型 ID", "demo-mini")) {
                shot("M07", "add-model", "exists")
                hideKeyboard()
            }
            openAddModel("演示服务")
            if (fill("模型 ID", "demo-lite")) {
                shot("M07", "add-model", "keyboard")
                hideKeyboard()
                if (tap("添加这个模型") && waitFor("已添加 demo-lite。")) shot("M05", "provider-detail", "added")
            }
            openAddModel("演示服务")
            if (tap("获取可用模型") && waitFor("demo-lite")) shot("M07", "add-model", "fetched")
            openAddModel("演示服务", status = 401)
            if (tap("获取可用模型") && waitStarting("模型列表验证失败")) shot("M07", "add-model", "error")
            openAddModel("DeepSeek", "extra")
            shot("M07", "add-model", "presets")
        }
    }

    // ----- M08, M09 --------------------------------------------------------------------------------

    private fun openModel(model: String, status: Int = 200) {
        openProvider("演示服务", status = status)
        tap(model)
        waitFor("接口格式")
    }

    private fun connect(state: String, result: String) {
        if (tap("测试连接") && waitStarting(result)) shot("M08", "model-detail", state)
    }

    @Test
    fun modelDetail() = eachAppearance {
        openModel("demo-mini")
        shot("M08", "model-detail")
        if (!dark) {
            bottom()
            shot("M08", "model-detail", "bottom")
            openModel("demo-mini")
            if (tap("接口格式")) {
                shot("M08", "model-detail", "style-menu")
                back()
            }
            if (tap("思考强度")) {
                shot("M08", "model-detail", "reasoning-menu")
                back()
            }
            if (tap("高级")) shot("M08", "model-detail", "collapsed")
            connect("passed", "连接正常")
            openModel("demo-mini", status = 401)
            connect("failed", "翻译服务拒绝了访问")
            openModel("demo-pro")
            shot("M08", "model-detail", "other")
        }
    }

    @Test
    fun deleteConfirms() = eachAppearance {
        openProvider("DeepSeek", "extra")
        if (tap("删除这个供应商") && waitFor("删除 DeepSeek？")) {
            shot("M09", "delete-confirm")
            back()
        }
        if (!dark) {
            openModel("demo-pro")
            if (tap("删除这个模型") && waitFor("删除 demo-pro？")) {
                shot("M09", "delete-confirm", "model")
                back()
            }
        }
    }

    // ----- M10 -------------------------------------------------------------------------------------

    private fun openUsage(empty: Boolean = false) {
        open { if (empty) aiUsage.clear() }
        tapStarting("今天 ")
        waitFor("合计")
    }

    @Test
    fun usage() = eachAppearance {
        openUsage()
        shot("M10", "ai-usage")
        if (!dark) {
            pages("M10", "ai-usage")
            bottom()
            if (tap("清空用量记录") && waitFor("清空用量记录？")) {
                shot("M10", "ai-usage", "confirm")
                back()
            }
            openUsage()
            for ((title, state) in listOf("7 天" to "week", "30 天" to "month", "全部" to "all")) {
                if (tap(title)) shot("M10", "ai-usage", state)
            }
            openUsage(empty = true)
            waitFor("这段时间还没有用量记录。")
            shot("M10", "ai-usage", "empty")
            openProvider("演示服务")
            if (tap("全部用量") && waitFor("合计")) shot("M10", "ai-usage", "provider")
        }
    }

    // ----- M11, M12 --------------------------------------------------------------------------------

    private fun openPlans(variant: String? = null) {
        open(variant)
        tap("添加供应商")
        tap("套餐")
        waitFor("ChatGPT 套餐")
    }

    @Test
    fun planPage() = eachAppearance {
        openPlans()
        shot("M11", "ai-plans")
        if (!dark) {
            pages("M11", "ai-plans")
            openPlans("plan")
            waitFor("账号与模型")
            shot("M11", "ai-plans", "signed-in")
            openPlans("extra")
            if (reveal("Claude 已添加") != null) shot("M11", "ai-plans", "claude-added")
        }
    }

    /**
     * The welcome only follows a real sign-in, which needs a browser; the page itself is put in the app's window,
     * as the sheet it is shown in.
     */
    private fun welcome(translates: Boolean, state: String) {
        start()
        instrumentation.runOnMainSync {
            val activity = resumed()
            if (activity == null) miss("M12", "no activity")
            activity?.setContent {
                val settings = graph.appSettings.preferences.collectAsState()
                JerreaderTheme(accent = settings.value.theme, dark = dark, backdropGlow = true) {
                    JerreaderSystemBars()
                    AIWithSheet(
                        sheet = "welcome",
                        onDismiss = {},
                        sheetContent = { ChatGPTPlanWelcome(translatesWithPlan = translates, onDone = {}) }
                    ) { Box(Modifier.fillMaxSize().jerreaderCanvasBackground()) }
                }
            }
        }
        if (waitFor("开始使用")) {
            SystemClock.sleep(1_500)
            shot("M12", "plan-welcome", state)
        }
    }

    @Test
    fun planWelcome() = eachAppearance {
        welcome(translates = true, state = "default")
        if (!dark) welcome(translates = false, state = "other-service")
    }

    // ----- M13, M14 --------------------------------------------------------------------------------

    private fun openPlanDetail(variant: String = "plan", status: Int = 200) {
        open(variant, status)
        tap("ChatGPT 套餐")
        waitFor("账号")
    }

    @Test
    fun planDetail() = eachAppearance {
        openPlanDetail()
        shot("M13", "plan-detail")
        if (!dark) {
            if (section("模型")) shot("M13", "plan-detail", "models")
            bottom()
            shot("M13", "plan-detail", "bottom")
            openPlanDetail()
            if (tap("GPT-6.1 Sol") && waitFor("设为正在用")) shot("M08", "model-detail", "plan")
            openPlanDetail("plan-active")
            bottom()
            shot("M13", "plan-detail", "in-use")
            openPlanDetail("plan-out")
            shot("M13", "plan-detail", "signed-out")
            openPlanDetail()
            if (tap("刷新模型") && waitFor("已刷新，这个账号可以用 2 个模型。")) shot("M13", "plan-detail", "refreshed")
            openPlanDetail(status = 500)
            if (tap("刷新模型") && waitStarting("OpenAI 暂时无法处理")) shot("M13", "plan-detail", "error")
        }
    }

    @Test
    fun planConfirms() = eachAppearance {
        openPlanDetail()
        if (tap("退出登录") && waitFor("退出 ChatGPT 登录？")) {
            shot("M14", "plan-confirm")
            back()
        }
        if (!dark) {
            openPlanDetail()
            if (tap("删除这个供应商") && waitFor("删除 ChatGPT 套餐？")) {
                shot("M14", "plan-confirm", "delete")
                back()
            }
        }
    }
}
