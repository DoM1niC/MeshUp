package eu.threedns.meshup.ui.networks

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.util.Log
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import eu.threedns.meshup.R
import eu.threedns.meshup.mesh.protocol.NetLoginField
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.net.NetProxy
import eu.threedns.meshup.net.WebViewProxy
import eu.threedns.meshup.networks.CookieLogin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cookie-Login (Bridge-Link 1.11, Schritt `cookies`) – bei Snapchat der Weg, sich anzumelden: Die echte Anmeldeseite des
 * Netzes läuft gleich in einer WebView über die ganze Seite. Der Nutzer tippt E-Mail bzw. Benutzernamen und Passwort dort
 * selbst ein (samt Captcha und Code per E-Mail bzw. SMS) – die Daten gehen direkt an das Netz, MeshUp sieht das Passwort
 * nicht; ein Login über die Bridge ginge auch nicht (Browserprüfung, Captcha). Die Sitzung ist frisch: vorher und nachher
 * sind Cookies, Speicher und Cache der WebView leer (MeshUp nutzt sie sonst nirgends). Die App sammelt die Werte der Felder
 * aus ihren Quellen ([CookieLogin], auch HttpOnly-Cookies über den CookieManager) und schickt sie von selbst, sobald alle
 * Pflichtwerte da sind und die Seite das Ziel der Bridge ([Payload.NetLoginStep.waitForUrl]) erreicht hat; danach zeigt
 * sie den Fortschritt, bis die Bridge „verbunden“ oder einen Fehler meldet. Cookies von Hand (etwa aus einem Browser am
 * Computer) gibt es nur als kleinen Link. Netzneutral, ohne Google-Dienste – nur die WebView des Systems.
 */
@Composable
fun CookieLoginStep(
    step: Payload.NetLoginStep,
    networkName: String,
    error: String?,
    modifier: Modifier,
    onSubmit: (Map<String, String>) -> Unit,
    onCancel: () -> Unit,
) {
    val key = step.process + "|" + step.step.orEmpty()
    val canAuto = remember(key) { CookieLogin.loadable(step.url) && (step.fields.any { it.sources.isNotEmpty() } || !step.extractJs.isNullOrBlank()) }
    val webViewOk = remember { runCatching { CookieManager.getInstance() }.isSuccess }
    // Proxy der App (net.NetProxy), den die WebView nicht kann: dann keine Anmeldeseite – nie direkt am Proxy vorbei.
    val proxyProblem = remember { WebViewProxy.problem(NetProxy.current) }
    // Gleich die Anmeldeseite (bzw. unsichtbar prüfen); nur wenn das nicht geht, eine Seite mit Hinweis.
    var mode by rememberSaveable(key) {
        mutableStateOf(
            when {
                !canAuto || !webViewOk || proxyProblem != null -> Mode.INTRO
                step.hidden -> Mode.HIDDEN
                else -> Mode.WEB
            },
        )
    }
    var sent by rememberSaveable(key) { mutableStateOf(false) }
    var notice by rememberSaveable(key) { mutableStateOf<Int?>(null) }
    // Eine Ablehnung beim Übermitteln (NetResult): Hinweis mit „Erneut versuchen“.
    LaunchedEffect(error) {
        if (error != null) {
            sent = false
            mode = Mode.INTRO
        }
    }

    fun submit(values: Map<String, String>) {
        if (sent) return
        sent = true
        onSubmit(values)
    }

    // Keine Antwort der Bridge (weder „verbunden“ noch Fehler): nach einer Weile Hinweis mit „Erneut versuchen“.
    LaunchedEffect(sent) {
        if (!sent) return@LaunchedEffect
        delay(SUBMIT_TIMEOUT_MS)
        notice = R.string.net_error_no_answer
        sent = false
        mode = Mode.INTRO
    }

    if (sent && error == null) {
        // Die Bridge meldet sich gleich mit „verbunden“ (NetLoginScreen: complete) bzw. einem Fehler (error, „Erneut versuchen“).
        Column(modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Busy(stringResource(R.string.net_cookie_sending, networkName))
            TextButton(onClick = onCancel) { Text(stringResource(R.string.net_login_cancel)) }
        }
        return
    }
    when (mode) {
        Mode.WEB, Mode.HIDDEN -> {
            val hidden = mode == Mode.HIDDEN
            CookieWeb(
                step = step,
                networkName = networkName,
                hidden = hidden,
                modifier = modifier,
                onSubmit = ::submit,
                onManual = { mode = Mode.MANUAL },
                onClose = onCancel,
                onGiveUp = {
                    notice = R.string.net_cookie_hidden_failed
                    mode = Mode.INTRO
                },
                onProxyFailed = {
                    notice = R.string.proxy_webview_failed
                    mode = Mode.INTRO
                },
                onCrashed = {
                    notice = R.string.net_cookie_page_crashed
                    mode = Mode.INTRO
                },
            )
        }
        Mode.INTRO -> Column(
            modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.net_cookie_intro, networkName), style = MaterialTheme.typography.bodyLarge)
            step.instructions?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            (error ?: notice?.let { stringResource(it) })?.let { ProblemLine(it) }
            when {
                !webViewOk -> ProblemLine(stringResource(R.string.net_cookie_no_webview))
                proxyProblem != null -> ProblemLine(stringResource(proxyProblem))
                !CookieLogin.loadable(step.url) -> ProblemLine(stringResource(R.string.net_cookie_bad_url))
                else -> {
                    // Nach einem Fehler bzw. vergeblichem Prüfen: „Erneut versuchen“ öffnet die Anmeldeseite frisch.
                    val retry = error != null || notice != null
                    Button(onClick = {
                        notice = null
                        mode = Mode.WEB
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.Language, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (retry) R.string.net_login_retry else R.string.net_cookie_open))
                    }
                    Text(stringResource(R.string.net_cookie_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // Ohne Quellen (älteres Gateway) kann die App nichts von selbst finden – dann nur von Hand.
                    if (!canAuto) Text(stringResource(R.string.net_cookie_old_gateway), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ManualLink { mode = Mode.MANUAL }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.net_login_cancel)) }
        }
        Mode.MANUAL -> ManualCookies(step, networkName, modifier, onSubmit = ::submit, onBack = { mode = if (canAuto && webViewOk && proxyProblem == null) Mode.WEB else Mode.INTRO })
    }
}

