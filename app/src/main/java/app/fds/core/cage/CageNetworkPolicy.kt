package app.fds.core.cage

/** Additional veto only. Core supplies a fresh trusted snapshot, never tool arguments. */
internal object CageNetworkPolicy {
    enum class Level { CHAT, Z, G, T, DPM }
    enum class Effect { READ_NOTIFICATION, NETWORK, UPLOAD, SEND_NOTIFICATION, FORWARD_NOTIFICATION, FORWARD_TO_PROVIDER, USE_ACCOUNT }
    enum class Decision { DENY, LOCAL_E3_REQUIRED, LOCAL_E3_CLOUD_REQUIRED, LOCAL_E4_REQUIRED, PASS_TO_CORE }
    data class Account(val subject: String, val service: String, val account: String)
    data class Snapshot(
        val subject: String,
        val effectiveLevel: Level,
        val network: Boolean,
        val readNotifications: Boolean,
        val blocked: Boolean,
        val uploadApproved: Boolean = false,
        val e3Subject: String? = null,
        /** E3 云端档：用户已特授本主体把通知内容交给这一步实际使用的服务商。换服务商须重新取快照。 */
        val providerApproved: Boolean = false,
        val e4: Set<Account> = emptySet(),
        val providerKey: String? = null
    )

    fun blocksWebRequest(ids: Collection<String>, network: Boolean) = !network && "web" in ids

    fun check(s: Snapshot, effects: Set<Effect>, account: Account? = null): Decision {
        if (s.blocked || s.subject.isBlank() || s.effectiveLevel == Level.CHAT || effects.isEmpty())
            return Decision.DENY
        val forward = Effect.FORWARD_NOTIFICATION in effects
        val toProvider = Effect.FORWARD_TO_PROVIDER in effects
        val send = forward || Effect.SEND_NOTIFICATION in effects
        if (!s.network && effects.any { it != Effect.READ_NOTIFICATION }) return Decision.DENY
        if (!s.readNotifications && (forward || toProvider || Effect.READ_NOTIFICATION in effects)) return Decision.DENY
        if (Effect.UPLOAD in effects && !s.uploadApproved) return Decision.DENY
        if (send && s.effectiveLevel != Level.T && s.effectiveLevel != Level.DPM) return Decision.DENY
        if (Effect.USE_ACCOUNT in effects) {
            if (account == null || account.subject != s.subject || account.service.isBlank() ||
                account.account.isBlank()) return Decision.DENY
        } else if (account != null) return Decision.DENY
        if (send && s.effectiveLevel == Level.T && s.e3Subject != s.subject)
            return Decision.LOCAL_E3_REQUIRED
        // 交给云端服务商与发给其他人互不代替；专用设备期间免特授
        if (toProvider && s.effectiveLevel != Level.DPM && !s.providerApproved)
            return Decision.LOCAL_E3_CLOUD_REQUIRED
        if (account != null && account !in s.e4) return Decision.LOCAL_E4_REQUIRED
        return Decision.PASS_TO_CORE
    }
}
