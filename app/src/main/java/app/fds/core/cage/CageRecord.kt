package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Account
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageNetworkPolicy.Snapshot
import kotlinx.serialization.json.*

/** 本次启动内的单调时间。boot 读不到时为 -1，所有限时级别按已到期处理。 */
internal data class CageClock(val boot: Int, val elapsed: Long)

/**
 * 一个主体（local:角色 / ext:完整配对编号）自己的 Cage 设置。只由用户在本机界面写入。
 * level 为空：还没有在新架构里选过级别，按旧权限换算（见 [Cage.legacy]）。
 */
internal data class CageRecord(
    val level: Level? = null,
    val boot: Int = -1,
    /** elapsedRealtime 截止点；空 = 长期。 */
    val deadline: Long? = null,
    val fallback: Level = Level.Z,
    val network: Boolean = true,
    val readNotifications: Boolean = true,
    val suspended: Boolean = false,
    /** E3 他人档：发送通知、把通知内容发给其他人或其他服务。只在有效级别为 T 时起作用，到期后休眠，不删除。 */
    val e3: Boolean = false,
    /** E3 云端档：允许把通知内容交给哪些服务商（接口域名，或外部智能体的 [Cage.PAIRED]）。只对列出的服务商有效。 */
    val e3Providers: Set<String> = emptySet(),
    /** E4：AI 自有账号（服务，账号）。主体由存放位置决定，不写在值里。 */
    val e4: Set<Pair<String, String>> = emptySet(),
    /** G 级不用询问的对象。 */
    val lists: Lists = Lists(),
    /** 用户禁令，任何级别都不能越过。 */
    val bans: Set<Ban> = emptySet(),
    /** 用户点过一次的临时范围。 */
    val temp: Temp? = null,
    /** 对这个智能体关掉的功能。空 = 都没关。 */
    val off: Set<Feature> = emptySet(),
    /** 只能用这些手机文件夹，以外一律禁止；null = 不限定，空 = 都不能用。按真实名字保存，首尾空格也算名字。 */
    val inside: Set<String>? = null,
    /** 单独改过处理方式的能力，只有 [ABILITIES] 里的六类；没写的按级别。 */
    val modes: Map<Cls, ToolEffects.Rule> = emptyMap()
) {
    /**
     * 有效级别为 level 时，这一类怎么处理。级别已经到期回落时，当初放宽的设置一起失效，收紧的照旧。
     */
    fun mode(level: Level, c: Cls): ToolEffects.Rule {
        val base = ToolEffects.rule(level, c); val own = modes[c] ?: return base
        return if (level == Level.CHAT || level != this.level && own < base) base else own
    }

    /** 换到 level 之后仍可保留的单独设置：只留比那个级别更严的。 */
    fun modesAt(level: Level): Map<Cls, ToolEffects.Rule> = if (level == this.level) modes else modes.filter { (c, m) -> m > ToolEffects.rule(level, c) }

    /** 不合规的设置不能保存，也不能读出来使用。 */
    val valid: Boolean get() = when {
        level == Level.CHAT && deadline != null -> false
        level != null && level != Level.CHAT && fallback >= level -> false
        fallback == Level.DPM -> false
        deadline != null && (boot < 0 || deadline <= 0 || level == null) -> false
        e3Providers.size > 20 || e3Providers.any { Cage.provider(it) != it } -> false
        inside != null && (inside.size > 200 || inside.any { !PhoneScope.valid(it) }) -> false
        modes.any { (c, m) -> c !in ABILITIES || m != ToolEffects.Rule.DIRECT && m != ToolEffects.Rule.ASK && m != ToolEffects.Rule.DENY } -> false
        !lists.valid || bans.size > 2 * MAX_BANS || bans.any { !it.valid } -> false
        temp != null && (temp.boot < 0 || temp.deadline <= 0 || !temp.lists.valid) -> false
        else -> e4.size <= 50 && e4.all { Cage.name(it.first) == it.first && Cage.name(it.second) == it.second }
    }
}

/** 可以单独设置「直接、询问、禁止」的六项能力：操作应用、手机文件、发送与上传、个人信息、系统命令、代码仓库。 */
internal val ABILITIES = listOf(Cls.B, Cls.D2, Cls.E2, Cls.P2, Cls.C2, Cls.F)

/** 每个智能体自己的禁令、全局禁令，各自最多这么多条；执行时两份合在一起。 */
internal const val MAX_BANS = 100

internal object Cage {
    private const val VERSION = 2
    /** 第 3 版多了关掉的功能和文件夹范围。只有用到时才写，没用到的记录和以前一样。 */
    private const val LIMITED = 3
    /** 第 4 版多了单独设置的能力。旧版读不懂就停用，不会当成没有设置。 */
    private const val MODES = 4

    /** 服务名、账号名：去空白，限长，不含控制字符；不合规返回 null。 */
    fun name(s: String): String? = s.trim().takeIf { it.length in 1..100 && it.none(Char::isISOControl) }

