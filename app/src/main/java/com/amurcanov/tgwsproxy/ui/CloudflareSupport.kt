package com.amurcanov.tgwsproxy.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amurcanov.tgwsproxy.NativeProxy
import com.amurcanov.tgwsproxy.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import androidx.compose.ui.res.stringResource
import com.amurcanov.tgwsproxy.R

internal data class DpiStrategyItem(val id: String, val title: String)
internal data class ProbeResult(val id: String, val title: String, val ok: Boolean, val ms: Long, val error: String)

internal fun loadStrategies(): List<DpiStrategyItem> = try {
    val arr = JSONArray(NativeProxy.dpiStrategies() ?: "[]")
    (0 until arr.length()).map {
        val o = arr.getJSONObject(it)
        DpiStrategyItem(o.getString("id"), o.getString("title"))
    }
} catch (_: Throwable) {
    emptyList()
}

internal fun parseProbe(json: String?): List<ProbeResult> = try {
    val arr = JSONArray(json ?: "[]")
    (0 until arr.length()).map {
        val o = arr.getJSONObject(it)
        ProbeResult(o.getString("id"), o.getString("title"), o.getBoolean("ok"), o.getLong("ms"), o.optString("error"))
    }
} catch (_: Throwable) {
    emptyList()
}

internal fun firstDomain(raw: String): String =
    raw.split(',', ';', ' ', '\n')
        .map { it.trim().removePrefix("https://").removePrefix("http://").trimEnd('/') }
        .firstOrNull { it.contains('.') }
        .orEmpty()