private enum class Mode { INTRO, WEB, HIDDEN, MANUAL }

/** Der kleine Link „Cookies von Hand eingeben“ – nur für den Notfall (etwa Cookies aus einem Browser am Computer). */
@Composable
private fun ManualLink(onClick: () -> Unit) {
    Text(
        stringResource(R.string.net_cookie_manual),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable(onClick = onClick).padding(vertical = 6.dp),
    )
}

@Composable
private fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ProblemLine(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

/**
 * Was die WebView gefunden hat – Kopfzeilen aus shouldInterceptRequest (Netzwerk-Thread), der Stand der Seite (Polling)
 * und die gerade geladene Adresse.
 */
private class CookieSession(val step: Payload.NetLoginStep) {
    val headers = ConcurrentHashMap<String, String>()

    @Volatile var page: CookieLogin.PageState? = null

    @Volatile var url: String? = null

    /** extractJs als Ausdruck gescheitert: auf der nächsten Seite gleich über eval. */
    @Volatile var extractViaEval = false

    private val headerSources = step.fields.flatMap { it.sources }.filter { it.type == CookieLogin.REQUEST_HEADER }
    private val headerRegex = headerSources.associateWith { s -> s.requestUrlRegex?.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() } }

    /** Anfrage der Seite (beliebiger Thread): gesuchte Kopfzeilen merken. */
    fun onRequest(request: WebResourceRequest) {
        if (headerSources.isEmpty()) return
        val requestUrl = request.url.toString()
        val sent = request.requestHeaders.orEmpty().mapKeys { it.key.lowercase() }
        for (s in headerSources) {
            val pattern = s.requestUrlRegex?.takeIf { it.isNotBlank() }
            if (pattern != null && headerRegex[s]?.containsMatchIn(requestUrl) != true) continue
            sent[s.name.lowercase()]?.takeIf { it.isNotBlank() }?.let { headers[CookieLogin.capturedKey(s.type, s.name, s.requestUrlRegex)] = it }
        }
    }

    fun values(): Map<String, String> {
        val p = page
        val lookup = object : CookieLogin.Lookup {
            override fun cookie(name: String, domain: String?): String? {
                val manager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return null
                return CookieLogin.cookieUrls(domain, listOf(url, step.url)).firstNotNullOfOrNull { u ->
                    CookieLogin.parseCookieHeader(runCatching { manager.getCookie(u) }.getOrNull())[name]
                }
            }

            override fun localStorage(name: String): String? = p?.localStorage?.get(name)

            override fun header(name: String, urlRegex: String?): String? {
                val key = CookieLogin.capturedKey(CookieLogin.REQUEST_HEADER, name, urlRegex)
                return headers[key] ?: p?.captured?.get(key)
            }

            override fun body(name: String, urlRegex: String?): String? = p?.captured?.get(CookieLogin.capturedKey(CookieLogin.REQUEST_BODY, name, urlRegex))
        }
        return CookieLogin.collect(step.fields, p?.extracted.orEmpty(), lookup)
    }
}

