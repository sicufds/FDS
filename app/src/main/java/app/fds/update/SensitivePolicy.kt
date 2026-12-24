package app.fds.update

/** 敏感确认分级（GPT 设计）。用户「敏感确认用身份验证」开关只管 OPTIONAL。没设锁屏的手机各级都降为风险提示后确认。 */
enum class SensitivePolicy { OPTIONAL, REQUIRED, STRONG_ONLY }

internal enum class ConfirmMode { NO_LOCK, MANUAL, SYSTEM, STRONG, UNAVAILABLE }

internal fun SensitivePolicy.resolve(secure: Boolean?, enabled: Boolean): ConfirmMode = when {
    secure == null -> ConfirmMode.UNAVAILABLE
    !secure -> ConfirmMode.NO_LOCK
    this == SensitivePolicy.STRONG_ONLY -> ConfirmMode.STRONG
    this == SensitivePolicy.OPTIONAL && !enabled -> ConfirmMode.MANUAL
    else -> ConfirmMode.SYSTEM
}
