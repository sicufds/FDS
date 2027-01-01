package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Level

/**
 * 智能体的权限申请，见 docs/FDS-CAGE.md 第 13.12 节。纯逻辑：能不能申请、同意后记录变成什么。
 * 申请本身不产生任何权限，最后都由用户在本机决定。
 */
internal data class AccessAsk(
    /** 空 = 临时申请（只在本次任务内）。 */
    val level: Level?,
    /** 要用到的对象，必须写明，用户才知道同意了什么。 */
    val lists: Lists,
    /** 长期申请的时长；空 = 不限时。 */
    val hours: Int? = DEFAULT_HOURS
) {
    val longTerm: Boolean get() = level != null

    /** 不能申请时返回理由，不弹窗。record：生效中的记录（含旧禁令）。declined：默认不操作的应用。 */
    fun problem(record: CageRecord, current: Level, blocked: Boolean, declined: Set<String> = emptySet()): String? = when {
        blocked || record.suspended || !record.valid || current == Level.CHAT -> "该智能体已暂停、仅对话或权限不可用，不能申请。请用户在权限管理中调整。"
        level == Level.DPM -> "专用设备（DPM）只能由用户本人在设置中开启，不能申请。"
        level != null && level < Level.G -> "长期申请只能是 G 或 T。"
        hours != null && hours !in 1..MAX_HOURS -> "时长应为 1 到 $MAX_HOURS 小时，0 表示不限时。"
        lists.empty || !lists.valid -> "请写明要用到的应用、文件夹、仓库或网站。"
        !CageGate.acceptsTemp(record, lists) -> "这个范围与用户的禁令重叠，不能申请，也不要申请解除禁令。"
        lists.apps.any { it in declined } -> Declined.why(lists.apps.first { it in declined }, "trust.request")
        level != null && next(record, current, limited = false) == settled(record, current) -> "已有这些权限，直接使用即可。"
        else -> null
    }

    /**
     * 同意长期申请后的记录，时限另由保存时填写。old 必须已换算出级别。
     * limited：原来的级别是限时的，或还沿用旧权限。这时不把它当成到期后的级别，免得借申请把限时权限变成长期。
     */
    fun next(old: CageRecord, current: Level, limited: Boolean): CageRecord {
        val target = maxOf(level ?: return old, current)
        val base = settled(old, current)
        // T 级不看名单，不把一次申请里的对象悄悄留在名单上
        val lists = if (target == Level.G) base.lists + lists else base.lists
        if (target == current) return base.copy(lists = lists)
        val back = if (limited) minOf(old.fallback, Level.Z) else current
        return base.copy(level = target, modes = base.modesAt(target), lists = lists, boot = -1, deadline = null,
            fallback = if (back < target && back != Level.CHAT) back else Level.Z)
    }

    /** 记录里写的级别已经到期时，先换成现在真正生效的级别，再在它上面改；否则加一个名单就把到期的级别带了回来。 */
    private fun settled(old: CageRecord, current: Level): CageRecord = if (old.level == current) old else
        old.copy(level = current, modes = old.modesAt(current), boot = -1, deadline = null, fallback = if (current > Level.Z) Level.Z else Level.CHAT)

    /** 这次申请是不是升级。看现在生效的级别，不看记录里可能已经到期的级别。 */
    fun raises(current: Level): Boolean = level != null && level > current

    /**
     * 给保存的记录填上时限。until：还没迁移的限时信任的截止点，申请那一刻就定下，不在确认时重算；没有就是空。
     * 只加名单、不升级时沿用原来的截止点，等确认时已经过了也不会变成长期。
     */
    fun timed(plan: CageRecord, raised: Boolean, clock: CageClock, until: Long?): CageRecord = when {
        raised -> if (hours == null) plan else plan.copy(boot = clock.boot, deadline = clock.elapsed + hours * 3600_000L)
        until != null -> plan.copy(boot = clock.boot, deadline = until.coerceAtLeast(1))
        else -> plan
    }

    /** 「仅授权本次任务」：只放行写明的对象，不动级别。系统命令、个人信息、发送消息不在内。 */
    fun taskGrants(): Set<Grant> = buildSet {
        for (a in lists.apps) { add(Grant(Cls.B, Kind.APP, a)); add(Grant(Cls.C1, Kind.APP, a)) }
        for (f in lists.folders) add(Grant(Cls.D2, Kind.FOLDER, f))
        for (r in lists.repos) { add(Grant(Cls.F, Kind.REPO, r)); add(Grant(Cls.E2, Kind.REPO, r)) }
        for (s in lists.sites) add(Grant(Cls.E2, Kind.SITE, s))
    }

    companion object {
        const val DEFAULT_HOURS = 24
        const val MAX_HOURS = 168
    }
}
