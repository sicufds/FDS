package app.fds

import app.fds.core.plan.PlanRunner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.*
import org.junit.Test

class AppInstanceIdentityTest {
    private val wx = "com.tencent.mm"
    private val a = AppLaunch.InstanceKey(wx, 41)
    private val b = AppLaunch.InstanceKey(wx, 52)

    @Test fun onlySystemCloneTypeIsAClone() {
        assertTrue(AppLaunch.isCloneProfile("android.os.usertype.profile.CLONE"))
        assertFalse(AppLaunch.isCloneProfile("android.os.usertype.profile.MANAGED"))
        assertFalse(AppLaunch.isCloneProfile("android.os.usertype.profile.PRIVATE"))
        assertFalse(AppLaunch.isCloneProfile(null))
    }

    @Test fun legacyExplicitSystemBadgeSupportsAndroid11Through14() {
        val p = AppInstanceEvidence
        for (sdk in 30..34) {
            assertEquals(AppInstanceEvidence.ProfileSource.LEGACY_SYSTEM_BADGE, p.fromProfile(sdk, null,
                "${p.PROBE_A}（应用分身）", "${p.PROBE_B}（应用分身）"))
            assertEquals(AppInstanceEvidence.ProfileSource.LEGACY_SYSTEM_BADGE, p.fromProfile(sdk, null,
                "App twin ${p.PROBE_A}", "App twin ${p.PROBE_B}"))
        }
    }

    @Test fun ambiguousOrWorkBadgesNeverBecomeCloneProfiles() {
        val p = AppInstanceEvidence
        for (badge in listOf("2", "Work", "工作资料", "Private", "隐私空间", "clone work", "99+", "not clone")) {
            assertNull(p.fromProfile(34, null, "${p.PROBE_A} ($badge)", "${p.PROBE_B} ($badge)"))
        }
        assertNull(p.fromProfile(34, null, p.PROBE_A, p.PROBE_B))
        assertNull(p.fromProfile(34, null, "${p.PROBE_A} 分身", "${p.PROBE_B} Work"))
        assertNull(p.fromProfile(34, null, "${p.PROBE_A} 分身", "${p.PROBE_B} 双开"))
    }

    @Test fun modernTypesCannotBeOverriddenByLegacyBadge() {
        val p = AppInstanceEvidence
        val a = "${p.PROBE_A} 分身"
        val b = "${p.PROBE_B} 分身"
        for (type in listOf(null, "android.os.usertype.profile.MANAGED", "android.os.usertype.profile.PRIVATE", "vendor.unknown"))
            assertNull(p.fromProfile(35, type, a, b))
        assertEquals(AppInstanceEvidence.ProfileSource.SYSTEM_TYPE, p.fromProfile(35, "android.os.usertype.profile.CLONE", null, null))
    }

    @Test fun customizableLegacyBadgeCannotAuthorizeCrossProfileLaunch() {
        val p = AppInstanceEvidence
        val hint = p.fromProfile(34, null, "${p.PROBE_A} 分身", "${p.PROBE_B} 分身")
        assertEquals(AppInstanceEvidence.ProfileSource.LEGACY_SYSTEM_BADGE, hint)
        assertFalse(p.canDirectLaunch(hint))
        assertFalse(p.canDirectLaunch(null))
        assertTrue(p.canDirectLaunch(AppInstanceEvidence.ProfileSource.SYSTEM_TYPE))
    }

