package com.amurcanov.tgwsproxy.ui

import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amurcanov.tgwsproxy.NativeProxy
import com.amurcanov.tgwsproxy.ProxyService
import com.amurcanov.tgwsproxy.R
import com.amurcanov.tgwsproxy.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun generateRandomSecret(): String {
    val bytes = ByteArray(16)
    java.security.SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

fun openTelegram(context: Context, url: String) {
    try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(
            context,
            R.string.telegram_not_found,
            Toast.LENGTH_SHORT
        ).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTab(settingsStore: SettingsStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updateInterval by settingsStore.updateCheckIntervalHours.collectAsStateWithLifecycle(
        initialValue = com.amurcanov.tgwsproxy.DEFAULT_UPDATE_CHECK_INTERVAL_HOURS
    )
    val isRunning by ProxyService.isRunning.collectAsStateWithLifecycle()

    val isReady by settingsStore.isReady.collectAsStateWithLifecycle(initialValue = false)
    val isExperimental by settingsStore.isExperimentalMode.collectAsStateWithLifecycle(initialValue = false)

    val savedIsDcAuto by settingsStore.isDcAuto.collectAsStateWithLifecycle(initialValue = true)
    val savedDc1 by settingsStore.dc1.collectAsStateWithLifecycle(initialValue = "")
    val savedDc2 by settingsStore.dc2.collectAsStateWithLifecycle(initialValue = SettingsStore.DEFAULT_DIRECT_DC2_IP)
    val savedDc3 by settingsStore.dc3.collectAsStateWithLifecycle(initialValue = "")
    val savedDc4 by settingsStore.dc4.collectAsStateWithLifecycle(initialValue = SettingsStore.DEFAULT_DIRECT_DC4_IP)
    val savedDc5 by settingsStore.dc5.collectAsStateWithLifecycle(initialValue = "")
    val savedDc203 by settingsStore.dc203.collectAsStateWithLifecycle(initialValue = "")
    val savedDc1m by settingsStore.dc1m.collectAsStateWithLifecycle(initialValue = "")
    val savedDc2m by settingsStore.dc2m.collectAsStateWithLifecycle(initialValue = "")
    val savedDc3m by settingsStore.dc3m.collectAsStateWithLifecycle(initialValue = "")
    val savedDc4m by settingsStore.dc4m.collectAsStateWithLifecycle(initialValue = "")
    val savedDc5m by settingsStore.dc5m.collectAsStateWithLifecycle(initialValue = "")
    val savedDc203m by settingsStore.dc203m.collectAsStateWithLifecycle(initialValue = "")
    val savedPort by settingsStore.port.collectAsStateWithLifecycle(initialValue = "1443")
    val savedBindIp by settingsStore.bindIp.collectAsStateWithLifecycle(initialValue = "127.0.0.1")
    val savedPoolSize by settingsStore.poolSize.collectAsStateWithLifecycle(initialValue = 4)
    val savedCfEnabled by settingsStore.cfproxyEnabled.collectAsStateWithLifecycle(initialValue = true)
    val savedCustomDomainEnabled by settingsStore.customCfDomainEnabled.collectAsStateWithLifecycle(initialValue = false)
    val savedCustomDomain by settingsStore.customCfDomain.collectAsStateWithLifecycle(initialValue = "")
    val autoStartOnBoot by settingsStore.autoStartOnBoot.collectAsStateWithLifecycle(initialValue = false)
    val savedSecretKey by settingsStore.secretKey.collectAsStateWithLifecycle(initialValue = "LOADING")
    val savedWorkers by settingsStore.cfWorkerDomains.collectAsStateWithLifecycle(initialValue = "")
    val savedDpiMode by settingsStore.dpiMode.collectAsStateWithLifecycle(initialValue = "auto")
    val savedDpiFixed by settingsStore.dpiFixed.collectAsStateWithLifecycle(initialValue = "http")
    val savedCleanIps by settingsStore.dpiCleanIps.collectAsStateWithLifecycle(initialValue = "")

    if (!isReady) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp
            )
        }
        return
    }

    var isDcAuto by rememberSaveable(savedIsDcAuto) { mutableStateOf(savedIsDcAuto) }
    var experimentalMode by rememberSaveable(isExperimental) { mutableStateOf(isExperimental) }
    var dc1Text by rememberSaveable(savedDc1) { mutableStateOf(savedDc1) }
    var dc2Text by rememberSaveable(savedDc2) { mutableStateOf(savedDc2) }
    var dc3Text by rememberSaveable(savedDc3) { mutableStateOf(savedDc3) }
    var dc4Text by rememberSaveable(savedDc4) { mutableStateOf(savedDc4) }
    var dc5Text by rememberSaveable(savedDc5) { mutableStateOf(savedDc5) }
    var dc203Text by rememberSaveable(savedDc203) { mutableStateOf(savedDc203) }
    var dc1mText by rememberSaveable(savedDc1m) { mutableStateOf(savedDc1m) }
    var dc2mText by rememberSaveable(savedDc2m) { mutableStateOf(savedDc2m) }
    var dc3mText by rememberSaveable(savedDc3m) { mutableStateOf(savedDc3m) }
    var dc4mText by rememberSaveable(savedDc4m) { mutableStateOf(savedDc4m) }
    var dc5mText by rememberSaveable(savedDc5m) { mutableStateOf(savedDc5m) }
    var dc203mText by rememberSaveable(savedDc203m) { mutableStateOf(savedDc203m) }

    var portText by rememberSaveable(savedPort) { mutableStateOf(savedPort) }
    var bindIpText by rememberSaveable(savedBindIp) { mutableStateOf(savedBindIp) }
    var selectedPoolSize by rememberSaveable(savedPoolSize) { mutableIntStateOf(savedPoolSize) }
    var cfEnabled by rememberSaveable(savedCfEnabled) { mutableStateOf(savedCfEnabled) }
    var customCfDomainEnabled by rememberSaveable(savedCustomDomainEnabled) { mutableStateOf(savedCustomDomainEnabled) }
    var customCfDomain by rememberSaveable(savedCustomDomain) { mutableStateOf(savedCustomDomain) }
    var secretKeyText by remember(savedSecretKey) { mutableStateOf(if (savedSecretKey == "LOADING") "" else savedSecretKey) }
    var workers by rememberSaveable(savedWorkers) { mutableStateOf(savedWorkers) }
    var dpiMode by rememberSaveable(savedDpiMode) { mutableStateOf(savedDpiMode) }
    var dpiFixed by rememberSaveable(savedDpiFixed) { mutableStateOf(savedDpiFixed) }
    var cleanIps by rememberSaveable(savedCleanIps) { mutableStateOf(savedCleanIps) }

    LaunchedEffect(savedSecretKey) {
        if (savedSecretKey == "") {
            val generated = generateRandomSecret()
            secretKeyText = generated
            settingsStore.saveSecretKey(generated)
        } else if (savedSecretKey != "LOADING") {
            secretKeyText = savedSecretKey
        }
    }

    var saveJob by remember { mutableStateOf<Job?>(null) }

    fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(300)
            settingsStore.saveAll(
                isDcAuto, dc1Text, dc2Text, dc3Text, dc4Text, dc5Text, dc203Text,
                dc1mText, dc2mText, dc3mText, dc4mText, dc5mText, dc203mText,
                experimentalMode, bindIpText, portText, selectedPoolSize,
                cfEnabled, customCfDomainEnabled, customCfDomain, secretKeyText
            )
            settingsStore.saveCloudflare(workers, customCfDomainEnabled, customCfDomain, dpiMode, dpiFixed, cleanIps)
        }
    }

    // Какая шторка открыта.
    var sheet by rememberSaveable { mutableStateOf("") }
    var showIpSetupDialog by rememberSaveable { mutableStateOf(false) }
    val strategies = remember { loadStrategies() }

    var probing by remember { mutableStateOf(false) }
    var probeTarget by remember { mutableStateOf("") }
    var probeResults by remember { mutableStateOf<List<ProbeResult>?>(null) }
    var probeWorker by remember { mutableStateOf(false) }

    fun runWorkerCheck() {
        val worker = firstDomain(workers)
        if (worker.isEmpty()) {
            Toast.makeText(context, R.string.set_wcheck_need, Toast.LENGTH_SHORT).show()
            return
        }
        probing = true
        probeWorker = true
        probeTarget = worker
        probeResults = null
        scope.launch {
            val json = withContext(Dispatchers.IO) {
                try {
                    NativeProxy.setCfProxyCacheDir(context.cacheDir.absolutePath)
                    com.amurcanov.tgwsproxy.NetworkWatch.apply(context)
                    NativeProxy.setDpiConfig(dpiMode, dpiFixed, cleanIps)
                    NativeProxy.checkWorker(worker)
                } catch (t: Throwable) {
                    null
                }
            }
            probeResults = parseProbe(json)
            probing = false
        }
    }

    fun runProbe() {
        val worker = firstDomain(workers)
        val cfDomain = if (customCfDomainEnabled) firstDomain(customCfDomain) else ""
        val (target, isWorker) = when {
            worker.isNotEmpty() -> worker to true
            cfDomain.isNotEmpty() -> cfDomain to false
            else -> {
                Toast.makeText(context, R.string.set_probe_need, Toast.LENGTH_SHORT).show()
                return
            }
        }
        probing = true
        probeWorker = false
        probeTarget = target
        probeResults = null
        scope.launch {
            val json = withContext(Dispatchers.IO) {
                try {
                    NativeProxy.setCfProxyCacheDir(context.cacheDir.absolutePath)
                    com.amurcanov.tgwsproxy.NetworkWatch.apply(context)
                    NativeProxy.setDpiConfig(dpiMode, dpiFixed, cleanIps)
                    NativeProxy.dpiProbe(target, isWorker)
                } catch (t: Throwable) {
                    null
                }
            }
            probeResults = parseProbe(json)
            probing = false
        }
    }

    if (showIpSetupDialog) {
        IpSetupDialog(
            isExperimental = experimentalMode,
            onExperimentalChange = { experimentalMode = it; scheduleSave() },
            dc1Text = dc1Text, onDc1Change = { dc1Text = it; scheduleSave() },
            dc2Text = dc2Text, onDc2Change = { dc2Text = it; scheduleSave() },
            dc3Text = dc3Text, onDc3Change = { dc3Text = it; scheduleSave() },
            dc4Text = dc4Text, onDc4Change = { dc4Text = it; scheduleSave() },
            dc5Text = dc5Text, onDc5Change = { dc5Text = it; scheduleSave() },
            dc203Text = dc203Text, onDc203Change = { dc203Text = it; scheduleSave() },
            dc1mText = dc1mText, onDc1mChange = { dc1mText = it; scheduleSave() },
            dc2mText = dc2mText, onDc2mChange = { dc2mText = it; scheduleSave() },
            dc3mText = dc3mText, onDc3mChange = { dc3mText = it; scheduleSave() },
            dc4mText = dc4mText, onDc4mChange = { dc4mText = it; scheduleSave() },
            dc5mText = dc5mText, onDc5mChange = { dc5mText = it; scheduleSave() },
            dc203mText = dc203mText, onDc203mChange = { dc203mText = it; scheduleSave() },
            onDismiss = { showIpSetupDialog = false }
        )
    }

    if (probing || probeResults != null) {
        ProbeDialog(
            target = probeTarget,
            probing = probing,
            results = probeResults.orEmpty(),
            onUse = { id -> dpiMode = "fixed"; dpiFixed = id; scheduleSave(); probeResults = null },
            onDismiss = { if (!probing) probeResults = null },
            workerCheck = probeWorker,
            selectable = strategies.map { it.id }.toSet()
        )
    }

    val closeSheet = { sheet = "" }
    when (sheet) {
        "worker" -> {
            var draft by remember { mutableStateOf(workers) }
            SettingsSheet(
                title = stringResource(R.string.set_worker_title),
                description = stringResource(R.string.set_worker_desc),
                onDismiss = closeSheet,
                confirmText = stringResource(R.string.set_save),
                dismissText = stringResource(R.string.set_cancel),
                onConfirm = { workers = draft.replace("\n", ",").trim(); scheduleSave(); closeSheet() }
            ) {
                SetupStep(1, stringResource(R.string.set_worker_step1))
                SetupStep(2, stringResource(R.string.set_worker_step2))
                SetupStep(3, stringResource(R.string.set_worker_step3))
                SetupStep(4, stringResource(R.string.set_worker_step4))
                OutlinedButton(
                    onClick = { copyWorkerCode(context) },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.set_worker_copy))
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(stringResource(R.string.set_worker_field)) },
                    supportingText = { Text(stringResource(R.string.set_worker_field_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                )
                Text(stringResource(R.string.set_worker_blocked), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        "cfdomain" -> {
            var useDraft by remember { mutableStateOf(customCfDomainEnabled) }
            var draft by remember { mutableStateOf(customCfDomain) }
            SettingsSheet(
                title = stringResource(R.string.set_cfdomain_title),
                description = stringResource(R.string.set_cfdomain_desc),
                onDismiss = closeSheet,
                confirmText = stringResource(R.string.set_save),
                dismissText = stringResource(R.string.set_cancel),
                onConfirm = {
                    customCfDomainEnabled = useDraft && draft.isNotBlank()
                    customCfDomain = draft.trim()
                    scheduleSave(); closeSheet()
                }
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.set_cfdomain_use), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = useDraft, onCheckedChange = { useDraft = it })
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.trim() },
                    enabled = useDraft,
                    label = { Text(stringResource(R.string.set_cfdomain_field)) },
                    placeholder = { Text("example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                )
            }
        }
        "ips" -> {
            var draft by remember { mutableStateOf(cleanIps) }
            SettingsSheet(
                title = stringResource(R.string.set_ips_title),
                description = stringResource(R.string.set_ips_desc),
                onDismiss = closeSheet,
                confirmText = stringResource(R.string.set_save),
                dismissText = stringResource(R.string.set_cancel),
                onConfirm = { cleanIps = draft.trim(); scheduleSave(); closeSheet() }
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.filter { c -> c.isDigit() || c == '.' || c == ',' || c == ' ' } },
                    label = { Text(stringResource(R.string.set_ips_field)) },
                    placeholder = { Text("104.16.1.1, 188.114.97.7") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                )
            }
        }
        "method" -> {
            SettingsSheet(
                title = stringResource(R.string.set_method_pick),
                description = null,
                onDismiss = closeSheet
            ) {
                strategies.forEach { st ->
                    Surface(
                        onClick = { dpiFixed = st.id; scheduleSave(); closeSheet() },
                        shape = RoundedCornerShape(16.dp),
                        color = if (st.id == dpiFixed) MaterialTheme.colorScheme.secondaryContainer
                        else androidx.compose.ui.graphics.Color.Transparent,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = st.id == dpiFixed, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(strategyTitle(st.id, st.title), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
        "address" -> {
            var ipDraft by remember { mutableStateOf(bindIpText) }
            var portDraft by remember { mutableStateOf(portText) }
            SettingsSheet(
                title = stringResource(R.string.set_addr_title),
                description = stringResource(R.string.set_addr_desc),
                onDismiss = closeSheet,
                confirmText = stringResource(R.string.set_save),
                dismissText = stringResource(R.string.set_cancel),
                onConfirm = { bindIpText = ipDraft; portText = portDraft; scheduleSave(); closeSheet() }
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = ipDraft,
                        onValueChange = { ipDraft = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text(stringResource(R.string.set_addr_ip)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1.6f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    OutlinedTextField(
                        value = portDraft,
                        onValueChange = { v -> v.filter { it.isDigit() }.take(5).let { portDraft = it } },
                        label = { Text(stringResource(R.string.port)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp)
                    )
                }
            }
        }
        "secret" -> {
            SettingsSheet(
                title = stringResource(R.string.set_secret_title),
                description = stringResource(R.string.set_secret_desc),
                onDismiss = closeSheet
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        secretKeyText,
                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(16.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("secret", secretKeyText))
                            Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(24.dp)
                    ) { Text(stringResource(R.string.copy)) }
                    Button(
                        onClick = {
                            val newKey = generateRandomSecret()
                            secretKeyText = newKey
                            scope.launch { settingsStore.saveSecretKey(newKey) }
                            scheduleSave()
                        },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(24.dp)
                    ) { Text(stringResource(R.string.set_secret_new)) }
                }
            }
        }
    }

    val workerList = remember(workers) { domainList(workers) }
    val workerSubtitle = when (workerList.size) {
        0 -> stringResource(R.string.set_not_set)
        1 -> workerList[0]
        else -> stringResource(R.string.set_worker_more, workerList[0], workerList.size - 1)
    }
    val dcSubtitle = if (cfEnabled) {
        stringResource(if (workerList.isNotEmpty()) R.string.set_dc_auto_worker else R.string.set_dc_auto)
    } else {
        val list = listOf("DC1" to dc1Text, "DC2" to dc2Text, "DC3" to dc3Text, "DC4" to dc4Text)
            .filter { it.second.isNotBlank() }.joinToString(", ") { it.first }
        if (list.isEmpty()) stringResource(R.string.set_dc_default) else stringResource(R.string.set_dc_manual, list)
    }
    val locked = isRunning

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.settings),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        if (isRunning) {
            RunningBanner(stringResource(R.string.set_running_banner))
        }

        SettingsGroup(stringResource(R.string.set_group_route)) {
            SettingsSwitchRow(
                icon = Icons.Default.Cloud,
                title = stringResource(R.string.set_cf_title),
                subtitle = stringResource(if (cfEnabled) R.string.set_cf_on else R.string.set_cf_off),
                checked = cfEnabled,
                enabled = !locked,
                onChange = { cfEnabled = it; isDcAuto = it; scheduleSave() }
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.Bolt,
                title = stringResource(R.string.set_worker_title),
                subtitle = workerSubtitle,
                locked = locked,
                accent = workerList.isNotEmpty(),
                onClick = { sheet = "worker" }
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.Language,
                title = stringResource(R.string.set_cfdomain_title),
                subtitle = if (customCfDomainEnabled && customCfDomain.isNotBlank()) customCfDomain
                else stringResource(R.string.set_off),
                enabled = cfEnabled,
                locked = locked,
                onClick = { sheet = "cfdomain" }
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.Dns,
                title = stringResource(R.string.set_dc_title),
                subtitle = dcSubtitle,
                enabled = !cfEnabled,
                locked = locked,
                onClick = { showIpSetupDialog = true }
            )
        }

        SettingsGroup(stringResource(R.string.set_group_bypass)) {
            SettingsRow(
                icon = Icons.Default.Shield,
                title = stringResource(R.string.set_method_title),
                subtitle = stringResource(
                    when (dpiMode) {
                        "off" -> R.string.set_mode_off_desc
                        "fixed" -> R.string.set_mode_manual_desc
                        else -> R.string.set_mode_auto_desc
                    }
                )
            )
            SettingsSegmented(
                options = listOf(
                    "auto" to stringResource(R.string.set_mode_auto),
                    "fixed" to stringResource(R.string.set_mode_manual),
                    "off" to stringResource(R.string.set_mode_off)
                ),
                selected = dpiMode,
                enabled = !locked,
                onSelect = { dpiMode = it; scheduleSave() }
            )
            if (dpiMode == "fixed") {
                SettingsDivider()
                SettingsRow(
                    icon = Icons.Default.Tune,
                    title = stringResource(R.string.set_method_pick),
                    subtitle = strategyTitle(dpiFixed, strategies.firstOrNull { it.id == dpiFixed }?.title ?: dpiFixed),
                    locked = locked,
                    onClick = { sheet = "method" }
                )
            }
            if (dpiMode != "off") {
                SettingsDivider()
                SettingsRow(
                    icon = Icons.Default.Router,
                    title = stringResource(R.string.set_ips_title),
                    subtitle = cleanIps.ifBlank { stringResource(R.string.set_ips_auto) },
                    locked = locked,
                    onClick = { sheet = "ips" }
                )
            }
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.CloudDone,
                title = stringResource(R.string.set_wcheck_row),
                subtitle = stringResource(R.string.set_wcheck_sub),
                onClick = { runWorkerCheck() }
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.NetworkCheck,
                title = stringResource(R.string.set_test_title),
                subtitle = stringResource(R.string.set_test_sub),
                onClick = { runProbe() }
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.RestartAlt,
                title = stringResource(R.string.set_reset_title),
                subtitle = stringResource(R.string.set_reset_sub),
                onClick = {
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            NativeProxy.setCfProxyCacheDir(context.cacheDir.absolutePath)
                            NativeProxy.dpiReset()
                        }
                    }
                    Toast.makeText(context, R.string.set_reset_done, Toast.LENGTH_SHORT).show()
                }
            )
        }

        SettingsGroup(stringResource(R.string.set_group_proxy)) {
            SettingsRow(
                icon = Icons.Default.SettingsEthernet,
                title = stringResource(R.string.set_addr_title),
                subtitle = "$bindIpText:$portText",
                locked = locked,
                onClick = { sheet = "address" }
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.VpnKey,
                title = stringResource(R.string.set_secret_title),
                subtitle = maskSecret(secretKeyText),
                locked = locked,
                onClick = { sheet = "secret" }
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.Layers,
                title = stringResource(R.string.set_pool_title),
                subtitle = stringResource(R.string.set_pool_sub)
            )
            SettingsSegmented(
                options = listOf(2 to "2", 4 to "4", 6 to "6"),
                selected = selectedPoolSize,
                enabled = !locked,
                onSelect = { selectedPoolSize = it; scheduleSave() }
            )
        }

        SettingsGroup(stringResource(R.string.set_group_app)) {
            SettingsRow(
                icon = Icons.Default.Share,
                title = stringResource(R.string.logs_share),
                subtitle = stringResource(R.string.logs_share_sub),
                onClick = { shareLogs(context, scope) }
            )
            SettingsDivider()
            SettingsSwitchRow(
                icon = Icons.Default.PowerSettingsNew,
                title = stringResource(R.string.set_autostart_title),
                subtitle = stringResource(R.string.set_autostart_sub),
                checked = autoStartOnBoot,
                onChange = { enabled -> scope.launch { settingsStore.saveAutoStartOnBoot(enabled) } }
            )
            SettingsDivider()
            SettingsSwitchRow(
                icon = Icons.Default.SystemUpdate,
                title = stringResource(R.string.set_autoupdate_title),
                subtitle = stringResource(R.string.set_autoupdate_sub),
                checked = updateInterval != com.amurcanov.tgwsproxy.UPDATE_CHECK_NEVER,
                onChange = { on ->
                    scope.launch {
                        settingsStore.saveUpdateCheckIntervalHours(
                            if (on) com.amurcanov.tgwsproxy.DEFAULT_UPDATE_CHECK_INTERVAL_HOURS
                            else com.amurcanov.tgwsproxy.UPDATE_CHECK_NEVER
                        )
                    }
                }
            )
        }

        Spacer(Modifier.height(4.dp))
    }
}

