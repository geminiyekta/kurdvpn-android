package com.v2ray.ang.ui.kurdvpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.ui.main.MainActivity
import com.v2ray.ang.ui.UrlSchemeActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

// KurdVPN v0.3 design language: restrained surfaces, one accent, no glow or fake status.
private val Background = Color(0xFF0C111C)
private val PanelBg = Color(0xFF171E2B)
private val Border = Color(0xFF283345)
private val Accent = Color(0xFF61DBC1)
private val Fore = Color(0xFFF5F7FB)
private val Secondary = Color(0xFF9CAABD)
private val Warning = Color(0xFFE7BD7A)

class KurdVPNHomeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = darkColorScheme(
                    primary = Accent, background = Background, surface = PanelBg,
                    onBackground = Fore, onSurface = Fore, onPrimary = Background
                )) {
                    KurdVpnApp(
                        openXray = { startActivity(Intent(this, MainActivity::class.java)) },
                        sendToXray = { link ->
                            startActivity(Intent(this, UrlSchemeActivity::class.java).apply {
                                action = Intent.ACTION_SEND
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, link)
                            })
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = PanelBg,
        border = BorderStroke(1.dp, Border)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun Heading(title: String, subtitle: String = "") {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = Fore, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        if (subtitle.isNotBlank()) Text(subtitle, color = Secondary, fontSize = 12.sp)
    }
}

@Composable
private fun Action(text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                   enabled: Boolean = true, subtle: Boolean = false) {
    if (subtle) OutlinedButton(onClick = onClick, modifier = modifier, enabled = enabled,
        border = BorderStroke(1.dp, Border), shape = RoundedCornerShape(12.dp)) {
        Text(text, fontSize = 12.sp, color = if (enabled) Fore else Secondary)
    } else Button(onClick = onClick, modifier = modifier, enabled = enabled,
        shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(
            containerColor = Accent, contentColor = Background)) {
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(22.dp),
        color = if (selected) Accent else PanelBg, border = BorderStroke(1.dp, if (selected) Accent else Border)) {
        Text(label, Modifier.padding(horizontal = 13.dp, vertical = 9.dp), fontSize = 12.sp,
            fontWeight = FontWeight.Medium, color = if (selected) Background else Secondary)
    }
}

@Composable
private fun KurdVpnApp(openXray: () -> Unit, sendToXray: (String) -> Unit) {
    val ctx = LocalContext.current
    val store = remember { KurdStore(ctx) }
    val scope = rememberCoroutineScope()
    val configs = remember { mutableStateListOf<ConfigEntry>().apply { addAll(store.configs()) } }
    val groups = remember { mutableStateListOf<String>().apply { addAll(store.groups()) } }
    val dnsItems = remember { mutableStateListOf<DnsEntry>().apply { addAll(store.dns()) } }
    val subs = remember { mutableStateListOf<SubscriptionEntry>().apply { addAll(store.subscriptions()) } }
    val selectedIds = remember { mutableStateListOf<String>() }
    val repos = remember { mutableStateListOf<GitHubCatalog.Repository>() }
    var tab by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ProfilePolicy.Mode.XRAY) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var searchText by remember { mutableStateOf("") }
    var selectedGroup by remember { mutableStateOf("همه") }
    var groupInput by remember { mutableStateOf("") }
    var githubSearch by remember { mutableStateOf("vless") }
    var candidates by remember { mutableStateOf(emptyList<String>()) }
    var showDeleteAll by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editingUri by remember { mutableStateOf("") }
    var dnsLabel by remember { mutableStateOf("") }
    var dnsDomain by remember { mutableStateOf("") }
    var dnsKey by remember { mutableStateOf("") }
    var dnsMethod by remember { mutableStateOf("ChaCha20") }
    var dnsResolvers by remember { mutableStateOf("1.1.1.1\n8.8.8.8") }
    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var socksPort by remember { mutableStateOf("10808") }
    var measurement by remember { mutableStateOf<ManualProbe.Measurement?>(null) }
    var currentProbe by remember { mutableStateOf("") }

    fun saveConfigs() = store.saveConfigs(configs.toList())
    fun importLinks(links: List<String>) {
        val clean = links.distinct().take(1000)
        val group = selectedGroup.takeIf { it !in listOf("همه", "سطل", "علاقه‌مندی") } ?: "اصلی"
        var inserted = 0
        var linked = 0
        clean.forEach { link ->
            val idx = configs.indexOfFirst { it.raw == link }
            if (idx >= 0) {
                val entry = configs[idx]
                if (group !in entry.folders) { configs[idx] = entry.copy(folders = entry.folders + group); linked++ }
            } else { configs.add(store.newEntry(link, group)); inserted++ }
        }
        saveConfigs()
        notice = "$inserted سرور جدید، $linked عضویت لیست؛ تست یا اتصال خودکار انجام نشد"
    }
    fun performFetch(block: suspend () -> List<String>) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }.distinct()
                candidates = result
                notice = "${result.size} کانفیگ پیدا شد؛ واردکردن فقط با تأیید شما انجام می‌شود"
            } catch (e: Exception) {
                notice = "دریافت ناموفق: ${e.javaClass.simpleName}"
            } finally { busy = false }
        }
    }
    fun runProbe(speed: Boolean) {
        val port = socksPort.toIntOrNull()
        if (port == null || port !in 1..65535) { notice = "پورت SOCKS5 معتبر وارد کنید"; return }
        if (busy) return
        busy = true
        measurement = null
        currentProbe = if (speed) "دانلود آزمایشی" else "Facebook HTTPS"
        scope.launch {
            try { measurement = withContext(Dispatchers.IO) { ManualProbe.test(port, speed) } }
            catch (e: Exception) { notice = "آزمایش ناموفق: ${e.javaClass.simpleName}" }
            finally { busy = false }
        }
    }

    if (editingId != null) AlertDialog(onDismissRequest = { editingId = null },
        title = { Text("ویرایش کانفیگ") },
        text = {
            OutlinedTextField(editingUri, { editingUri = it },
                label = { Text("لینک کانفیگ") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
        },
        confirmButton = { TextButton(onClick = {
            val i = configs.indexOfFirst { it.id == editingId }
            val value = ProfilePolicy.extractLinks(editingUri).singleOrNull()
            if (i >= 0 && value != null && configs.none { it.id != editingId && it.raw == value }) {
                configs[i] = configs[i].copy(raw = value)
                saveConfigs(); editingId = null; editingUri = ""
            } else notice = "لینک معتبر یا غیرتکراری وارد کنید"
        }) { Text("ذخیره") } },
        dismissButton = { TextButton(onClick = { editingId = null }) { Text("لغو") } })

    if (showDeleteAll) AlertDialog(onDismissRequest = { showDeleteAll = false },
        title = { Text("انتقال همه کانفیگ‌ها به سطل؟") },
        text = { Text("با تأیید شما همه پروفایل‌های V2Ray به سطل منتقل می‌شوند. اشتراک‌ها و پروفایل‌های White DNS حفظ می‌شوند.") },
        confirmButton = { TextButton(onClick = {
            for (i in configs.indices) configs[i] = configs[i].copy(trashed = true)
            saveConfigs(); selectedIds.clear(); showDeleteAll = false
            notice = "پروفایل‌ها به سطل منتقل شدند"
        }) { Text("تأیید") } },
        dismissButton = { TextButton(onClick = { showDeleteAll = false }) { Text("انصراف") } })

    Column(Modifier.fillMaxSize().background(Background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("KurdVPN", fontWeight = FontWeight.ExtraBold, fontSize = 25.sp, color = Fore)
                Text("PRIVATE CONNECTION MANAGER", fontSize = 9.sp, color = Secondary, letterSpacing = 1.1.sp)
            }
            Surface(color = PanelBg, shape = CircleShape, border = BorderStroke(1.dp, Border)) {
                Text("K", Modifier.padding(horizontal = 17.dp, vertical = 10.dp), color = Accent, fontSize = 19.sp, fontWeight = FontWeight.Black)
            }
        }
        if (notice.isNotBlank()) {
            Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable { notice = "" },
                color = Color(0xFF18352F), shape = RoundedCornerShape(12.dp)) {
                Text(notice, Modifier.padding(12.dp), color = Accent, fontSize = 12.sp)
            }
            Spacer(Modifier.height(9.dp))
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Heading("اتصال", "سه حالت، با نمایش شفاف وضعیت موتور")
                    Panel {
                        Text("حالت موردنظر", fontSize = 12.sp, color = Secondary)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(ProfilePolicy.Mode.XRAY to "V2Ray", ProfilePolicy.Mode.WHITE_DNS to "White DNS", ProfilePolicy.Mode.DUAL to "ترکیبی")
                                .forEach { (m, label) -> Box(Modifier.weight(1f)) { FilterChip(label, mode == m) { mode = m } } }
                        }
                        Spacer(Modifier.height(4.dp))
                        if (mode == ProfilePolicy.Mode.XRAY) {
                            Text("Xray-core", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text("اتصال واقعی از موتور یکپارچه v2rayNG انجام می‌شود. وضعیت اتصال در صفحه موتور قابل بررسی است.", color = Secondary, fontSize = 12.sp)
                            Action("بازکردن موتور و اتصال V2Ray", openXray, Modifier.fillMaxWidth())
                        } else {
                            Text(if (mode == ProfilePolicy.Mode.DUAL) "Dual Engine" else "MasterDNS", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text("این موتور هنوز به سرویس VPN مشترک اندروید متصل نشده است؛ اتصال صوری یا وضعیت سبز ساختگی نمایش داده نمی‌شود.", color = Warning, fontSize = 12.sp)
                            Action("مدیریت پروفایل White DNS", { tab = 4 }, Modifier.fillMaxWidth(), subtle = true)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Panel(Modifier.weight(1f)) {
                            Text("${configs.count { !it.trashed }}", color = Accent, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                            Text("سرور ذخیره‌شده", color = Secondary, fontSize = 11.sp)
                        }
                        Panel(Modifier.weight(1f)) {
                            Text("${groups.size}", color = Fore, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                            Text("لیست شخصی", color = Secondary, fontSize = 11.sp)
                        }
                    }
                    Panel {
                        Heading("ورود سریع", "تمام لینک‌ها را یکجا Paste کنید")
                        OutlinedTextField(importText, { importText = it }, modifier = Modifier.fillMaxWidth(),
                            minLines = 3, maxLines = 5, label = { Text("VLESS / VMess / Trojan / Shadowsocks") })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("Paste", {
                                val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                importText = cb.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: importText
                            }, Modifier.weight(1f), subtle = true)
                            Action("افزودن", {
                                importLinks(GitHubCatalog.extract(importText)); importText = ""
                            }, Modifier.weight(1f))
                        }
                    }
                    Action("مدیریت سرورها", { tab = 1 }, Modifier.fillMaxWidth(), subtle = true)
                    Spacer(Modifier.height(8.dp))
                }
                1 -> Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Heading("مدیریت سرورها", "فیلتر، انتخاب گروهی، لیست‌های شخصی و سطل")
                    OutlinedTextField(searchText, { searchText = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("جست‌وجو در نام، پروتکل یا لیست") }, singleLine = true)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (listOf("همه", "علاقه‌مندی") + groups + "سطل").distinct().forEach { name ->
                            FilterChip(name, selectedGroup == name) { selectedGroup = name; selectedIds.clear() }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(groupInput, { groupInput = it }, modifier = Modifier.weight(1f),
                            label = { Text("نام لیست جدید") }, singleLine = true)
                        Action("ساخت", {
                            val g = ProfilePolicy.cleanGroup(groupInput)
                            if (g.isNotBlank() && g !in groups && g != "سطل" && groups.size < 50) {
                                groups.add(g); store.saveGroups(groups.toList()); groupInput = ""
                            }
                        })
                    }
                    if (selectedGroup in groups) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("تغییر نام لیست", {
                                val g = ProfilePolicy.cleanGroup(groupInput)
                                if (g.isNotBlank() && g !in groups && g != selectedGroup) {
                                    val old = selectedGroup
                                    val idx = groups.indexOf(old)
                                    if (idx >= 0) groups[idx] = g
                                    for (i in configs.indices) if (old in configs[i].folders)
                                        configs[i] = configs[i].copy(folders = (configs[i].folders - old) + g)
                                    selectedGroup = g
                                    store.saveGroups(groups.toList()); saveConfigs(); groupInput = ""
                                } else notice = "برای تغییر نام، نام جدید را در کادر وارد کنید"
                            }, Modifier.weight(1f), subtle = true)
                            Action("حذف لیست", {
                                val old = selectedGroup
                                groups.remove(old)
                                for (i in configs.indices) if (old in configs[i].folders)
                                    configs[i] = configs[i].copy(folders = configs[i].folders - old)
                                selectedGroup = "همه"
                                store.saveGroups(groups.toList()); saveConfigs()
                            }, Modifier.weight(1f), subtle = true)
                        }
                    }
                    val visible = configs.filter { item ->
                        val groupOk = when (selectedGroup) {
                            "همه" -> !item.trashed
                            "سطل" -> item.trashed
                            "علاقه‌مندی" -> !item.trashed && item.favorite
                            else -> !item.trashed && selectedGroup in item.folders
                        }
                        groupOk && (searchText.isBlank() || ProfilePolicy.safeServerLabel(item.raw).contains(searchText, true)
                            || item.raw.substringBefore("://").contains(searchText, true) || item.folders.any { it.contains(searchText, true) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Action("انتخاب همه (${visible.size})", {
                            selectedIds.clear(); selectedIds.addAll(visible.map { it.id })
                        }, Modifier.weight(1f), subtle = true)
                        Action("حذف همه", { showDeleteAll = true }, Modifier.weight(1f), subtle = true)
                    }
                    if (selectedIds.isNotEmpty()) Panel {
                        Text("${selectedIds.size} کانفیگ انتخاب‌شده", fontWeight = FontWeight.Bold, color = Accent)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("افزودن به لیست", {
                                if (selectedGroup !in listOf("همه", "سطل", "علاقه‌مندی")) {
                                    for (i in configs.indices) if (configs[i].id in selectedIds)
                                        configs[i] = configs[i].copy(folders = configs[i].folders + selectedGroup)
                                    saveConfigs(); selectedIds.clear()
                                } else notice = "ابتدا یک لیست شخصی را انتخاب کنید"
                            }, Modifier.weight(1f), subtle = true)
                            Action("سطل", {
                                for (i in configs.indices) if (configs[i].id in selectedIds)
                                    configs[i] = configs[i].copy(trashed = true)
                                saveConfigs(); selectedIds.clear()
                            }, Modifier.weight(1f), subtle = true)
                        }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(visible, key = { it.id }) { item ->
                            Panel {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = item.id in selectedIds, onCheckedChange = { checked ->
                                        if (checked && item.id !in selectedIds) selectedIds.add(item.id)
                                        if (!checked) selectedIds.remove(item.id)
                                    })
                                    Column(Modifier.weight(1f)) {
                                        Text(ProfilePolicy.safeServerLabel(item.raw), color = Fore,
                                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${ProfilePolicy.protocol(item.raw)}  •  ${item.folders.joinToString(" / ")}",
                                            color = Secondary, fontSize = 11.sp, maxLines = 1)
                                    }
                                    Text(if (item.favorite) "★" else "☆", color = Accent,
                                        modifier = Modifier.clickable {
                                            val i = configs.indexOfFirst { it.id == item.id }
                                            if (i >= 0) { configs[i] = item.copy(favorite = !item.favorite); saveConfigs() }
                                        }.padding(9.dp), fontSize = 21.sp)
                                }
                                if (item.trashed) Action("بازیابی", {
                                    val i = configs.indexOfFirst { it.id == item.id }
                                    if (i >= 0) { configs[i] = item.copy(trashed = false); saveConfigs() }
                                }, Modifier.fillMaxWidth(), subtle = true)
                                else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Action("افزودن به موتور V2Ray", { sendToXray(item.raw) }, Modifier.weight(1f), subtle = true)
                                        Action("سطل", {
                                            val i = configs.indexOfFirst { it.id == item.id }
                                            if (i >= 0) { configs[i] = item.copy(trashed = true); saveConfigs() }
                                        }, subtle = true)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Action("ویرایش", { editingId = item.id; editingUri = item.raw }, Modifier.weight(1f), subtle = true)
                                        Action("کپی", {
                                            val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cb.setPrimaryClip(ClipData.newPlainText("KurdVPN config", item.raw))
                                            notice = "کانفیگ در کلیپ‌بورد کپی شد؛ از اشتراک‌گذاری ناخواسته آن خودداری کنید"
                                        }, Modifier.weight(1f), subtle = true)
                                    }
                                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        groups.forEach { group ->
                                            FilterChip(group, group in item.folders) {
                                                val i = configs.indexOfFirst { it.id == item.id }
                                                if (i >= 0) {
                                                    val folders = if (group in item.folders) item.folders - group else item.folders + group
                                                    configs[i] = item.copy(folders = folders); saveConfigs()
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Heading("GitHub و Subscription", "دریافت فقط با درخواست شما؛ بدون تست خودکار")
                    Panel {
                        Text("جست‌وجوی مخازن عمومی", fontWeight = FontWeight.Bold)
                        OutlinedTextField(githubSearch, { githubSearch = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("عبارت جست‌وجو") }, singleLine = true)
                        Action("جست‌وجو در GitHub", {
                            if (!busy) { busy = true; scope.launch {
                                try { val items = withContext(Dispatchers.IO) { GitHubCatalog.searchRepos(githubSearch) }
                                    repos.clear(); repos.addAll(items) }
                                catch (_: Exception) { notice = "جست‌وجو ناموفق بود" }
                                finally { busy = false }
                            } }
                        }, Modifier.fillMaxWidth(), !busy)
                        repos.take(12).forEach { repo ->
                            Action(repo.fullName, { performFetch { GitHubCatalog.fromRepo(repo) } }, Modifier.fillMaxWidth(), !busy, true)
                        }
                        Divider(color = Border)
                        GitHubCatalog.featured.forEach { source ->
                            Action(source.title, { performFetch { GitHubCatalog.fromSource(source) } }, Modifier.fillMaxWidth(), !busy, true)
                        }
                    }
                    if (candidates.isNotEmpty()) Panel {
                        Text("${candidates.size} لینک جدید پیدا شد", color = Accent, fontWeight = FontWeight.Bold)
                        Text("قبل از واردکردن تأیید کنید. منابع عمومی ممکن است غیرقابل‌اعتماد باشند.", color = Secondary, fontSize = 12.sp)
                        Action("افزودن به لیست من", { importLinks(candidates); candidates = emptyList() }, Modifier.fillMaxWidth())
                        Action("انصراف", { candidates = emptyList() }, Modifier.fillMaxWidth(), subtle = true)
                    }
                    Panel {
                        Heading("اشتراک‌های HTTPS", "بدون نیاز به اتصال فعال، اگر دامنه در دسترس باشد")
                        OutlinedTextField(subName, { subName = it }, modifier = Modifier.fillMaxWidth(), label = { Text("نام اشتراک") })
                        OutlinedTextField(subUrl, { subUrl = it }, modifier = Modifier.fillMaxWidth(), label = { Text("لینک HTTPS") })
                        Action("ذخیره اشتراک", {
                            if (subUrl.startsWith("https://") && subUrl.length < 4096) {
                                subs.add(SubscriptionEntry(UUID.randomUUID().toString(), subName.ifBlank { "اشتراک" }, subUrl))
                                store.saveSubscriptions(subs.toList()); subName = ""; subUrl = ""
                            } else notice = "لینک HTTPS معتبر وارد کنید"
                        }, Modifier.fillMaxWidth())
                        subs.forEach { sub ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(sub.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Fore)
                                Action("بروزرسانی", { performFetch { SubscriptionImporter.fetch(sub.url) } }, enabled = !busy, subtle = true)
                                Action("حذف", { subs.remove(sub); store.saveSubscriptions(subs.toList()) }, subtle = true)
                            }
                        }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
                    Spacer(Modifier.height(10.dp))
                }
                3 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Heading("آزمایش اتصال", "پینگ و سرعت فقط به درخواست شما")
                    Panel {
                        Text("پراکسی محلی SOCKS5", fontWeight = FontWeight.SemiBold)
                        Text("ابتدا اتصال Xray را فعال کنید. پورت SOCKS5 باید با پورت واقعی موتور یکسان باشد. تست مستقیماً به اینترنت وصل نمی‌شود.",
                            color = Secondary, fontSize = 12.sp)
                        OutlinedTextField(socksPort, { socksPort = it.filter(Char::isDigit).take(5) },
                            label = { Text("پورت محلی (مثلاً 10808)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                            modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("تست HTTPS", { runProbe(false) }, Modifier.weight(1f), !busy)
                            Action("تست سرعت سبک", { runProbe(true) }, Modifier.weight(1f), !busy, true)
                        }
                        Text("تأخیر = زمان دریافت پاسخ HTTPS، نه ICMP Ping. سرعت = نمونه دانلود ۱۲۸ KiB، نه سرعت قطعی سرور.",
                            color = Secondary, fontSize = 11.sp)
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
                    measurement?.let { m -> Panel {
                        Text(currentProbe, fontSize = 14.sp, color = Secondary)
                        Text(when(m.verdict) {
                            ProfilePolicy.Verdict.REACHABLE -> "پاسخ معتبر دریافت شد"
                            ProfilePolicy.Verdict.REJECTED -> "سایت پاسخ داده اما درخواست را رد کرده"
                            ProfilePolicy.Verdict.TIMEOUT -> "Timeout / نامطمئن"
                            else -> "اتصال آزمایشی ناموفق"
                        }, color = if (m.verdict == ProfilePolicy.Verdict.REACHABLE) Accent else Warning, fontWeight = FontWeight.Bold)
                        Text("تأخیر: ${m.latencyMs?.let { "$it ms" } ?: "—"}", fontSize = 15.sp)
                        Text("سرعت نمونه: ${m.kbps?.let { "%.0f Kbps".format(it) } ?: "—"}", fontSize = 15.sp)
                        Text(m.detail, color = Secondary, fontSize = 12.sp)
                    } }
                    Panel {
                        Heading("تشخیص قابل‌اعتماد", "تست موفق، امنیت سرور را تضمین نمی‌کند")
                        Text("• یک Timeout کانفیگ را حذف نمی‌کند.\n• تست سرعت از یک مقصد، سرعت همه سایت‌ها را نشان نمی‌دهد.\n• تست فقط از SOCKS محلی انتخاب‌شده عبور می‌کند.",
                            color = Secondary, fontSize = 12.sp)
                    }
                }
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Heading("White DNS / MasterDNS", "ثبت امن پروفایل‌ها برای موتور DNS Tunnel")
                    Panel {
                        Text("موتور اتصال هنوز ادغام نشده", color = Warning, fontWeight = FontWeight.Bold)
                        Text("پروفایل‌ها قابل ذخیره و ویرایش‌اند. اجرای واقعی White DNS و حالت ترکیبی به کتابخانه Go/AAR و مسیریاب TUN مشترک نیاز دارد.",
                            color = Secondary, fontSize = 12.sp)
                    }
                    Panel {
                        OutlinedTextField(dnsLabel, { dnsLabel = it }, label = { Text("نام پروفایل") }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(dnsDomain, { dnsDomain = it }, label = { Text("Domain") }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(dnsKey, { dnsKey = it }, label = { Text("Encryption Key") },
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            listOf("ChaCha20", "AES-GCM", "XOR").forEach { m ->
                                FilterChip(m, dnsMethod == m) { dnsMethod = m }
                            }
                        }
                        OutlinedTextField(dnsResolvers, { dnsResolvers = it }, label = { Text("DNS Resolverها، هرکدام در یک خط") },
                            modifier = Modifier.fillMaxWidth(), minLines = 2)
                        Action("ذخیره پروفایل", {
                            val servers = dnsResolvers.lines().map(String::trim).filter(String::isNotBlank)
                            val resolversValid = servers.isNotEmpty() && servers.all {
                                it.matches(Regex("[0-9a-fA-F.:]+"))
                            }
                            if (!ProfilePolicy.allowDomain(dnsDomain) || dnsKey.isBlank() || !resolversValid) {
                                notice = "Domain، کلید یا Resolver معتبر نیست"
                            } else {
                                dnsItems.add(DnsEntry(UUID.randomUUID().toString(), dnsLabel.ifBlank { dnsDomain }, dnsDomain, dnsKey, dnsResolvers, dnsMethod))
                                store.saveDns(dnsItems.toList()); dnsKey = ""
                                notice = "پروفایل ذخیره شد؛ موتور اتصال هنوز آماده نیست"
                            }
                        }, Modifier.fillMaxWidth())
                    }
                    dnsItems.forEach { item -> Panel {
                        Text(item.label, color = Fore, fontWeight = FontWeight.Bold)
                        Text("${item.domain}  •  ${item.method}", color = Secondary, fontSize = 12.sp)
                        Action("حذف پروفایل", {
                            dnsItems.removeAll { it.id == item.id }; store.saveDns(dnsItems.toList())
                        }, Modifier.fillMaxWidth(), subtle = true)
                    } }
                }
            }
        }
        NavigationBar(containerColor = PanelBg, tonalElevation = 0.dp) {
            listOf("اتصال", "سرورها", "GitHub", "تست", "DNS").forEachIndexed { index, label ->
                val symbol = listOf("◈", "▤", "⌕", "◷", "◇")[index]
                NavigationBarItem(selected = tab == index, onClick = { tab = index },
                    icon = { Text(symbol, fontSize = 22.sp) },
                    label = { Text(label, fontSize = 10.sp) },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Accent,
                        selectedTextColor = Accent, indicatorColor = Border,
                        unselectedIconColor = Secondary, unselectedTextColor = Secondary))
            }
        }
    }
}