    @Test fun inventoryIdentityIsIndependentOfDisplayLabelAndOrder() {
        val main = AppLaunch.InstanceRecord(wx, "微信", 0L)
        val clone = AppLaunch.InstanceRecord(wx, "微信", a.serial, a, AppInstanceEvidence.ProfileSource.SYSTEM_TYPE.wire)
        assertEquals(wx, main.pkg)
        assertEquals(main.pkg, clone.pkg)
        assertFalse(main.twin)
        assertTrue(clone.twin)
        assertEquals(AppLaunch.mainId(wx), main.id)
        assertEquals(a.id, clone.id)
        assertNotEquals(main.id, clone.id)
        assertEquals(a.serial, clone.profileSerial ?: -1L)
        assertEquals("微信（分身）", clone.label)
        assertEquals(clone.id, clone.copy(base = "WeChat").id)
        assertEquals(a, AppLaunch.selectClone(listOf(clone, main).mapNotNull { it.cloneKey }, wx, clone.id))
        assertEquals(a, AppLaunch.selectClone(listOf(main, clone).mapNotNull { it.cloneKey }, wx, clone.id))
    }

    @Test fun unavailableCurrentSerialDoesNotInventCloneIdentity() {
        val item = AppLaunch.InstanceRecord(wx, "微信", null)
        assertFalse(item.twin)
        assertNull(item.profileSerial)
        assertNull(item.cloneKey)
        assertEquals("current_profile", item.evidence)
        assertEquals(AppLaunch.mainId(wx), item.id)
    }

    @Test fun multipleActivitiesAreNotMultipleInstances() {
        assertEquals(a, AppLaunch.selectClone(listOf(a, a), wx, null))
        assertNull(AppLaunch.selectClone(emptyList(), wx, null))
    }

    @Test fun instanceIdNeverDependsOnEnumerationOrder() {
        assertEquals(b, AppLaunch.selectClone(listOf(a, b), wx, b.id))
        assertEquals(b, AppLaunch.selectClone(listOf(b, a), wx, b.id))
        assertNull(AppLaunch.selectClone(listOf(a, b), wx, null))
    }

    @Test fun staleOrWrongPackageInstanceDoesNotFallBack() {
        assertNull(AppLaunch.selectClone(listOf(a), wx, b.id))
        assertNull(AppLaunch.selectClone(listOf(a), "com.tencent.mobileqq", a.id))
        assertNull(AppLaunch.selectClone(listOf(a), wx, AppLaunch.mainId(wx)))
    }

    private fun plan(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun str(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    private val original = """{"label":"微信","base_label":"微信","package":"com.tencent.mm","twin":false,"instance_id":"com.tencent.mm#main"}"""
    private val clone = """{"label":"微信（分身）","base_label":"微信","package":"com.tencent.mm","twin":true,"instance_id":"com.tencent.mm#clone:41"}"""

    @Test fun planSelectsCloneEvenIfOriginalIsFirst() {
        val calls = mutableListOf<String>()
        val r = PlanRunner({ tool, args ->
            calls.add(tool)
            when (tool) {
                "device.list_apps" -> """{"ok":true,"data":{"apps":[$original,$clone]}}"""
                "device.open_app" -> {
                    assertEquals("true", str(args, "twin"))
                    assertEquals(a.id, str(args, "instance_id"))
                    """{"ok":true,"data":{"launch_requested":true,"instance_requires_verification":true,"instance_verified":false}}"""
                }
                else -> error("Unverified instance must not be read, tapped, or retried: $tool")
            }
        }, sleep = {}).run(plan("""{"steps":[{"do":"open","app":"微信分身","optional":true},{"do":"tap","target":"通讯录"}]}"""))
        assertEquals("false", str(r, "ok"))
        assertEquals("denied", str(r, "kind"))
        assertEquals(listOf("device.list_apps","device.open_app"), calls)
    }

    @Test fun missingCloneNeverOpensOriginal() {
        val calls = mutableListOf<String>()
        val r = PlanRunner({ tool, _ ->
            calls.add(tool)
            if (tool == "device.list_apps") """{"ok":true,"data":{"apps":[$original]}}"""
            else error("do not launch original: $tool")
        }, sleep = {}).run(plan("""{"steps":[{"do":"open","app":"微信分身"}]}"""))
        assertEquals("false", str(r, "ok"))
        assertEquals(listOf("device.list_apps"), calls)
    }
}