/** Cookies, Speicher, Cache und Formulardaten aller WebViews der App leeren – vor und nach dem Login. */
private fun clearWebData(view: WebView?, done: () -> Unit = {}) {
    runCatching {
        WebStorage.getInstance().deleteAllData()
        view?.clearCache(true)
        view?.clearHistory()
        view?.clearFormData()
        WebViewDatabase.getInstance(view?.context ?: return@runCatching).clearHttpAuthUsernamePassword()
    }
    val manager = runCatching { CookieManager.getInstance() }.getOrNull()
    if (manager == null) {
        done()
        return
    }
    manager.removeAllCookies {
        manager.flush()
        done()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CookieWeb(
    step: Payload.NetLoginStep,
    networkName: String,
    hidden: Boolean,
    modifier: Modifier,
    onSubmit: (Map<String, String>) -> Unit,
    onManual: () -> Unit,
    onClose: () -> Unit,
    onGiveUp: () -> Unit,
    onProxyFailed: () -> Unit,
    onCrashed: () -> Unit,
) {
    val session = remember(step.process, step.step) { CookieSession(step) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Zurück: erst in der Seite zurück, dann Abbrechen.
    BackHandler {
        val view = webView
        if (!hidden && view?.canGoBack() == true) view.goBack() else onClose()
    }
    var progress by remember { mutableIntStateOf(0) }
    var values by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var urlOk by remember { mutableStateOf(false) }
    val currentSubmit by rememberUpdatedState(onSubmit)
    val pollJs = remember(step) { CookieLogin.pollScript(step.fields.flatMap { it.sources }.filter { it.type == CookieLogin.LOCAL_STORAGE }.map { it.name }) }
    val hookJs = remember(step) { CookieLogin.hookScript(step.fields.flatMap { it.sources }) }

    fun refresh() {
        values = session.values()
        urlOk = CookieLogin.urlMatches(step.waitForUrl, session.url)
        if (CookieLogin.autoSubmit(step.fields, values, step.waitForUrl, session.url)) currentSubmit(values)
    }

    // Abfragen, solange die Seite offen ist: jede Sekunde der Stand der Seite und die Cookies.
    LaunchedEffect(webView) {
        val view = webView ?: return@LaunchedEffect
        while (true) {
            delay(POLL_MS)
            view.evaluateJavascript(pollJs) { raw ->
                CookieLogin.parsePoll(raw)?.let { state ->
                    session.page = state
                    if (state.extractFailed && !session.extractViaEval && !step.extractJs.isNullOrBlank()) {
                        // Kein Ausdruck (mehrere Anweisungen): noch einmal über eval.
                        session.extractViaEval = true
                        view.evaluateJavascript("delete (window.__meshupLogin || {}).x", null)
                        view.evaluateJavascript(CookieLogin.extractScript(step.extractJs, viaEval = true), null)
                    }
                }
                refresh()
            }
        }
    }
    // Unsichtbar: Klappt es nicht in absehbarer Zeit, zurück zur Auswahl (Seite zeigen bzw. von Hand).
    if (hidden) {
        LaunchedEffect(Unit) {
            delay(HIDDEN_TIMEOUT_MS)
            onGiveUp()
        }
    }
    val closed = remember { AtomicBoolean() }
    // Fertig, abgebrochen oder zurück: Seite anhalten, Cookies und Daten der WebView wieder leeren.
    DisposableEffect(Unit) {
        onDispose {
            closed.set(true)
            val view = webView
            view?.stopLoading()
            clearWebData(view) { runCatching { view?.destroy() } }
        }
    }

    Column(modifier.fillMaxSize()) {
        if (hidden) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Busy(stringResource(R.string.net_cookie_hidden, networkName))
                ManualLink(onManual)
            }
        } else {
            // Kurze Kopfzeile: wohin die Daten gehen, und der Notausgang „von Hand“.
            Surface(tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.net_cookie_header, networkName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ManualLink(onManual)
                }
            }
            if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
        Box(if (hidden) Modifier.size(1.dp).alpha(0f) else Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        // Ausdrücklich MATCH_PARENT: Ohne Layout-Parameter bettet AndroidView die WebView mit WRAP_CONTENT
                        // ein, und dann sind vh/dvh/svh/lvh in der Seite 0 – Snapchats Cookie-Hinweis (max-height mit 100dvh)
                        // schrumpfte auf 18 px, seine Knöpfe lagen unsichtbar unter dem Rand, die Sperrschicht blockierte alles.
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        // JavaScript und DOM-Speicher – damit auch WebAssembly (Browserprüfung des Netzes). Passwortmanager
                        // und Autofill bleiben erlaubt. Keine Dateien, kein Standort.
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        // Neue Fenster (window.open, target=_blank) öffnen in derselben WebView.
                        settings.setSupportMultipleWindows(false)
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.setGeolocationEnabled(false)
                        // Manche Netze (etwa Snapchat Web) wollen einen Desktop-Browser – die Bridge nennt dann dessen Kennung.
                        step.userAgent?.takeIf { it.isNotBlank() }?.let { settings.userAgentString = it }
                        // Drittanbieter-Cookies: Das Captcha läuft in einem iframe einer anderen Domain.
                        val cookies = CookieManager.getInstance()
                        cookies.setAcceptCookie(true)
                        cookies.setAcceptThirdPartyCookies(this, true)
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                progress = newProgress
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            private var proxyAuthTries = 0

                            // Anmeldung beim HTTP-Proxy der App – nur der Proxy bekommt die Zugangsdaten, Seiten nie.
                            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String?, realm: String?) {
                                if (!WebViewProxy.answerAuth(handler, host, firstTry = proxyAuthTries++ == 0)) super.onReceivedHttpAuthRequest(view, handler, host, realm)
                            }

                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                !CookieLogin.loadable(request.url.toString())

                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                runCatching { session.onRequest(request) }
                                return null
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                session.url = url
                            }

                            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                session.url = url
                                refresh()
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                session.url = url ?: session.url
                                hookJs?.let { view.evaluateJavascript(it, null) }
                                step.extractJs?.takeIf { it.isNotBlank() }?.let { code ->
                                    view.evaluateJavascript(CookieLogin.extractScript(code, session.extractViaEval)) { r ->
                                        // Als Ausdruck nicht lesbar (Syntaxfehler → null): über eval.
                                        if ((r == null || r == "null") && !session.extractViaEval) {
                                            session.extractViaEval = true
                                            view.evaluateJavascript(CookieLogin.extractScript(code, viaEval = true), null)
                                        }
                                    }
                                }
                                refresh()
                            }

                            // Der Prozess der Seite ist weg (abgestürzt oder vom System beendet, etwa bei wenig Speicher). Ohne
                            // Antwort hier beendet Android auch die App. Diese WebView ist nicht mehr zu gebrauchen.
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                Log.w(TAG, "Anmeldeseite beendet (abgestürzt: ${detail.didCrash()})")
                                if (webView === view) webView = null
                                (view.parent as? ViewGroup)?.removeView(view)
                                view.destroy()
                                onCrashed()
                                return true
                            }
                        }
                        webView = this
                        // Frische Sitzung: erst alles leeren, dann den Proxy der App übernehmen (bzw. einen alten löschen), dann laden.
                        clearWebData(this) {
                            WebViewProxy.apply(NetProxy.current) { ok ->
                                val url = step.url
                                when {
                                    // Schon wieder verlassen: Die Seite setzte sonst nach dem Leeren noch Cookies.
                                    closed.get() -> Unit
                                    !ok -> onProxyFailed()
                                    url != null && CookieLogin.loadable(url) -> loadUrl(url)
                                    else -> Log.w(TAG, "Keine ladbare Anmeldeseite")
                                }
                            }
                        }
                    }
                },
            )
        }
        // Alle Werte da, aber die Seite ist (noch) nicht am Ziel der Bridge: von Hand übernehmen.
        if (!hidden && !urlOk && CookieLogin.complete(step.fields, values)) {
            HorizontalDivider()
            Surface(tonalElevation = 2.dp) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.net_cookie_web_ready),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = { onSubmit(values) }) { Text(stringResource(R.string.net_cookie_take)) }
                }
            }
        }
    }
}