    /** 外部智能体：接收方就是配对的那一个，主体已唯一确定。 */
    const val PAIRED = "paired"

    /** 服务商标识：实际请求地址的域名，不用显示名称。不合规返回 null。 */
    fun provider(s: String): String? = s.trim().lowercase().trimEnd('.').takeIf {
        it == PAIRED || (it.length in 3..253 && it.contains('.') && it.matches(Regex("[a-z0-9.-]+"))) }

    /** 旧级别换算。完全委托不自动升为 T，由用户重新确认。 */
    fun legacy(old: String): Level = when (old) {
        "ASK" -> Level.Z
        "TRUSTED", "DELEGATE" -> Level.G
        else -> Level.CHAT
    }

    /**
     * 有效级别。顺序：旧权限为仅对话 → 仅对话；到期或跨重启 → 回落级别；DPM 而本机不是设备所有者 → 回落级别。
     * 迁移期间旧规则仍在执行，这里不会绕过它。
     */
    fun effective(r: CageRecord, legacy: Level, now: CageClock, deviceOwner: Boolean): Level {
        if (legacy == Level.CHAT) return Level.CHAT
        val chosen = r.level ?: return legacy
        return if (expired(r, now) || (chosen == Level.DPM && !deviceOwner)) r.fallback else chosen
    }

    fun expired(r: CageRecord, now: CageClock): Boolean =
        r.deadline != null && (now.boot < 0 || now.boot != r.boot || now.elapsed >= r.deadline)

    /** 主体不明或记录损坏时的快照：任何效果都被拒绝。 */
    fun closed(subject: String) = Snapshot(subject, Level.CHAT, network = false, readNotifications = false, blocked = true)

    /**
     * record 为 null = 记录损坏。globalNetwork / globalNotifications 为 false = 用户在旧开关里明确关闭过，对所有主体保留。
     * targetDenied：本次对象命中用户禁令。uploadApproved：这一步的 E2 已由 Core 判定通过。
     */
    fun snapshot(subject: String, known: Boolean, record: CageRecord?, legacy: Level, now: CageClock, deviceOwner: Boolean,
                 globalNetwork: Boolean, globalNotifications: Boolean, targetDenied: Boolean, uploadApproved: Boolean, provider: String? = null): Snapshot {
        if (subject.isBlank() || !known || record == null || !record.valid) return closed(subject)
        val level = effective(record, legacy, now, deviceOwner)
        return Snapshot(
            subject, level,
            network = record.network && globalNetwork,
            readNotifications = record.readNotifications && globalNotifications,
            blocked = record.suspended || targetDenied,
            uploadApproved = uploadApproved,
            e3Subject = subject.takeIf { record.e3 },
            providerKey = provider?.let { Cage.provider(it) },
            providerApproved = provider?.let { Cage.provider(it) }?.let { it in record.e3Providers } == true,
            e4 = record.e4.map { Account(subject, it.first, it.second) }.toSet()
        )
    }

    /** 新设置是否放宽了任何一项。放宽必须经本机敏感确认；收紧立即生效。 */
    fun widens(old: CageRecord, new: CageRecord, legacy: Level, now: CageClock, deviceOwner: Boolean): Boolean {
        val a = effective(old, legacy, now, deviceOwner); val b = effective(new, legacy, now, deviceOwner)
        // 选择了更高的级别，即使眼下因旧权限或缺少设备所有者而没有生效，也算放宽
        val chosenA = if (expired(old, now)) old.fallback else old.level ?: legacy
        val chosenB = new.level ?: legacy
        fun end(r: CageRecord) = r.deadline ?: Long.MAX_VALUE
        return b > a || chosenB > chosenA || (new.level != null && new.level == old.level && end(new) > end(old)) ||
            // 没有时限时回落级别不起作用；只有限时级别和专用设备会用到它
            ((new.deadline != null || new.level == Level.DPM) && new.fallback > old.fallback) || (new.network && !old.network) || (new.readNotifications && !old.readNotifications) ||
            (old.suspended && !new.suspended) || (old.bans - new.bans).isNotEmpty() || Kind.values().any { (new.lists.of(it) - old.lists.of(it)).isNotEmpty() } ||
            (new.e3 && !old.e3) || (new.e3Providers - old.e3Providers).isNotEmpty() || (new.e4 - old.e4).isNotEmpty() ||
            ABILITIES.any { new.mode(chosenB, it) < old.mode(chosenA, it) } || (old.off - new.off).isNotEmpty() || PhoneScope.widens(old.inside, new.inside)
    }

