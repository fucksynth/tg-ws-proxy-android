package com.amurcanov.tgwsproxy

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

interface ProxyLibrary : Library {
    companion object {
        val INSTANCE = Native.load("tgwsproxy", ProxyLibrary::class.java) as ProxyLibrary
    }

    fun StartProxy(host: String, port: Int, dcIps: String, secret: String, verbose: Int): Int
    fun StopProxy(): Int
    fun SetPoolSize(size: Int)
    fun SetBufferSizeKb(kb: Int)
    fun SetCfProxyCacheDir(cacheDir: String)
    fun SetCfProxyConfig(enabled: Int, priority: Int, userDomain: String)
    fun SetCfWorkerDomains(domains: String)
    fun SetFakeTlsDomain(domain: String)
    fun SetDisableSecure(v: Int)
    fun SetForceTestDc(v: Int)
    fun SetProxyProtocol(v: Int)
    fun GetSecretWithPrefix(): Pointer?
    fun GetStats(): Pointer?
    fun FreeString(p: Pointer)
    fun SetDpiConfig(mode: Int, fixedId: String, cleanIps: String)
    fun DpiProbe(domain: String, isWorker: Int): Pointer?
    fun CheckWorker(domain: String): Pointer?
    fun DpiStrategies(): Pointer?
    fun DpiReset()
    fun SetLanguage(en: Int)
    fun SetNetwork(name: String, reconnected: Int)
}

object NativeProxy {
    fun startProxy(host: String, port: Int, dcIps: String, secret: String, verbose: Int): Int {
        return ProxyLibrary.INSTANCE.StartProxy(host, port, dcIps, secret, verbose)
    }

    fun stopProxy(): Int {
        return ProxyLibrary.INSTANCE.StopProxy()
    }

    fun setPoolSize(size: Int) {
        ProxyLibrary.INSTANCE.SetPoolSize(size)
    }

    fun setBufferSizeKb(kb: Int) {
        ProxyLibrary.INSTANCE.SetBufferSizeKb(kb)
    }

    fun setCfProxyCacheDir(cacheDir: String) {
        ProxyLibrary.INSTANCE.SetCfProxyCacheDir(cacheDir)
    }

    fun setCfProxyConfig(enabled: Boolean, priority: Boolean, userDomain: String) {
        ProxyLibrary.INSTANCE.SetCfProxyConfig(
            if (enabled) 1 else 0,
            if (priority) 1 else 0,
            userDomain
        )
    }

    fun setCfWorkerDomains(domains: String) {
        ProxyLibrary.INSTANCE.SetCfWorkerDomains(domains)
    }

    fun setFakeTlsDomain(domain: String) {
        ProxyLibrary.INSTANCE.SetFakeTlsDomain(domain)
    }

    fun setDisableSecure(v: Boolean) {
        ProxyLibrary.INSTANCE.SetDisableSecure(if (v) 1 else 0)
    }

    fun setForceTestDc(v: Boolean) {
        ProxyLibrary.INSTANCE.SetForceTestDc(if (v) 1 else 0)
    }

    fun setProxyProtocol(v: Boolean) {
        ProxyLibrary.INSTANCE.SetProxyProtocol(if (v) 1 else 0)
    }

    /** Returns the full secret with correct prefix (dd or ee+domain_hex) */
    fun getSecretWithPrefix(): String? {
        val ptr = ProxyLibrary.INSTANCE.GetSecretWithPrefix() ?: return null
        val res = ptr.getString(0)
        ProxyLibrary.INSTANCE.FreeString(ptr)
        return res
    }

    /** mode: "off" | "auto" | "fixed" */
    fun setDpiConfig(mode: String, fixedId: String, cleanIps: String) {
        val m = when (mode) { "off" -> 0; "fixed" -> 2; else -> 1 }
        ProxyLibrary.INSTANCE.SetDpiConfig(m, fixedId, cleanIps)
    }

    /** Блокирующая проверка всех способов обхода; JSON-массив результатов. */
    fun dpiProbe(domain: String, isWorker: Boolean): String? {
        val ptr = ProxyLibrary.INSTANCE.DpiProbe(domain, if (isWorker) 1 else 0) ?: return null
        val res = ptr.getString(0, "UTF-8")
        ProxyLibrary.INSTANCE.FreeString(ptr)
        return res
    }

    /** Блокирующая проверка воркера по всем DC с объёмом; JSON-массив результатов. */
    fun checkWorker(domain: String): String? {
        val ptr = ProxyLibrary.INSTANCE.CheckWorker(domain) ?: return null
        val res = ptr.getString(0, "UTF-8")
        ProxyLibrary.INSTANCE.FreeString(ptr)
        return res
    }

    fun dpiStrategies(): String? {
        val ptr = ProxyLibrary.INSTANCE.DpiStrategies() ?: return null
        val res = ptr.getString(0, "UTF-8")
        ProxyLibrary.INSTANCE.FreeString(ptr)
        return res
    }

    fun dpiReset() {
        ProxyLibrary.INSTANCE.DpiReset()
    }

    /** Язык журнала ядра и ответов проверок — как в приложении. */
    fun applyLanguage(context: android.content.Context) {
        val lang = context.getSharedPreferences("lang_prefs", android.content.Context.MODE_PRIVATE)
            .getString("app_language", "ru")
        ProxyLibrary.INSTANCE.SetLanguage(if (lang == "en") 1 else 0)
    }

    /**
     * Сообщает ядру, в какой сети телефон: способы обхода помнятся отдельно
     * для каждой. reconnected — подключение новое, старые соединения мертвы.
     */
    fun setNetwork(name: String, reconnected: Boolean) {
        ProxyLibrary.INSTANCE.SetNetwork(name, if (reconnected) 1 else 0)
    }

    fun getStats(): String? {
        val ptr = ProxyLibrary.INSTANCE.GetStats() ?: return null
        val res = ptr.getString(0)
        ProxyLibrary.INSTANCE.FreeString(ptr)
        return res
    }
}