@Composable
internal fun ProbeDialog(
    target: String,
    probing: Boolean,
    results: List<ProbeResult>,
    onUse: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Проверка воркера по DC, а не перебор способов. */
    workerCheck: Boolean = false,
    /** id, которые можно выбрать кнопкой (способы обхода). */
    selectable: Set<String> = emptySet(),
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (workerCheck) R.string.set_wcheck_title else R.string.set_probe_title)) },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(target, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (probing) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(if (workerCheck) R.string.set_wcheck_running else R.string.set_probe_running))
                    }
                } else if (results.isEmpty()) {
                    Text(stringResource(R.string.set_probe_failed))
                } else {
                    val counted = if (workerCheck) results.filter { it.id.startsWith("dc") } else results
                    val okCount = counted.count { it.ok }
                    Text(
                        when {
                            !workerCheck && okCount == 0 -> stringResource(R.string.set_probe_none)
                            !workerCheck -> stringResource(R.string.set_probe_some, okCount, counted.size)
                            okCount == counted.size -> stringResource(R.string.set_wcheck_all, counted.size)
                            okCount == 0 -> stringResource(R.string.set_wcheck_none)
                            else -> stringResource(R.string.set_wcheck_some, okCount, counted.size)
                        },
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
                    )
                    results.forEach { r ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (r.ok) Icons.Default.CheckCircle else Icons.Default.Cancel, null,
                                tint = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(Modifier.weight(1f)) {
                                Text(strategyTitle(r.id, r.title), style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    when {
                                        r.ok && r.error.isNotEmpty() -> r.error + " · " + stringResource(R.string.set_probe_ms, r.ms.toInt())
                                        r.ok -> stringResource(R.string.set_probe_ms, r.ms.toInt())
                                        else -> r.error.ifEmpty { stringResource(R.string.set_probe_noanswer) }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (r.ok && r.id in selectable) {
                                TextButton(onClick = { onUse(r.id) }) { Text(stringResource(R.string.set_probe_use)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !probing) { Text(stringResource(R.string.close)) }
        }
    )
}

internal fun copyWorkerCode(context: Context) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("worker.js", WORKER_JS))
    Toast.makeText(context, R.string.set_worker_copied, Toast.LENGTH_SHORT).show()
}

/**
 * Код воркера: совместим с оригинальным tg-ws-proxy (/apiws?dst=IP),
 * но пускает только на адреса Telegram — чтобы воркер нельзя было
 * использовать как открытый прокси.
 */
private val WORKER_JS = """
import { connect } from "cloudflare:sockets";

// Сети Telegram (DC и медиа).
const TG_NETS = [
  ["149.154.160.0", 20],
  ["91.108.0.0", 16],
  ["91.105.192.0", 23],
  ["185.76.151.0", 24],
  ["95.161.64.0", 20],
];

function ipToInt(ip) {
  const p = ip.split(".").map(Number);
  if (p.length !== 4 || p.some((x) => !Number.isInteger(x) || x < 0 || x > 255)) return null;
  return ((p[0] << 24) | (p[1] << 16) | (p[2] << 8) | p[3]) >>> 0;
}

function isTelegram(ip) {
  const v = ipToInt(ip);
  if (v === null) return false;
  return TG_NETS.some(([net, bits]) => {
    const mask = bits === 0 ? 0 : (~0 << (32 - bits)) >>> 0;
    return (v & mask) === (ipToInt(net) & mask);
  });
}

async function toBytes(data) {
  if (data instanceof ArrayBuffer) return new Uint8Array(data);
  if (typeof data === "string") return new TextEncoder().encode(data);
  if (data && typeof data.arrayBuffer === "function") return new Uint8Array(await data.arrayBuffer());
  return new Uint8Array();
}

export default {
  async fetch(request) {
    if ((request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
      return new Response("Expected websocket", { status: 426 });
    }
    const url = new URL(request.url);
    if (url.pathname === "/echo") {
      // Проверка приложения: возвращает присланное, чтобы понять,
      // не замирают ли данные по дороге.
      const [c, s] = Object.values(new WebSocketPair());
      s.accept();
      s.addEventListener("message", (e) => { try { s.send(e.data); } catch {} });
      return new Response(null, { status: 101, webSocket: c });
    }
    if (url.pathname !== "/apiws") return new Response("Not found", { status: 404 });

    const dst = url.searchParams.get("dst") || "";
    if (!isTelegram(dst)) return new Response("Forbidden", { status: 403 });

    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    server.accept();

    const socket = connect({ hostname: dst, port: 443 });
    const reader = socket.readable.getReader();
    const writer = socket.writable.getWriter();

    server.addEventListener("message", async (event) => {
      try {
        await writer.write(await toBytes(event.data));
      } catch {
        try { server.close(1011, "tcp write failed"); } catch {}
      }
    });

    server.addEventListener("close", async () => {
      try { await writer.close(); } catch {}
      try { socket.close(); } catch {}
    });

    (async () => {
      try {
        while (true) {
          const { value, done } = await reader.read();
          if (done) break;
          if (value) server.send(value);
        }
      } catch {
      } finally {
        try { server.close(); } catch {}
        try { reader.releaseLock(); } catch {}
        try { socket.close(); } catch {}
      }
    })();

    return new Response(null, { status: 101, webSocket: client });
  },
};
""".trimIndent()

/** Название способа на языке системы (нативная библиотека отдаёт русские). */
@Composable
internal fun strategyTitle(id: String, fallback: String): String {
    val res = when (id) {
        "http" -> R.string.st_http
        "direct" -> R.string.st_direct
        "split-sni" -> R.string.st_split_sni
        "tlsrec" -> R.string.st_tlsrec
        "tlsrec-spill" -> R.string.st_tlsrec_spill
        "tlsrec-split" -> R.string.st_tlsrec_split
        "split-1" -> R.string.st_split_1
        "tlsrec-1" -> R.string.st_tlsrec_1
        "multi" -> R.string.st_multi
        "sni-case" -> R.string.st_sni_case
        "port-8443" -> R.string.st_port_8443
        "port-2053" -> R.string.st_port_2053
        "port-2083" -> R.string.st_port_2083
        "port-2096" -> R.string.st_port_2096
        "clean-ip" -> R.string.st_clean_ip
        "clean-ip-8443" -> R.string.st_clean_ip_8443
        "http-80" -> R.string.st_http_80
        "http-8080" -> R.string.st_http_8080
        "http-8880" -> R.string.st_http_8880
        else -> null
    }
    return if (res != null) stringResource(res) else fallback
}
