package app.fds

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import app.fds.core.cage.Cage
import app.fds.core.cage.CageClock
import app.fds.core.cage.CageNetworkPolicy
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import app.fds.core.cage.ABILITIES
import app.fds.core.cage.Ban
import app.fds.core.cage.Feature
import app.fds.core.cage.OldSwitches
import app.fds.core.cage.PhoneScope
import app.fds.core.cage.ToolEffects
import app.fds.core.cage.CageTarget
import app.fds.core.cage.CageGate
import app.fds.core.cage.Declined
import app.fds.core.cage.Kind
import app.fds.core.cage.Lists
import app.fds.core.cage.MAX_BANS
import app.fds.core.cage.Temp
import app.fds.update.SensitiveConfirm
import app.fds.update.SensitivePolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Core 取权限快照的唯一入口（docs/FDS-CAGE.md 第 12 节）。
 * 执行前、结果离机前各取一次，不缓存；两次快照不相等就按策略已变更处理。
 */
internal object CageAccess {
    private const val KEY = "cage_records_v1"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun clock(c: Context) = CageClock(
        try { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT) } catch (_: Exception) { -1 },
        SystemClock.elapsedRealtime()
    )

    fun deviceOwner(c: Context): Boolean = try {
        c.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(c.packageName) == true
    } catch (_: Exception) { false }

    /** 主体必须是现存的本地角色或配对。已删除的角色、已撤销的配对没有权限。 */
    fun known(c: Context, subject: String): Boolean = try {
        when {
            subject.startsWith("local:") -> subject.removePrefix("local:").let { app.fds.plugin.Plugins.knows(c, it) || it in Characters.ids(prefs(c)) }
            subject.startsWith("ext:") -> subject.removePrefix("ext:").let { id ->
                id.isNotEmpty() && app.fds.relay.ExternalPairing.current.connections().any { it.id == id } }
            subject.startsWith("device:") -> app.fds.relay.link.Devices.controllers(c).any { Principals.deviceId(it.id) == subject }
            else -> false
        }
    } catch (_: Exception) { false }

    /** 整份存储损坏返回 null。 */
    private fun all(c: Context): JsonObject? {
        val raw = prefs(c).getString(KEY, null) ?: return JsonObject(emptyMap())
        return try { Json.parseToJsonElement(raw) as? JsonObject } catch (_: Exception) { null }
    }

    /** 没设置过返回默认记录；损坏返回 null。 */
    @Synchronized fun record(c: Context, subject: String): CageRecord? {
        val root = all(c) ?: return null
        val r = when (val v = root[subject]) { null -> start(c, subject); is JsonObject -> Cage.decode(v); else -> null } ?: return null
        return if (switched(c)) r else converted(c, r, subject, oldSwitches(c))
    }

    // ---- 旧的全局开关：换算成每个智能体自己的设置，只做一次，换算完就删掉旧值。换算本身要一直留着：从旧版本直接更新、恢复旧备份时都用得到 ----

    internal const val SWITCHED = "cage_switched_v1"
    private const val START = "cage_start_v1"
    private const val REPORT = "cage_switch_report_v1"
    /** 从这一刻起新添加的外部 AI 和设备，默认不能读取通知。以前已有的不变。 */
    private const val SINCE = "cage_since_v1"
    /** 换算后不再有用的旧设置。「应用黑名单」另外处理，见 [OLD_BLACK]。agent_grants 是按工具记的「不再询问」，已改为按能力设置。 */
    private val OLD_KEYS = listOf("allow_read", "allow_touch", "allow_type", "allow_ocr", "allow_settings", "allow_clipboard", "allow_shizuku", "allow_web", "allow_notif",
        "files_mode", "files_dirs", "files_dirs_exact", "app_list_mode", "app_white", "agent_grants", "companion_on")
    /** 旧黑名单太长、放不进全局禁令时仍按旧名单拦。 */
    internal const val OLD_BLACK = "cage_old_black_v1"

    /** 还没换算完时，每次读取都当场换算，结果相同，不会有一刻按更宽的算。 */
    internal fun switched(c: Context) = prefs(c).getBoolean(SWITCHED, false)

    private fun oldSwitches(c: Context): OldSwitches.Old { val p = prefs(c); val mode = p.getString("files_mode", "off") ?: "off"
        return OldSwitches.Old(mode, if (mode != "folders") emptySet() else app.fds.tools.files.PhonePaths.allowed(p.getStringSet("files_dirs", setOf("Download")).orEmpty(),
            app.fds.tools.files.PhonePaths.directories(app.fds.tools.files.FsGuard.root()), p.getBoolean("files_dirs_exact", false)),
            p.getStringSet("app_black", emptySet()).orEmpty()) { k -> if (p.contains(k)) p.getBoolean(k, false) else null } }

    private fun kind(subject: String) = if (Principals.remote(subject)) "remote" else "local"

    /** 以前换算过的手机，旧值已经删了（恢复旧备份时会走到这里）：没有旧值按关闭算，当初定下的限制也一起加上，只会更严。 */
    private fun converted(c: Context, r: CageRecord, subject: String, old: OldSwitches.Old): CageRecord? {
        val now = OldSwitches.convert(r, old, Principals.remote(subject))
        if (prefs(c).getString(START, null) == null) return now
        val begin = begin(c, subject) ?: return null
        return now.copy(off = now.off + begin.off, network = now.network && begin.network, readNotifications = now.readNotifications && begin.readNotifications, inside = PhoneScope.both(now.inside, begin.inside))
    }
    /** 还没有记录的智能体从哪里开始：换算时定下。读不出来按损坏处理。 */
    private fun start(c: Context, subject: String): CageRecord? = begin(c, subject)?.let { if (it.readNotifications && late(c, subject)) it.copy(readNotifications = false) else it }

    /** 是不是 [SINCE] 之后才添加的。查不到添加时间按是。 */
    private fun late(c: Context, subject: String): Boolean {
        val since = prefs(c).getLong(SINCE, 0L); if (since == 0L || !Principals.remote(subject)) return false
        return try { val id = subject.substringAfter(':')
            (if (subject.startsWith("device:")) app.fds.relay.link.Devices.controllers(c).firstOrNull { it.id == id }?.created
            else app.fds.relay.ExternalPairing.current.connections().firstOrNull { it.id == id }?.createdAt)?.let { it >= since } ?: true } catch (_: Exception) { true }
    }

    /** 新添加的插件：和新的外部 AI 一样，读取通知要由用户打开。 */
    @Synchronized fun startPlugin(c: Context, subject: String): Boolean { remove(c, subject); val r = record(c, subject) ?: return false; return put(c, subject, r, r.copy(readNotifications = false)) }

    private fun begin(c: Context, subject: String): CageRecord? {
        val raw = prefs(c).getString(START, null) ?: return CageRecord()
        return try { ((Json.parseToJsonElement(raw) as JsonObject)[kind(subject)] as? JsonObject)?.let { Cage.decode(it) } } catch (_: Exception) { null }
    }

    /** FDS 启动时调用，要在任何任务入口之前。全部内容一次提交：中途退出就等于没做，下次重来。 */
    @Synchronized fun switchOver(c: Context) {
        val p = prefs(c); if (!switched(c) && !convertAll(c, p)) return
        // 换算结果已经存好，才删旧值；没存好就留着下次重来
        val black = !p.getBoolean(OLD_BLACK, false); val gone = OLD_KEYS.filter(p::contains) + listOf("app_black").filter { black && p.contains(it) }
        if (gone.isNotEmpty() || !p.contains(SINCE)) p.edit().apply { gone.forEach(::remove); if (!p.contains(SINCE)) putLong(SINCE, System.currentTimeMillis()) }.commit()
    }

    private fun convertAll(c: Context, p: android.content.SharedPreferences): Boolean {
        val root = all(c); val old = oldSwitches(c)
        // 新安装的手机从没有过旧开关，不把「没设置过」当成用户关掉的
        val fresh = root?.isEmpty() == true && p.all.keys.none { it.startsWith("allow_") || it == "files_mode" } && try { c.packageManager.getPackageInfo(c.packageName, 0).let { it.firstInstallTime == it.lastUpdateTime } } catch (_: Exception) { false }
        val had = p.getString(START, null)
        // 当初定下的起点读不出来：不换算，所有智能体保持停用
        if (had != null && (begin(c, "local:") == null || begin(c, "ext:") == null)) return false
        fun conv(r: CageRecord, subject: String) = if (fresh) r else converted(c, r, subject, old)!!
        val begin = had ?: JsonObject(mapOf("local" to conv(CageRecord(), "local:"), "remote" to conv(CageRecord(), "ext:")).mapValues { Cage.encode(it.value) }).toString()
        val e = p.edit().putString(START, begin).putBoolean(SWITCHED, true)
        // 整份损坏时不动：继续全部停用，由用户重置。单条损坏的同样原样留下
        if (root != null) {
            val now = HashMap<String, kotlinx.serialization.json.JsonElement>(root)
            for ((s, v) in root) {
                val r = (v as? JsonObject)?.let { Cage.decode(it) } ?: continue
                now[s] = Cage.encode(conv(r, s))
            }
            e.putString(KEY, JsonObject(now).toString())
        }
        val black = OldSwitches.common(old); val have = commonBans(c)
        if (black.isNotEmpty()) { if (have != null && (have + black).size <= MAX_BANS) e.putString(COMMON, Cage.encode(CageRecord(bans = have + black)).toString()) else e.putBoolean(OLD_BLACK, true) }
        if (!fresh) e.putBoolean(REPORT, true)
        return e.commit()
    }

    /** 现有的全部智能体，给页面列出来用。 */
    fun everyone(c: Context, p: android.content.SharedPreferences): List<Principals.Principal> =
        (try { Characters.ids(p).map { Principals.Principal(Principals.localId(it), Characters.nameOf(c, it), false) } } catch (_: Exception) { emptyList() }) +
        (try { app.fds.plugin.Plugins.all(c).map { Principals.Principal(it.subject, it.manifest.title, false) } } catch (_: Exception) { emptyList() }) +
        (try { app.fds.relay.ExternalPairing.current.connections().map { Principals.Principal(Principals.externalId(it.id), it.name.ifBlank { "外部智能体" } + " #" + it.id.take(4), true) } } catch (_: Exception) { emptyList() }) +
        (try { app.fds.relay.link.Devices.controllers(c).map { Principals.Principal(Principals.deviceId(it.id), it.name, true) } } catch (_: Exception) { emptyList() })

    /** 换算结果页还没看过。 */
    fun reportPending(c: Context) = prefs(c).getBoolean(REPORT, false)
    fun reportSeen(c: Context) = prefs(c).edit().remove(REPORT).apply()

    /** 这个智能体能不能用某项功能。不知道是谁在用时按不能。 */
    fun has(c: Context, subject: String?, f: Feature): Boolean = subject != null && try { enforcementRecord(c, subject)?.let { f !in it.off } == true } catch (_: Exception) { false }

    /** 手机文件的范围：null = 不限定，空 = 都不能用。插件不超出启动它的智能体，外部 AI 不超出它可能在代办的智能体。 */
    fun inside(c: Context, subject: String): Set<String>? = try {
        val others = listOfNotNull(app.fds.plugin.PluginLanes.starter(subject)) + if (subject.startsWith("ext:")) OnBehalf.askers(c, subject) else emptySet()
        (others + subject).map { s -> val r = enforcementRecord(c, s); if (r == null) emptySet() else r.inside }.reduce { a, b -> PhoneScope.both(a, b) }
    } catch (_: Exception) { emptySet() }

    /** 委托给手机里当前的角色去做时，那个角色有没有 asker 没有的能力。 */
    fun lends(c: Context, asker: String): Boolean = try {
        val a = enforcementRecord(c, asker)!!; val b = enforcementRecord(c, Principals.localId(Characters.activeId(prefs(c))))!!
        (a.off - b.off).isNotEmpty() || PhoneScope.widens(a.inside, b.inside) || ABILITIES.any { a.modes[it] == ToolEffects.Rule.DENY && b.modes[it] != ToolEffects.Rule.DENY }
    } catch (_: Exception) { true }

    /**
     * 执行时用的记录。还没在新权限页保存过级别的，按旧权限换算出的级别、名单和禁令执行，和页面显示的完全一致；
     * 旧规则不再参与判断。换算不出来（旧的拒绝列表里有认不出的项）就返回空，按拒绝处理。
     */
    @Synchronized fun enforcementRecord(c: Context, subject: String): CageRecord? {
        val own = draft(c, subject)?.takeIf { it.valid } ?: return null
        val all = commonBans(c) ?: return null
        return if (all.isEmpty()) own else own.copy(bans = own.bans + all).takeIf { it.valid }
    }

    // ---- 全局禁令（ban 域）：不看是哪个智能体、什么级别，一律不能读取、修改、打开 ----

    private const val COMMON = "cage_ban_all_v1"
    private val commonChanges = java.util.concurrent.atomic.AtomicLong()

    /** 没设置过是空的；记录损坏返回 null，这时所有智能体都停用，不能当成没有禁令。 */
    @Synchronized fun commonBans(c: Context): Set<Ban>? {
        val raw = prefs(c).getString(COMMON, null) ?: return emptySet()
        return try { (Json.parseToJsonElement(raw) as? JsonObject)?.let { Cage.decode(it) }?.takeIf { it.valid }?.bans } catch (_: Exception) { null }
    }

    private fun putCommon(c: Context, bans: Set<Ban>): Boolean {
        if (bans.size > MAX_BANS || !prefs(c).edit().putString(COMMON, Cage.encode(CageRecord(bans = bans)).toString()).commit()) return false
        commonChanged(c)
        return true
    }

    /** 正在跑的任务和外部连接手里的判断全部作废。 */
    private fun commonChanged(c: Context) {
        commonChanges.incrementAndGet()
        ((Characters.ids(prefs(c)) + app.fds.plugin.Plugins.roles(c)).map { Principals.localId(it) } + try { app.fds.relay.ExternalPairing.current.connections().map { Principals.externalId(it.id) } } catch (_: Exception) { emptyList() })
            .forEach { Principals.invalidate(it) }
    }

    // ---- 默认禁令：公开说过不接受 AI 操作的应用，见 Declined ----

    /** 只记用户解除过的包名，名单更新后新加的应用照样默认禁止。 */
    private const val LIFTED = "cage_declined_lifted_v1"
    private fun lifted(c: Context): Set<String> = try { prefs(c).getStringSet(LIFTED, null).orEmpty().toSet() } catch (_: ClassCastException) { emptySet() }
    private fun putLifted(c: Context, v: Set<String>): Boolean = prefs(c).edit().putStringSet(LIFTED, v).commit().also { if (it) commonChanged(c) }

    /** 现在默认不操作的应用。 */
    fun declined(c: Context): Set<String> = lifted(c).let { off -> if (off.isEmpty()) Declined.apps.keys else Declined.apps.keys - off }

    /** 手机上装了的：包名 to 是否仍禁止。 */
    fun declinedHere(c: Context): List<Pair<String, Boolean>> = lifted(c).let { off -> launcherApps(c).map { it.first }.filter { it in Declined.apps }.map { it to (it !in off) } }

    /** 正在生效的全局禁令数，含默认的；记录损坏返回 null。 */
    fun commonCount(c: Context): Int? = commonBans(c)?.let { b -> b.size + declinedHere(c).count { it.second } }

    /** 只给本机设置页用：解除要验证本人。 */
    fun liftDeclined(c: Context, pkg: String, done: (String) -> Unit) =
        SensitiveConfirm.request(SensitivePolicy.REQUIRED, c, "解除默认禁令", "「" + CageRuntime.appName(c, pkg) + "」的开发者已公开表示不接受 AI 操作。解除后，各智能体按自身级别使用，您的账号可能因此受到限制。",
            { synchronized(this) { if (pkg in Declined.apps && putLifted(c, lifted(c) + pkg)) "已解除" else "未保存，请重新打开本页后重试。" } }, done)

    /** 恢复只会更严，立即生效。 */
    @Synchronized fun restoreDeclined(c: Context, pkg: String): Boolean = putLifted(c, lifted(c) - pkg)

    /** 只给本机设置页用：加禁令只会更严，立即生效。 */
    @Synchronized fun addCommonBans(c: Context, add: Set<Ban>): Boolean {
        val old = commonBans(c) ?: return false
        return add.isNotEmpty() && add.all { it.valid } && putCommon(c, old + add)
    }

    /** 只给本机设置页用：解除一条要验证本人。 */
    fun removeCommonBan(c: Context, ban: Ban, done: (String) -> Unit) =
        SensitiveConfirm.request(SensitivePolicy.REQUIRED, c, "解除全局禁令", "解除后，各智能体按自身级别和禁令使用：" + banName(c, ban) + "\n付款、密码、FDS 自身设置仍然不可用。",
            { synchronized(this) { val old = commonBans(c); if (old != null && putCommon(c, old - ban)) "已解除" else "未保存，请重新打开本页后重试。" } }, done)

    /** 记录损坏时让用户重新开始。原来的内容已经读不出来，同样要验证本人。 */
    fun resetCommonBans(c: Context, done: (String) -> Unit) =
        SensitiveConfirm.request(SensitivePolicy.REQUIRED, c, "清空全局禁令", "原有记录已无法读取。清空后请重新添加。", { if (putCommon(c, emptySet())) "已清空" else "未保存，请重试。" }, done)

    fun legacy(c: Context, subject: String): Level = Cage.legacy(Principals.get(c, subject).effective().name)
    fun effective(c: Context, subject: String): Level =
        if (!known(c, subject)) Level.CHAT
        else record(c, subject)?.let { Cage.effective(it, legacy(c, subject), clock(c), deviceOwner(c)) } ?: Level.CHAT

    fun snapshot(c: Context, subject: String, targetDenied: Boolean = false, uploadApproved: Boolean = false,
                 provider: String? = null): CageNetworkPolicy.Snapshot = try {
        Cage.snapshot(subject, known(c, subject), record(c, subject), legacy(c, subject), clock(c), deviceOwner(c),
            true, true, targetDenied, uploadApproved, provider)
    } catch (_: Exception) { Cage.closed(subject) }

    /** 用户每保存一次就加一。外部连接执行期间对不上，说明权限已被改动，结果不再交付。 */
    private val generations = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun generation(subject: String): Long = (generations[subject] ?: 0L) + commonChanges.get()
    private fun changed(subject: String) { generations.merge(subject, 1L, Long::plus); Principals.invalidate(subject) }

    /**
     * 还没在新权限页选过级别时，按旧权限换算出的记录：显示、执行和权限页的起点都用它。
     * 允许列表 → 名单；拒绝列表和完全委托里的例外 → 禁令（比原来的「仍要确认」更严，由用户自己放宽）。
     */
    fun draft(c: Context, subject: String): CageRecord? {
        val r = record(c, subject) ?: return null
        if (r.level != null) return r
        val p = Principals.get(c, subject)
        val lists = Lists(p.apps.mapNotNull { CageTarget.normal(Kind.APP, it) }.toSet(), p.folders.mapNotNull { CageTarget.normal(Kind.FOLDER, it) }.toSet(),
            p.repos.mapNotNull { CageTarget.normal(Kind.REPO, it) }.toSet())
        val deny = p.level == Principals.Level.DELEGATE || p.mode == Principals.Mode.DENY
        if (deny && (p.apps.any { CageTarget.normal(Kind.APP, it) == null } ||
            p.folders.any { CageTarget.normal(Kind.FOLDER, it) == null } ||
            p.repos.any { CageTarget.normal(Kind.REPO, it) == null })) return null
        val level = Cage.legacy(p.effective().name)
        return r.copy(level = level, fallback = if (level > Level.Z) Level.Z else Level.CHAT, lists = r.lists + if (deny) Lists() else lists,
            bans = r.bans + if (deny) Kind.values().flatMap { k -> lists.of(k).map { Ban(Ban.ALL, k, it) } } else emptyList())
    }

    /** 外部智能体一次性申请、用户在本机弹窗点过允许之后调用。只加临时范围，不动级别和禁令。返回实际生效的范围。 */
    fun canRequest(c: Context, subject: String, add: Lists): Boolean {
        val r = enforcementRecord(c, subject) ?: return false
        val s = snapshot(c, subject)
        return !s.blocked && s.effectiveLevel != Level.CHAT && CageGate.acceptsTemp(r, add) && add.apps.none { it in declined(c) }
    }

    @Synchronized fun grantTemp(c: Context, subject: String, add: Lists, minutes: Int, expectedGeneration: Long): Boolean {
        if (generation(subject) != expectedGeneration || !canRequest(c, subject, add)) return false
        val old = record(c, subject) ?: return false
        if (!known(c, subject) || add.empty || !add.valid) return false
        val now = clock(c); if (now.boot < 0) return false
        val live = old.temp?.takeIf { it.live(now) }
        val end = now.elapsed + minutes.coerceIn(10, 720) * 60_000L
        // 已有范围不借新申请延长：各自按较早的时间失效
        val next = if (live == null) Temp(now.boot, end, add) else Temp(now.boot, minOf(end, live.deadline), live.lists + add)
        return put(c, subject, old, old.copy(temp = next))
    }

    @Synchronized private fun put(c: Context, subject: String, expected: CageRecord?, r: CageRecord): Boolean {
        if (!r.valid || r.bans.size > MAX_BANS || record(c, subject) != expected) return false
        // 整份损坏时只保留这一条，其余主体回到默认前先被用户看见：不静默丢弃
        val root = all(c) ?: return false
        return prefs(c).edit().putString(KEY, JsonObject(root + (subject to Cage.encode(r))).toString()).commit()
    }

    @Synchronized fun remove(c: Context, subject: String) {
        changed(subject)
        val root = all(c) ?: return
        if (subject in root) prefs(c).edit().putString(KEY, JsonObject(root - subject).toString()).apply()
    }

    /**
     * 记录损坏，或旧禁令里有认不出的条目时，让用户能重新开始：降为仅对话（只会更严，不需要确认），之后再选级别。
     * 整份存储损坏时对所有智能体一起做，不留下没有禁令的旧权限。返回被清掉、需要重新添加的旧条目。
     */
    @Synchronized fun reset(c: Context, subject: String): List<String> {
        val root = all(c)
        val whole = root == null
        val subjects = if (!whole) listOf(subject) else ((Characters.ids(prefs(c)) + app.fds.plugin.Plugins.roles(c)).map { Principals.localId(it) } +
            app.fds.relay.ExternalPairing.current.connections().map { Principals.externalId(it.id) } + app.fds.relay.link.Devices.controllers(c).map { Principals.deviceId(it.id) } + subject).distinct()
        val lost = subjects.flatMap { Principals.get(c, it).let { p -> p.apps + p.folders + p.repos } }.distinct()
        subjects.forEach { Principals.put(c, it, Principals.Policy(level = Principals.Level.CHAT)) }
        val fresh = subjects.associateWith { Cage.encode(CageRecord(level = Level.CHAT, fallback = Level.CHAT)) }
        prefs(c).edit().putString(KEY, JsonObject((root ?: JsonObject(emptyMap())) + fresh).toString()).commit()
        subjects.forEach { changed(it) }
        return lost
    }

    /** 只给本机设置页用：加禁令只会更严，不用确认，立即生效；正在跑的任务会作废。级别、名单和时限都不动。 */
    @Synchronized fun addBans(c: Context, subject: String, add: Set<Ban>): Boolean {
        if (add.isEmpty() || !known(c, subject)) return false
        val old = record(c, subject) ?: return false
        return put(c, subject, old, old.copy(bans = old.bans + add)).also { if (it) changed(subject) }
    }

    /**
     * 只给本机设置页用，不注册成工具。收紧立即保存；放宽经敏感确认（期间 AI 不能点击），
     * T / DPM / E3 / E4 要求身份验证。durationMs 从确认那一刻起算；空 = 长期。
     */
    fun saveFromUser(c: Context, subject: String, title: String, draft: CageRecord, durationMs: Long?, keepDeadline: Boolean, done: (String) -> Unit) {
        val stored = record(c, subject) ?: return done("权限记录无法读取，未保存。")
        val old = this.draft(c, subject) ?: return done("权限记录无法读取，未保存。")
        val policy = Principals.get(c, subject)
        if (draft.temp != null && draft.temp != stored.temp)
            return done("临时范围已变化，请重新打开权限页。")
        val lowered = (draft.level ?: Level.CHAT) < effective(c, subject)
        fun build(): CageRecord {
            // 用户调低级别，说明不想再放这么宽：一次性给过的临时范围一起收回
            val d = if (lowered) draft.copy(temp = null) else draft
            if (keepDeadline) return d
            val t = clock(c)
            return if (durationMs == null || d.level == null || d.level == Level.CHAT) d.copy(boot = -1, deadline = null)
            else d.copy(boot = t.boot, deadline = t.elapsed + durationMs)
        }
        fun apply(): String = when {
            !known(c, subject) -> "该智能体已不存在，未保存。"
            Principals.get(c, subject) != policy -> "权限已在别处更改，未保存。请重新打开。"
            put(c, subject, stored, build()) -> {
                // 新级别从此为准；旧规则只留「是不是仅对话」这一项，不再参与放行
                Principals.put(c, subject, Principals.Policy(level = if (build().level == Level.CHAT) Principals.Level.CHAT else Principals.Level.ASK))
                changed(subject)
                "已保存"
            }
            else -> "设置无效或已在别处更改，未保存。请重新打开。"
        }
        val next = build()
        if (next.level == null) return done("请先选择信任级别。")
        if (!next.valid) return done("设置无效：回落级别必须低于所选级别，名单和禁令需填写完整。")
        if (!Cage.widens(old, next, legacy(c, subject), clock(c), deviceOwner(c))) return done(apply())
        SensitiveConfirm.request(if (Cage.needsIdentity(old, next)) SensitivePolicy.REQUIRED else SensitivePolicy.OPTIONAL, c,
            "放宽「$title」的权限", describe(old, next), { apply() }, done)
    }

    /**
     * 智能体的长期申请，用户在弹窗里点了「允许」且没有勾「仅授权本次任务」之后调用。仍要经过敏感确认，T 级需要身份验证。
     * later：正在跑的任务属于这个主体，立刻改级别会让任务作废，所以确认后先交回一个动作，由任务结束时执行。
     * claim：确认那一刻申请还有没有效（任务或连接还在、没有等超时）；一次申请只能用一次。
     */
    fun saveFromRequest(c: Context, subject: String, title: String, ask: app.fds.core.cage.AccessAsk, expectedGeneration: Long,
                        later: ((() -> String) -> Unit)?, claim: () -> Boolean, done: (Boolean, String) -> Unit) {
        val stored = record(c, subject); val old = draft(c, subject)
        if (stored == null || old == null || generation(subject) != expectedGeneration) return done(false, "权限刚被改动，未保存。")
        val policy = Principals.get(c, subject)
        val now = effective(c, subject)
        val plan = ask.next(old, now, limited = stored.level == null || stored.deadline != null)
        val raised = ask.raises(now)
        val until = if (stored.level == null && now > Level.Z && policy.level == Principals.Level.TRUSTED) clock(c).elapsed + (policy.until - System.currentTimeMillis()) else null
        fun build(): CageRecord = ask.timed(plan, raised, clock(c), until)
        // 核对和写入在同一把锁里，中间插不进别的改动
        fun apply(next: CageRecord): String? = synchronized(this) { when {
            Cage.expired(next, clock(c)) -> "原限时权限已到期，未保存。如有需要，请重新申请。"
            !known(c, subject) -> "该智能体已不存在，未保存。"
            Principals.get(c, subject) != policy || generation(subject) != expectedGeneration -> "权限已在别处更改，未保存。"
            put(c, subject, stored, next) -> {
                Principals.put(c, subject, Principals.Policy(level = Principals.Level.ASK))
                changed(subject)
                null
            }
            else -> "设置无效或已在别处更改，未保存。"
        } }
        if (!build().valid) return done(false, "申请的设置无效，未保存。")
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        SensitiveConfirm.request(if (Cage.needsIdentity(old, build())) SensitivePolicy.REQUIRED else SensitivePolicy.OPTIONAL, c,
            "放宽「$title」的权限", describe(old, build()) + revived(ask, old, now), {
                // 时限从确认这一刻起算
                val next = build()
                if (!claim()) "任务或连接已结束，未保存。"
                else if (later != null) { later { apply(next) ?: "「$title」的长期权限已生效：" + summary(c, subject) }; ok.set(true); "已确认" }
                else apply(next)?.also { ok.set(false) } ?: run { ok.set(true); "已保存" }
            }) { done(ok.get(), it) }
    }

    /** 设置页显示用：这个智能体现在用的服务商。执行时须以实际请求地址为准，不用这里的值。 */
    fun currentProvider(c: Context, subject: String): String? = try {
        if (app.fds.plugin.Plugins.isRole(subject.removePrefix("local:"))) null else if (Principals.remote(subject)) Cage.PAIRED else {
            val p = prefs(c)
            val id = Characters.providerOf(c, subject.removePrefix("local:")) ?: p.getString("provider", "deepseek")
            val provider = app.fds.core.ai.Providers.byId(id)
            java.net.URI(if (provider.id == "custom") p.getString("custom_url", "").orEmpty().trim() else provider.url).host?.let { Cage.provider(it) }
        }
    } catch (_: Exception) { null }

    fun providerLabel(key: String) = if (key == Cage.PAIRED) "该外部智能体及其服务商" else key

    private val SCOPE = mapOf(Ban.ALL to "任何操作", "B" to "操控屏幕", "C" to "打开应用、改设置、系统命令", "C1" to "打开应用、改设置", "C2" to "系统命令",
        "D" to "文件", "D2" to "手机文件", "E" to "联网", "E2" to "提交与上传", "F" to "开发", "P" to "通知与个人信息", "P2" to "联系人、日历、剪贴板")
    val banScopes = listOf(Ban.ALL, "B", "C", "C2", "D2", "E", "E2", "F", "P", "P2")
    fun scopeLabel(s: String) = SCOPE[s] ?: s
    /** 写给用户看的一条禁令，应用用名字。 */
    fun banName(c: Context, b: Ban) = if (b.kind == null) scopeLabel(b.scope) + "（全部）" else
        (if (b.kind == Kind.APP) CageRuntime.appName(c, b.value) else b.value) + if (b.scope == Ban.ALL) "" else "（" + scopeLabel(b.scope) + "）"
    fun banLabel(b: Ban) = scopeLabel(b.scope) + if (b.kind == null) "（全部）" else " · ${b.kind.label} ${b.value}"

    /** 列表里的一行状态。 */
    fun summary(c: Context, subject: String): String {
        val r = record(c, subject) ?: return "记录损坏，已停用"
        if (r.suspended) return "已暂停"
        val now = clock(c)
        val old = Principals.get(c, subject)
        return label(effective(c, subject)) + when {
            // 旧的限时信任换算成 G，到期时间照旧
            r.level == null -> if (old.effective() == Principals.Level.TRUSTED) " · 剩余 " + left(old.until - System.currentTimeMillis()) else ""
            Cage.expired(r, now) -> " · 已到期"
            r.deadline != null -> " · 剩余 " + left(r.deadline - now.elapsed)
            else -> ""
        } + if (effective(c, subject) != Level.CHAT && Ability.changes(r).isNotEmpty()) " · 已调整" else ""
    }
    fun left(ms: Long): String = (ms / 60000).coerceAtLeast(0).let { if (it >= 60) "${it / 60} 小时 ${it % 60} 分" else "$it 分钟" }

    fun label(l: Level) = when (l) {
        Level.CHAT -> "C · 仅对话"; Level.Z -> "Z · 谨慎"; Level.G -> "G · 日常"; Level.T -> "T · 信任"; Level.DPM -> "DPM · 专用设备"
    }

    fun abilityLabel(c: app.fds.core.cage.Cls) = when (c) {
        app.fds.core.cage.Cls.B -> "操作应用"; app.fds.core.cage.Cls.D2 -> "手机文件"; app.fds.core.cage.Cls.E2 -> "发送与上传"; app.fds.core.cage.Cls.P2 -> "个人信息"
        app.fds.core.cage.Cls.C2 -> "系统命令"; app.fds.core.cage.Cls.F -> "代码仓库"; else -> CageGate.label(c) }
    fun modeLabel(m: ToolEffects.Rule) = when (m) { ToolEffects.Rule.DIRECT -> "直接执行"; ToolEffects.Rule.LISTED -> "名单内直接执行"; ToolEffects.Rule.DENY -> "禁止"; else -> "每次询问" }

    /** 级别代号：Chat、Zero、General、Trust、Device Policy Manager 的首字母。 */
    fun code(l: Level) = if (l == Level.CHAT) "C" else l.name

    /** 升到 G 时，以前留在名单上的对象会一起生效，要让用户看到。 */
    private fun revived(ask: app.fds.core.cage.AccessAsk, old: CageRecord, now: Level): String =
        if (ask.level != Level.G || !ask.raises(now) || old.lists.empty) "" else "\n以前名单中的也会重新生效：" +
            Kind.values().flatMap { k -> old.lists.of(k).sorted() }.let { it.take(20).joinToString("、") + if (it.size > 20) " 等 ${it.size} 项" else "" }

    private fun describe(a: CageRecord, b: CageRecord): String = buildList {
        if (a.level != b.level || a.deadline != b.deadline) add("级别：" + (b.level?.let { label(it) } ?: "沿用原权限") +
            (if (b.deadline == null) "，长期" else "，限时，到期降为 " + label(b.fallback)))
        else if (a.fallback != b.fallback) add("到期降为：" + label(b.fallback))
        for (k in Kind.values()) (b.lists.of(k) - a.lists.of(k)).takeIf { it.isNotEmpty() }?.let { add("${k.label}名单增加：" + it.joinToString("、")) }
        (a.bans - b.bans).forEach { add("解除禁令：" + banLabel(it)) }
        for (c in ABILITIES) { val m = b.modes[c] ?: continue; if (a.modes[c] != m && m != ToolEffects.Rule.DENY) add("「${abilityLabel(c)}」改为" + modeLabel(m)) }
        (a.modes.keys - b.modes.keys).forEach { add("「${abilityLabel(it)}」恢复为级别默认") }
        if ((a.off - b.off).isNotEmpty()) add("重新开启：" + (a.off - b.off).joinToString("、") { it.label })
        if (PhoneScope.widens(a.inside, b.inside)) add("手机文件范围：" + (b.inside?.sorted()?.joinToString("、") ?: "所有文件夹"))
        if (b.network && !a.network) add("允许联网")
        if (b.readNotifications && !a.readNotifications) add("允许读取通知")
        if (a.suspended && !b.suspended) add("恢复使用")
        if (b.e3 && !a.e3) add("特别授予：发送通知，并可将通知内容发给其他人或其他服务")
        (b.e3Providers - a.e3Providers).forEach { add("特别授予：将通知内容交给云端服务商「${providerLabel(it)}」") }
        (b.e4 - a.e4).forEach { add("特别授予：以 AI 自有账号使用「${it.first}」（${it.second}）") }
        add("付款、密码、FDS 自身设置仍然不可用。")
    }.joinToString("\n")
}
