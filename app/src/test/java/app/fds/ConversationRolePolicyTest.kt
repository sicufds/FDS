package app.fds

import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ChatBackend
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.kernel.grant.GrantStore
import app.fds.core.kernel.grant.Scope
import app.fds.core.kernel.grant.Subject
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.ToolRegistry
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolResult
import app.fds.tools.debug.EchoTool
import app.fds.tools.debug.NeedsApprovalTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class ConversationRolePolicyTest {
    @Test fun rolesDoNotInheritTheLegacySharedPolicy() {
        assertEquals(Principals.Level.ASK, Principals.defaultPolicy("local:lumi").level)
        assertEquals(Principals.Level.CHAT, Principals.defaultPolicy("local:developer").level)
        assertEquals(Principals.Level.CHAT, Principals.defaultPolicy("local:entertainment").level)
        assertEquals(Principals.Level.ASK, Principals.defaultPolicy(Principals.DEFAULT).level)
        val chat = Principals.defaultPolicy("local:entertainment")
        assertEquals(Principals.Level.CHAT, chat.effective())
    }

    @Test fun explicitAppExclusionCannotReachLaunchOrApproval() {
        var launches = 0
        val launch = object : app.fds.core.tool.Tool {
            override val descriptor = NeedsApprovalTool().descriptor.copy(
                id = "device.open_app",
                inputSchema = buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("package", buildJsonObject { put("type", "string") })
                        put("instance_id", buildJsonObject { put("type", "string") })
                        put("twin", buildJsonObject { put("type", "boolean") })
                    })
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("package")) })
                    put("additionalProperties", false)
                })
            override fun describeAction(arguments: JsonObject): String = "test launch"
            override fun execute(arguments: JsonObject): JsonObject {
                launches++
                return buildJsonObject { put("launched", true) }
            }
        }
        val registry = ToolRegistry().apply { register(launch) }
        val audit = InMemoryAuditSink()
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), audit)
        val blocked = "test.social"
        Workspaces.withAgent(Workspaces.MAIN) {
            for ((i, level) in listOf(Principals.Level.ASK, Principals.Level.TRUSTED, Principals.Level.DELEGATE).withIndex()) {
                val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
                    level = level, until = Long.MAX_VALUE, mode = Principals.Mode.DENY, apps = setOf(blocked))) { true }
                for (twin in listOf(false, true)) {
                    val call = ToolCall("blocked-${i}-${twin}", "device.open_app", buildJsonObject {
                        put("package", blocked)
                        put("twin", twin)
                        if (twin) put("instance_id", "$blocked#clone:synthetic")
                    })
                    val result = c.submit(call, pin)
                    assertTrue(result.toString(), result is ToolResult.Failure)
                    assertEquals(app.fds.core.tool.ErrorCodes.TARGET_NOT_ALLOWED, (result as ToolResult.Failure).code)
                    assertTrue(c.approve(call.requestId) is ToolResult.Failure)
                }
            }
            assertEquals(0, launches)
            val allowed = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
                mode = Principals.Mode.ALLOW, apps = setOf(blocked))) { true }
            val call = ToolCall("allowed-launch", "device.open_app", buildJsonObject { put("package", blocked) })
            assertTrue(c.submit(call, allowed) is ToolResult.PendingApproval)
            assertTrue(c.approve(call.requestId) is ToolResult.Success)
        }
        assertEquals(1, launches)
        assertEquals(6, audit.events().count { it.outcome == "denied:role_app" })
        assertTrue(Principals.explicitlyDeniesApp(Principals.Policy(level = Principals.Level.DELEGATE,
            mode = Principals.Mode.ALLOW, apps = setOf(blocked)), blocked.uppercase()))
    }

    @Test fun restrictedRoleReadUsesExistingScopedPackageGuardOnWorker() {
        val read = object : app.fds.core.tool.Tool {
            override val descriptor = EchoTool().descriptor.copy(id = "screen.read")
            override fun describeAction(arguments: JsonObject): String = "test read"
            override fun execute(arguments: JsonObject): JsonObject {
                val scope = app.fds.core.execution.ScopedResourceContext
                check(scope.active())
                check(!scope.allowsScreen("test.social"))
                check(!scope.allowsScreen(""))
                check(scope.allowsScreen("test.calculator"))
                return buildJsonObject { put("verified", true) }
            }
        }
        val registry = ToolRegistry().apply { register(read) }
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
            mode = Principals.Mode.DENY, apps = setOf("test.social"))) { true }
        Workspaces.withAgent(Workspaces.MAIN) {
            val result = c.submit(ToolCall("role-scope-read", "screen.read",
                buildJsonObject { put("message", "synthetic") }), pin)
            assertTrue(result.toString(), result is ToolResult.Success)
        }
        assertFalse(app.fds.core.execution.ScopedResourceContext.active())
    }

    @Test fun restrictedRoleOpaqueSourcesNeverReachApprovalOrExecution() {
        val ids = listOf("screen.read_image", "screen.wait_for", "screen.tap_point", "screen.tap", "screen.type_text",
            "screen.label_icon", "clipboard.read", "social.inbox", "social.reply", "shizuku.list_packages",
            "screen.future_unreviewed", "device.future_unreviewed", "device.open_url", "device.open_link",
            "device.open_settings", "code.exec", "code.phone", "code.run", "agent.spawn", "fds.task",
            "fds.task_result", "ai_app.ask", "media", "fs.open", "fs.share", "store.search",
            "web.ask_ai", "clipboard.write")
        var runs = 0
        val registry = ToolRegistry().apply {
            for (id in ids) register(object : app.fds.core.tool.Tool {
                override val descriptor = NeedsApprovalTool().descriptor.copy(id = id)
                override fun describeAction(arguments: JsonObject): String = "test route"
                override fun execute(arguments: JsonObject): JsonObject {
                    runs++
                    return buildJsonObject { put("ok", true) }
                }
            })
        }
        val audit = InMemoryAuditSink()
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), audit)
        val restricted = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
            mode = Principals.Mode.DENY, apps = setOf("test.social"))) { true }
        val ordinary = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy()) { true }
        Workspaces.withAgent(Workspaces.MAIN) {
            for ((i, id) in ids.withIndex()) {
                val call = ToolCall("opaque-$i", id, buildJsonObject { put("note", "synthetic") })
                assertTrue(c.submit(call, restricted) is ToolResult.Failure)
                assertTrue(c.approve(call.requestId) is ToolResult.Failure)
            }
            assertEquals(0, runs)
            val call = ToolCall("ordinary-clipboard", "clipboard.read", buildJsonObject { put("note", "synthetic") })
            assertTrue(c.submit(call, ordinary) is ToolResult.PendingApproval)
            assertTrue(c.approve(call.requestId) is ToolResult.Success)
        }
        assertEquals(1, runs)
        assertEquals(ids.size, audit.events().count { it.outcome == "denied:role_unverified_source" })
    }

    @Test fun notificationAndElementRoutesUseLiveRoleScope() {
        var live = true
        val ids = listOf("notifications.read", "screen.elements", "screen.scroll", "screen.back",
            "device.list_apps", "app.find")
        val registry = ToolRegistry().apply {
            for (id in ids) register(object : app.fds.core.tool.Tool {
                override val descriptor = EchoTool().descriptor.copy(id = id)
                override fun describeAction(arguments: JsonObject): String = "test scoped route"
                override fun execute(arguments: JsonObject): JsonObject {
                    val scope = app.fds.core.execution.ScopedResourceContext
                    check(scope.active())
                    check(!scope.allowsScreen("test.social"))
                    check(scope.allowsScreen("test.calculator"))
                    if (id == "notifications.read") {
                        val sources = listOf("test.social", "test.calculator", "", "TEST.SOCIAL")
                        val visible = sources.filter { app.fds.tools.device.notificationSourceAllowed(it) }
                        check(visible == listOf("test.calculator"))
                    }
                    return buildJsonObject { put("verified", true) }
                }
            })
        }
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
            mode = Principals.Mode.DENY, apps = setOf("test.social"))) { live }
        Workspaces.withAgent(Workspaces.MAIN) {
            for ((i, id) in ids.withIndex()) {
                val first = c.submit(ToolCall("scope-$i", id, buildJsonObject { put("message", "synthetic") }), pin)
                val r = if (first is ToolResult.PendingApproval) c.approve(first.requestId) else first
                assertTrue("$id: $r", r is ToolResult.Success)
            }
            live = false
            assertTrue(c.submit(ToolCall("revoked-notification", "notifications.read",
                buildJsonObject { put("message", "synthetic") }), pin) is ToolResult.Failure)
        }
        assertFalse(app.fds.core.execution.ScopedResourceContext.active())
    }

    @Test fun restrictedTapAcceptsOnlyAnExactTextSelector() {
        val parse = app.fds.tools.screen.TapTool.Companion::scopedText
        assertEquals("Calculate", parse(buildJsonObject { put("text", " Calculate ") }))
        assertEquals(null, parse(buildJsonObject { put("text", " ") }))
        assertEquals(null, parse(buildJsonObject { put("text", 123) }))
        assertEquals(null, parse(buildJsonObject { put("element", 1) }))
        assertEquals(null, parse(buildJsonObject { put("text", "Calculate"); put("index", 0) }))
        assertEquals(null, parse(buildJsonObject { put("text", "Calculate"); put("x", 10); put("y", 20) }))
    }

    @Test fun restrictedInputPreservesTextButRejectsOpaqueSelectorsAndPasswordTypes() {
        val parse = app.fds.tools.screen.TypeTextTool.Companion::scopedText
        val password = app.fds.tools.screen.TypeTextTool.Companion::passwordType
        assertEquals("  a  ", parse(buildJsonObject { put("text", "  a  ") }))
        assertEquals("", parse(buildJsonObject { put("text", "") }))
        assertEquals("a".repeat(500), parse(buildJsonObject { put("text", "a".repeat(500)) }))
        assertEquals(null, parse(buildJsonObject { put("text", "a".repeat(501)) }))
        assertEquals(null, parse(buildJsonObject { put("text", 123) }))
        assertEquals(null, parse(buildJsonObject { put("text", "a"); put("element", 1) }))
        assertEquals(null, parse(buildJsonObject { put("text", "a"); put("package", "test.allowed") }))
        assertTrue(password(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(password(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(password(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(password(android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(password(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_NORMAL))
        assertFalse(password(android.text.InputType.TYPE_CLASS_NUMBER))
    }

    @Test fun restrictedLaunchBindsOnlyRequestedPackageAndRejectsImplicitLink() {
        var runs = 0
        val routes = listOf("device.open_app", "device.open_link", "device.apk_resources")
        val registry = ToolRegistry().apply {
            for (id in routes) register(object : app.fds.core.tool.Tool {
                override val descriptor = NeedsApprovalTool().descriptor.copy(id = id, inputSchema = buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("package", buildJsonObject { put("type", "string") })
                        put("url", buildJsonObject { put("type", "string") })
                    })
                })
                override fun describeAction(arguments: JsonObject) = "test launch"
                override fun execute(arguments: JsonObject): JsonObject {
                    runs++
                    val scope = app.fds.core.execution.ScopedResourceContext
                    check(scope.active())
                    check(scope.allowsScreen("test.calculator"))
                    check(!scope.allowsScreen("test.other"))
                    check(!scope.allowsScreen("test.social"))
                    return buildJsonObject { put("ok", true) }
                }
            })
        }
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
            mode = Principals.Mode.DENY, apps = setOf("test.social"))) { true }
        Workspaces.withAgent(Workspaces.MAIN) {
            assertTrue(c.submit(ToolCall("link-implicit", "device.open_link",
                buildJsonObject { put("url", "https://example.test") }), pin) is ToolResult.Failure)
            assertTrue(c.submit(ToolCall("link-denied", "device.open_link",
                buildJsonObject { put("url", "https://example.test"); put("package", " TEST.SOCIAL ") }), pin) is ToolResult.Failure)
            assertTrue(c.submit(ToolCall("apk-denied", "device.apk_resources",
                buildJsonObject { put("package", "test.social") }), pin) is ToolResult.Failure)
            assertTrue(c.submit(ToolCall("apk-empty", "device.apk_resources",
                buildJsonObject { }), pin) is ToolResult.Failure)
            for ((i, id) in routes.withIndex()) {
                val call = ToolCall("scope-launch-$i", id, buildJsonObject {
                    put("package", "test.calculator")
                    if (id == "device.open_link") put("url", "https://example.test")
                })
                val first = c.submit(call, pin)
                val result = if (first is ToolResult.PendingApproval) c.approve(first.requestId) else first
                assertTrue("$id: $result", result is ToolResult.Success)
            }
        }
        assertEquals(routes.size, runs)
    }

    @Test fun restrictedRoleCannotRunLegacyPhoneScriptViaRecipe() {
        var resolved = 0
        var executed = 0
        var approved = 0
        val script = object : app.fds.core.tool.Tool, app.fds.core.ai.ScriptCapable {
            override val descriptor = NeedsApprovalTool().descriptor.copy(id = "code.phone")
            override fun describeAction(arguments: JsonObject) = "test script"
            override fun execute(arguments: JsonObject): JsonObject = error("wrong entry")
            override fun resolveCode(arguments: JsonObject): String { resolved++; return "print(1)" }
            override fun runScript(arguments: JsonObject, callTool: (String, JsonObject) -> String, isCancelled: () -> Boolean): JsonObject {
                executed++
                return buildJsonObject { put("ok", true) }
            }
        }
        val registry = ToolRegistry().apply { register(script) }
        val backend = object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray) = buildJsonObject { put("content", "done") }
        }
        val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
            mode = Principals.Mode.DENY, apps = setOf("test.social"))) { true }
        val loop = AgentLoop(registry, RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())),
            InMemoryAuditSink()), backend, askApproval = { _, _ -> approved++; true },
            scriptFirst = false, v3 = false, rolePin = pin)
        Workspaces.withAgent(Workspaces.MAIN) {
            loop.run("synthetic", recipe = listOf("code.phone" to buildJsonObject { put("code", "print(1)") }))
        }
        assertEquals(0, resolved)
        assertEquals(0, approved)
        assertEquals(0, executed)
    }

    @Test fun computeRequiresLocalRoleAndClosesLeaseAfterWorkerExit() {
        var captured: (() -> Boolean)? = null
        var live = true
        var executions = 0
        val registry = ToolRegistry().apply {
            register(object : app.fds.core.tool.Tool {
                override val descriptor = EchoTool().descriptor.copy(id = "compute.python")
                override fun describeAction(arguments: JsonObject) = "test computation"
                override fun execute(arguments: JsonObject): JsonObject {
                    executions++
                    val lease = requireNotNull(RequestCoordinator.computeCallLease())
                    captured = lease
                    val probe = java.util.concurrent.FutureTask { lease() }
                    Thread(probe).start()
                    check(probe.get(2, java.util.concurrent.TimeUnit.SECONDS))
                    check(lease())
                    return buildJsonObject { put("ok", true) }
                }
            })
        }
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy(
            mode = Principals.Mode.DENY, apps = setOf("test.social"))) { live }
        val args = buildJsonObject { put("message", "synthetic") }
        Workspaces.withAgent(Workspaces.MAIN) {
            assertTrue(c.submit(ToolCall("compute-unpinned", "compute.python", args)) is ToolResult.Failure)
            assertTrue(c.submit(ToolCall("compute-pinned", "compute.python", args), pin) is ToolResult.Success)
            assertFalse(requireNotNull(captured)())
            assertEquals(null, RequestCoordinator.computeCallLease())
            assertTrue(c.submit(ToolCall("compute-pinned", "compute.python", args), pin) is ToolResult.Failure)
            assertEquals(1, executions)
            live = false
            assertTrue(c.submit(ToolCall("compute-revoked", "compute.python", args), pin) is ToolResult.Failure)
        }
    }

    @Test fun computeDeliveryRechecksCancellationAndNeverSendsOutputToObservers() {
        val registry = ToolRegistry().apply {
            register(object : app.fds.core.tool.Tool {
                override val descriptor = EchoTool().descriptor.copy(id = "compute.python")
                override fun describeAction(arguments: JsonObject) = "test computation"
                override fun execute(arguments: JsonObject): JsonObject = buildJsonObject { put("output", "private-synthetic") }
            })
        }
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        var live = true
        val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy()) { live }
        val args = buildJsonObject { put("message", "synthetic") }
        val previous = RequestCoordinator.onOutcome
        try {
            var observed: ToolResult? = null
            RequestCoordinator.onOutcome = { tool, result -> if (tool == "compute.python") observed = result }
            Workspaces.withAgent(Workspaces.MAIN) {
                val first = c.submit(ToolCall("compute-observed", "compute.python", args), pin)
                assertTrue(first is ToolResult.Success)
                assertTrue(first.toString().contains("private-synthetic"))
                assertTrue(observed is ToolResult.Success)
                assertFalse(observed.toString().contains("private-synthetic"))
                RequestCoordinator.onOutcome = { tool, _ -> if (tool == "compute.python") c.cancelAll() }
                assertTrue(c.submit(ToolCall("compute-stopped-delivery", "compute.python", args), pin) is ToolResult.Failure)
                assertTrue(c.submit(ToolCall("compute-stopped-delivery", "compute.python", args), pin) is ToolResult.Failure)
                RequestCoordinator.onOutcome = { tool, _ -> if (tool == "compute.python") live = false }
                assertTrue(c.submit(ToolCall("compute-revoked-delivery", "compute.python", args), pin) is ToolResult.Failure)
                live = true
                assertTrue(c.submit(ToolCall("compute-revoked-delivery", "compute.python", args), pin) is ToolResult.Failure)
            }
        } finally { RequestCoordinator.onOutcome = previous }
    }

    @Test fun computeAcceptsOnlyBoundedInlineSource() {
        val parse = app.fds.core.isolation.ComputePythonTool.Companion::sourceOf
        assertEquals("print(42)", parse(buildJsonObject { put("code", "print(42)") }))
        assertEquals(null, parse(buildJsonObject { put("code", " ") }))
        assertEquals(null, parse(buildJsonObject { put("code", 42) }))
        assertEquals(null, parse(buildJsonObject { put("code", "a".repeat(16385)) }))
        assertEquals(null, parse(buildJsonObject { put("code", "print(42)"); put("path", "files/test") }))
    }

    private fun callReply(): JsonObject = buildJsonObject {
        put("content", "")
        put("tool_calls", buildJsonArray {
            add(buildJsonObject {
                put("id", "1")
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", "debug_echo")
                    put("arguments", "{\"message\":\"do not execute\"}")
                })
            })
        })
    }

    @Test fun chatRoleCannotReplayRecipeOrRunModelToolEvenWithV3Enabled() {
        val registry = ToolRegistry().apply { register(EchoTool()) }
        val audit = InMemoryAuditSink()
        var calls = 0
        val backend = object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                calls++
                assertTrue(tools.isEmpty())
                return callReply()
            }
        }
        val loop = AgentLoop(
            registry, RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), audit),
            backend, askApproval = { _, _ -> error("CHAT must not ask for action approval") },
            scriptFirst = true, v3 = true,
            agenda = { error("CHAT must not fetch agenda") },
            rolePin = Principals.LocalPin("entertainment", Principals.Policy(level = Principals.Level.CHAT)) { true }
        )
        val answer = loop.run("do something", recipe = listOf("debug.echo" to buildJsonObject { put("message", "old recipe") }))
        assertTrue(answer.contains("未执行任何工具"))
        assertEquals(1, calls)
        assertTrue(audit.events().isEmpty())
        assertTrue(loop.recordedSteps.isEmpty())
    }

    @Test fun invalidatedRoleCannotStartOrReturnALateResult() {
        val registry = ToolRegistry().apply { register(EchoTool()) }
        val audit = InMemoryAuditSink()
        var live = true
        var calls = 0
        val pin = Principals.LocalPin("fun", Principals.Policy(level = Principals.Level.CHAT)) { live }
        val backend = object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                calls++
                live = false
                return buildJsonObject { put("content", "old role reply") }
            }
        }
        val loop = AgentLoop(registry,
            RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), audit),
            backend, askApproval = { _, _ -> false }, rolePin = pin)
        assertTrue(loop.run("hello").contains("角色权限已变化"))
        assertTrue(loop.run("again").contains("角色权限已变化"))
        assertEquals(1, calls)
        assertTrue(audit.events().isEmpty())
    }

    @Test fun revokedRoleCannotUseLateApprovalThroughCoordinator() {
        val registry = ToolRegistry().apply { register(NeedsApprovalTool()) }
        val audit = InMemoryAuditSink()
        val coordinator = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), audit)
        var live = true
        val pin = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy()) { live }
        val call = ToolCall("role-late-approval", "debug.needs_approval", buildJsonObject { put("note", "test") })
        Workspaces.withAgent(Workspaces.MAIN) {
            assertTrue(coordinator.submit(call, pin) is ToolResult.PendingApproval)
            live = false
            assertTrue(coordinator.approve(call.requestId) is ToolResult.Failure)
        }
    }

    @Test fun cachedRoleResultCannotBeRetrievedByOtherRoleOrNewSession() {
        val registry = ToolRegistry().apply { register(EchoTool()) }
        val audit = InMemoryAuditSink()
        val coordinator = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), audit)
        val owner = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy()) { true }
        val other = Principals.LocalPin("developer", Principals.Policy()) { true }
        val newSession = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy()) { true }
        val call = ToolCall("role-cache-test", "debug.echo", buildJsonObject { put("message", "synthetic-private-result") })
        val result = Workspaces.withAgent(Workspaces.MAIN) {
            val first = coordinator.submit(call, owner)
            assertTrue(first is ToolResult.Success)
            assertEquals(first, coordinator.submit(call, owner))
            assertTrue(coordinator.submit(call, newSession) is ToolResult.Failure)
            assertTrue(coordinator.submit(call) is ToolResult.Failure)
            first
        }
        assertTrue(result.toString().contains("synthetic-private-result"))
        Workspaces.withAgent(Workspaces.agentOfCharacter(other.roleId)) {
            val denied = coordinator.submit(call, other)
            assertTrue(denied is ToolResult.Failure)
            assertFalse(denied.toString().contains("synthetic-private-result"))
        }
        assertTrue(coordinator.approve(call.requestId) is ToolResult.Failure)
        assertTrue(coordinator.deny(call.requestId) is ToolResult.Failure)
        assertEquals(1, audit.events().size)
    }

    @Test fun approvedRoleResultRemainsBoundToOriginalPin() {
        val registry = ToolRegistry().apply { register(NeedsApprovalTool()) }
        val coordinator = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        val owner = Principals.LocalPin(Characters.DEFAULT_ID, Principals.Policy()) { true }
        val other = Principals.LocalPin("developer", Principals.Policy()) { true }
        val call = ToolCall("role-approval-cache-test", "debug.needs_approval", buildJsonObject { put("note", "synthetic") })
        Workspaces.withAgent(Workspaces.MAIN) {
            assertTrue(coordinator.submit(call, owner) is ToolResult.PendingApproval)
        }
        Workspaces.withAgent(Workspaces.agentOfCharacter(other.roleId)) {
            assertTrue(coordinator.submit(call, other) is ToolResult.Failure)
        }
        val approved = coordinator.approve(call.requestId)
        assertTrue(approved is ToolResult.Success)
        assertTrue(coordinator.approve(call.requestId) is ToolResult.Failure)
        Workspaces.withAgent(Workspaces.MAIN) {
            assertEquals(approved, coordinator.submit(call, owner))
        }
        Workspaces.withAgent(Workspaces.agentOfCharacter(other.roleId)) {
            assertTrue(coordinator.submit(call, other) is ToolResult.Failure)
        }
    }

    @Test fun chatLeaseCannotAuthorizeFileManifestAndOldRoleCannotReuseHandle() {
        val store = GrantStore(now = { 1_000L }, epochNow = { 0L })
        val dev = requireNotNull(store.beginTask(Subject.LocalAgent("role:dev"), 0L, Scope.of("file.write:projects")))
        assertNotNull(store.authorizeCommit(dev, 0L, "a".repeat(64), setOf("file.write:projects")))
        val chat = requireNotNull(store.beginTask(Subject.LocalAgent("role:fun"), 0L, Scope.of("chat.respond:local")))
        assertNull(store.authorizeCommit(chat, 0L, "a".repeat(64), setOf("file.write:projects")))
        assertNull(store.authorizeCommit(dev, 0L, "a".repeat(64), setOf("file.write:projects")))
        assertEquals(Subject.LocalAgent("role:fun"), chat.subject)
    }
}
