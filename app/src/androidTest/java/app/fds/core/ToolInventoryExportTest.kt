package app.fds.core

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.FdsCore
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 导出运行时真实注册的工具清单（供安全主管核对 docs/TOOL-INVENTORY.md 是否有遗漏）。
 * logcat 标签 FDS_TOOL_INVENTORY：每个工具 id|risk|approval|readOnly|capabilities|group|facade；
 * 另有 legacy|旧id|registered/missing 与 facade|id|registered/missing。
 */
@RunWith(AndroidJUnit4::class)
class ToolInventoryExportTest {
    @Test fun exportRegisteredTools() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val reg = FdsCore(ctx).registry
        val all = reg.descriptors().sortedBy { it.id }
        Log.i("FDS_TOOL_INVENTORY", "count=" + all.size + " duplicates=" + reg.duplicates)
        val facades = app.fds.core.ai.Unified.IDS
        for (d in all) Log.i("FDS_TOOL_INVENTORY", listOf(d.id, d.risk.name, d.approval.name, d.readOnly.toString(),
            d.requiredCapabilities.map { it.toString() }.sorted().joinToString(","),
            app.fds.core.ai.ToolGroups.groupOf(d.id)?.id ?: "-",
            if (d.id in facades) "facade" else "").joinToString("|"))
        // 旧名字（legacy 组）：仍能按旧 id 调用；列出哪些已注册、哪些未注册
        val ids = all.map { it.id }.toSet()
        for (old in app.fds.core.ai.ToolGroups.LEGACY_GROUP.exact.sorted())
            Log.i("FDS_TOOL_INVENTORY", "legacy|" + old + "|" + (if (old in ids) "registered" else "missing"))
        for (f in facades.sorted()) Log.i("FDS_TOOL_INVENTORY", "facade|" + f + "|" + (if (f in ids) "registered" else "missing"))
        assertTrue("没有注册任何工具", all.isNotEmpty())
        assertTrue("工具 id 重名：" + reg.duplicates, reg.duplicates.isEmpty())
    }
}