/** Von Hand: alle Cookies auf einmal einfügen (Kopfzeile, Tabelle, Export) oder je Feld einen Wert. */
@Composable
private fun ManualCookies(step: Payload.NetLoginStep, networkName: String, modifier: Modifier, onSubmit: (Map<String, String>) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var pasted by rememberSaveable(step.process) { mutableStateOf("") }
    val perField = remember(step.process) { mutableStateMapOf<String, String>() }
    // Ohne Felder (älteres Gateway) steht das Eingefügte für sich: Name → Wert, wie es ist.
    val fields = step.fields
    val parsed = remember(pasted) { CookieLogin.parsePasted(pasted) }
    val values = if (fields.isEmpty()) parsed else CookieLogin.fromManual(fields, perField, parsed)
    val ready = if (fields.isEmpty()) values.isNotEmpty() else CookieLogin.complete(fields, values)
    val host = remember(step.url) { step.url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }.orEmpty().ifBlank { networkName } }
    BackHandler(onBack = onBack)

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.net_cookie_manual_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.net_cookie_manual_steps, networkName, host), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = pasted,
            onValueChange = { pasted = it },
            label = { Text(stringResource(R.string.net_cookie_paste_label)) },
            supportingText = if (pasted.isNotBlank()) ({ Text(pluralStringResource(R.plurals.net_cookie_paste_found, parsed.size, parsed.size)) }) else null,
            minLines = 3,
            maxLines = 6,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = {
            scope.launch {
                val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (text.isNotBlank()) pasted = text
            }
        }) {
            Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.net_cookie_paste_button))
        }
        for (f in fields) {
            val auto = values[f.id].takeIf { perField[f.id].isNullOrBlank() }
            OutlinedTextField(
                value = perField[f.id] ?: "",
                onValueChange = { perField[f.id] = it },
                label = { Text(fieldTitle(f)) },
                placeholder = auto?.let { a -> { Text(stringResource(R.string.net_cookie_from_paste, a.take(24) + if (a.length > 24) "…" else "")) } },
                supportingText = sourceHint(f)?.let { h -> { Text(h) } },
                isError = !perField[f.id].isNullOrBlank() && !CookieLogin.valid(f, perField[f.id].orEmpty().trim()),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val missing = if (fields.isEmpty()) emptyList() else CookieLogin.missing(fields, values)
        if (missing.isNotEmpty() && (pasted.isNotBlank() || perField.values.any { it.isNotBlank() })) {
            Text(
                stringResource(R.string.net_cookie_missing, missing.joinToString { it.name.ifBlank { it.id } }),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Button(onClick = { onSubmit(values) }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.net_login_continue)) }
        TextButton(onClick = onBack) { Text(stringResource(R.string.net_login_back_to_choice)) }
    }
}