    /** 需要身份验证的放宽：T、DPM、E3、E4、解除禁令。 */
    fun needsIdentity(old: CageRecord, new: CageRecord): Boolean =
        ((new.level ?: Level.CHAT) >= Level.T && (new.level != old.level || new.deadline != old.deadline)) ||
            new.modes.any { (c, m) -> m == ToolEffects.Rule.DIRECT && old.modes[c] != m && ToolEffects.rule(new.level ?: Level.CHAT, c) != m } ||
            new.fallback >= Level.T && new.fallback != old.fallback || (old.bans - new.bans).isNotEmpty() || (new.e3 && !old.e3) || (new.e3Providers - old.e3Providers).isNotEmpty() || (new.e4 - old.e4).isNotEmpty()

    fun encode(r: CageRecord): JsonObject = buildJsonObject {
        val limited = r.off.isNotEmpty() || r.inside != null
        put("v", if (r.modes.isNotEmpty()) MODES else if (limited) LIMITED else VERSION)
        r.level?.let { put("level", it.name) }
        put("boot", r.boot)
        r.deadline?.let { put("deadline", it) }
        put("fallback", r.fallback.name)
        put("network", r.network); put("notif", r.readNotifications); put("suspended", r.suspended); put("e3", r.e3)
        put("e3p", buildJsonArray { r.e3Providers.sorted().forEach { add(it) } })
        put("e4", buildJsonArray { r.e4.sortedWith(compareBy({ it.first }, { it.second })).forEach { a -> add(buildJsonArray { add(a.first); add(a.second) }) } })
        put("lists", lists(r.lists))
        put("bans", buildJsonArray { r.bans.sortedWith(compareBy({ it.scope }, { it.kind?.name.orEmpty() }, { it.value })).forEach { b ->
            add(buildJsonArray { add(b.scope); add(b.kind?.name.orEmpty()); add(b.value) }) } })
        r.temp?.let { t -> put("temp", buildJsonObject { put("boot", t.boot); put("deadline", t.deadline); put("lists", lists(t.lists)) }) }
        if (r.modes.isNotEmpty()) put("modes", buildJsonObject { for (c in ABILITIES) r.modes[c]?.let { put(c.name, it.name) } })
        if (limited || r.modes.isNotEmpty()) {
            put("off", buildJsonArray { r.off.map { it.name }.sorted().forEach { add(it) } })
            r.inside?.let { l -> put("inside", buildJsonArray { l.sorted().forEach { add(it) } }) }
        }
    }

    private fun lists(l: Lists) = buildJsonObject { for (k in Kind.values()) put(k.name, buildJsonArray { l.of(k).sorted().forEach { add(it) } }) }
    private fun lists(o: JsonObject) = Kind.values().fold(Lists()) { l, k -> l.with(k, o.getValue(k.name).jsonArray.map { it.jsonPrimitive.content }.toSet()) }

    /** 严格读取：版本不明、缺字段、类型不符、设置不合规都返回 null，不猜默认值。 */
    fun decode(o: JsonObject): CageRecord? = try {
        fun p(k: String) = o.getValue(k).jsonPrimitive
        fun b(k: String) = p(k).also { require(!it.isString) }.boolean
        // 第 1 版没有名单、禁令和临时范围，其余字段相同
        val v = p("v").int
        require(v == 1 || v == VERSION || v == LIMITED || v == MODES)
        CageRecord(
            o["level"]?.jsonPrimitive?.content?.let { Level.valueOf(it) },
            p("boot").int, o["deadline"]?.jsonPrimitive?.long, Level.valueOf(p("fallback").content),
            b("network"), b("notif"), b("suspended"), b("e3"),
            o.getValue("e3p").jsonArray.map { it.jsonPrimitive.content }.toSet(),
            o.getValue("e4").jsonArray.map { it.jsonArray.let { a -> require(a.size == 2); a[0].jsonPrimitive.content to a[1].jsonPrimitive.content } }.toSet(),
            if (v == 1) Lists() else lists(o.getValue("lists").jsonObject),
            if (v == 1) emptySet() else o.getValue("bans").jsonArray.map { it.jsonArray.let { a -> require(a.size == 3)
                Ban(a[0].jsonPrimitive.content, a[1].jsonPrimitive.content.ifEmpty { null }?.let { k -> Kind.valueOf(k) }, a[2].jsonPrimitive.content) } }.toSet(),
            o["temp"]?.jsonObject?.let { t -> Temp(t.getValue("boot").jsonPrimitive.int, t.getValue("deadline").jsonPrimitive.long, lists(t.getValue("lists").jsonObject)) },
            if (v < LIMITED) emptySet() else o.getValue("off").jsonArray.map { Feature.valueOf(it.jsonPrimitive.content) }.toSet(),
            if (v < LIMITED) null else o["inside"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet(),
            if (v < MODES) emptyMap() else o.getValue("modes").jsonObject.entries.associate { Cls.valueOf(it.key) to ToolEffects.Rule.valueOf(it.value.jsonPrimitive.content) }
        ).takeIf { it.valid }
    } catch (_: Exception) { null }
}
