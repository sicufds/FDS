package app.fds.relay.pair

/**
 * JVM test source only. Capture the very action passed to SensitiveConfirm, never
 * install a global override or ship an alternate approval path in the application.
 * A rename or signature change must fail this test rather than silently simulate success.
 */
@Suppress("UNCHECKED_CAST")
internal fun PairingBridge.captureConfirmationForTest(id: String): Pair<String, () -> String>? {
    val prepare = PairingBridge::class.java.getDeclaredMethod("prepareApproval", String::class.java)
    prepare.isAccessible = true
    return prepare.invoke(this, id) as Pair<String, () -> String>?
}