/** Name eines Felds (wie von der Bridge, sonst die ID), Pflichtfelder gekennzeichnet. */
@Composable
private fun fieldTitle(f: NetLoginField): String {
    val name = f.name.ifBlank { f.id }
    return if (f.required) stringResource(R.string.net_cookie_required, name) else name
}

/** „Cookie „sc-a-session“ (snapchat.com)“ – woher der Wert im Browser kommt; Beschreibung der Bridge davor. */
@Composable
private fun sourceHint(f: NetLoginField): String? {
    val parts = CookieLogin.describeSources(f).map { (type, text) ->
        when (type) {
            CookieLogin.COOKIE -> stringResource(R.string.net_cookie_source_cookie, text)
            CookieLogin.LOCAL_STORAGE -> stringResource(R.string.net_cookie_source_storage, text)
            else -> stringResource(R.string.net_cookie_source_header, text)
        }
    }
    return listOfNotNull(f.description?.takeIf { it.isNotBlank() }, parts.distinct().joinToString(" · ").takeIf { it.isNotEmpty() })
        .joinToString("\n").takeIf { it.isNotEmpty() }
}

private const val TAG = "NetCookieLogin"
private const val POLL_MS = 1000L
private const val HIDDEN_TIMEOUT_MS = 45_000L
private const val SUBMIT_TIMEOUT_MS = 120_000L
