package eu.threedns.meshup.net

import android.os.Handler
import android.os.Looper
import android.webkit.HttpAuthHandler
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import eu.threedns.meshup.R
import java.util.concurrent.Executor

/**
 * Proxy für die WebViews der App – es gibt nur die Anmeldeseite der Netze (ui.networks.NetCookieLogin). Ohne Proxy wird ein
 * früherer Override gelöscht; mit Proxy lädt die Seite erst, wenn Chromium ihn übernommen hat. Geht das nicht ([problem]),
 * lädt sie gar nicht – nie direkt am Proxy vorbei.
 *
 * Chromium kann SOCKS5 nur ohne Anmeldung (DNS dann beim Proxy); HTTP-Proxys mit Anmeldung beantwortet [answerAuth].
 */
object WebViewProxy {
    private val main = Executor { Handler(Looper.getMainLooper()).post(it) }

    /** Warum die WebView mit diesem Proxy nicht laden darf (Text), sonst null. */
    fun problem(config: ProxyConfig?): Int? = when {
        config == null -> null
        !supported() -> R.string.proxy_webview_unsupported
        config.type == ProxyType.SOCKS5 && config.hasAuth -> R.string.proxy_webview_socks_auth
        else -> null
    }

    private fun supported(): Boolean = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) }.getOrDefault(false)

    /** Proxy setzen bzw. löschen; [done] (Hauptthread) mit true = Seite darf laden. */
    fun apply(config: ProxyConfig?, done: (Boolean) -> Unit) {
        if (config == null) {
            if (!supported()) return done(true)
            runCatching { ProxyController.getInstance().clearProxyOverride(main) { done(true) } }.onFailure { done(true) }
            return
        }
        if (problem(config) != null) return done(false)
        val host = if (':' in config.host) "[${config.host}]" else config.host
        val rule = "${config.type.scheme}://$host:${config.port}"
        runCatching {
            val override = androidx.webkit.ProxyConfig.Builder().addProxyRule(rule).build()
            ProxyController.getInstance().setProxyOverride(override, main) { done(true) }
        }.onFailure { done(false) }
    }

    /**
     * Anmeldung beim HTTP-Proxy (WebViewClient.onReceivedHttpAuthRequest): einmal die eingetragenen Zugangsdaten, nur an den
     * Proxy selbst – nie an eine Webseite. true = beantwortet.
     */
    fun answerAuth(handler: HttpAuthHandler, host: String?, firstTry: Boolean): Boolean {
        val config = NetProxy.current?.takeIf { it.type == ProxyType.HTTP && it.hasAuth } ?: return false
        if (host == null || !host.removeSurrounding("[", "]").equals(config.host, ignoreCase = true)) return false
        if (firstTry) handler.proceed(config.user, config.password) else handler.cancel()
        return true
    }
}