private fun domainList(raw: String): List<String> =
    raw.split(',', ';', ' ', '\n')
        .map { it.trim().removePrefix("https://").removePrefix("http://").trimEnd('/') }
        .filter { it.contains('.') }
        .distinct()

private fun maskSecret(s: String): String =
    if (s.length < 12) s else s.take(6) + "…" + s.takeLast(4)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IpSetupDialog(
    isExperimental: Boolean,
    onExperimentalChange: (Boolean) -> Unit,
    dc1Text: String, onDc1Change: (String) -> Unit,
    dc2Text: String, onDc2Change: (String) -> Unit,
    dc3Text: String, onDc3Change: (String) -> Unit,
    dc4Text: String, onDc4Change: (String) -> Unit,
    dc5Text: String, onDc5Change: (String) -> Unit,
    dc203Text: String, onDc203Change: (String) -> Unit,
    dc1mText: String, onDc1mChange: (String) -> Unit,
    dc2mText: String, onDc2mChange: (String) -> Unit,
    dc3mText: String, onDc3mChange: (String) -> Unit,
    dc4mText: String, onDc4mChange: (String) -> Unit,
    dc5mText: String, onDc5mChange: (String) -> Unit,
    dc203mText: String, onDc203mChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val onIpChange = { newValue: String, update: (String) -> Unit ->
        update(newValue.filter { it.isDigit() || it == '.' })
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .wrapContentHeight()
                .heightIn(max = 560.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(R.string.dc_addresses),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                @Composable
                fun dcInput(label: String, value: String, update: (String) -> Unit) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        OutlinedTextField(
                            value = value,
                            onValueChange = { onIpChange(it, update) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(24.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                            )
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (isExperimental) {
                        dcInput("DC1", dc1Text, onDc1Change)
                        dcInput("DC2", dc2Text, onDc2Change)
                        dcInput("DC3", dc3Text, onDc3Change)
                        dcInput("DC4", dc4Text, onDc4Change)
                        dcInput("DC5", dc5Text, onDc5Change)
                        dcInput("DC203", dc203Text, onDc203Change)

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Text(stringResource(R.string.media_dcs), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                        dcInput("DC1m", dc1mText, onDc1mChange)
                        dcInput("DC2m", dc2mText, onDc2mChange)
                        dcInput("DC3m", dc3mText, onDc3mChange)
                        dcInput("DC4m", dc4mText, onDc4mChange)
                        dcInput("DC5m", dc5mText, onDc5mChange)
                        dcInput("DC203m", dc203mText, onDc203mChange)
                    } else {
                        dcInput("DC2", dc2Text, onDc2Change)
                        dcInput("DC4", dc4Text, onDc4Change)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.experimental_mode),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Switch(
                        checked = isExperimental,
                        onCheckedChange = onExperimentalChange
                    )
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text(stringResource(R.string.done), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
