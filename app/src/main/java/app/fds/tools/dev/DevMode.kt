package app.fds.tools.dev

import android.content.SharedPreferences

/**
 * 开发模式：用户说一句“给我的应用加个功能”，FDS 自己的 AI 按固定流程把它做完：
 * 先读懂 → 列方案给用户确认 → 精确修改 → 提交 → 盯构建 → 红了读报错修（有次数上限）→ 绿了把 APK 交给用户。
 * 这里只放纯文字逻辑（方便测试）；开关和仓库名存在 prefs。
 */
object DevMode {
    const val KEY_ON = "dev_mode"
    const val KEY_REPO = "dev_repo"

    /** 构建红了最多自己修几轮，超过就停下来把报错讲给用户。 */
    const val MAX_FIX_ROUNDS = 3

    fun on(p: SharedPreferences): Boolean = p.getBoolean(KEY_ON, false)

    fun repo(p: SharedPreferences): String = p.getString(KEY_REPO, "")?.trim().orEmpty()

    /** 仓库名只接受 owner/name 这种写法（也接受粘贴的 github.com 网址）。 */
    fun normalizeRepo(s: String): String? {
        val t = s.trim().removeSuffix("/").removeSuffix(".git")
            .substringAfter("github.com/", s.trim().removeSuffix("/").removeSuffix(".git"))
        val parts = t.split('/').filter { it.isNotBlank() }
        if (parts.size != 2) return null
        val ok = Regex("[A-Za-z0-9_.-]+")
        if (!parts.all { ok.matches(it) }) return null
        return parts[0] + "/" + parts[1]
    }

    /** 把用户的一句话包成带流程的开发任务。repo 为空时让 AI 先问。 */
    fun wrap(task: String, repo: String): String {
        val r = if (repo.isBlank()) "（用户尚未填仓库：先用 gh.whoami 看有哪些仓库，用 user.ask 让用户选一个）" else repo
        return task + "\n\n" +
            "【开发模式：这是改代码的任务，目标仓库 $r。严格按下方的流程做】\n" +
            "1. 开始先用 task.steps 列出步骤：读懂代码、确认方案、修改、提交、等构建、交付 APK。每做完一步标 done，用户靠它看进度。\n" +
            "2. 读懂：gh.pull 只拉相关文件（only 给文件夹或文件，别整个仓库拉）；用 code.read 按行读，先找到要改的地方再动手，不要凭印象编代码。\n" +
            "3. 改：只用 code.edit 精确替换（old 一字不差、要唯一），不要整份重写大文件。版本号和更新说明如果项目有约定，照约定改。\n" +
            "4. 发版：先 gh.diff 看一眼改了哪些文件，再用 dev.ship（message 写清改了什么）：它会自动把版本号加一、推送、等构建。项目有更新说明的约定就先照约定写好。\n" +
            "5. 返回 running：用 dev.ship action=status 再等。\n" +
            "6. 返回 failed：按 errors 中的文件名和行号用 code.read 看准再 code.edit 修，再调 dev.ship（bump=false）。最多自己修 $MAX_FIX_ROUNDS 轮；" +
            "还不行就停下，用大白话告诉用户卡在哪、报错原文的关键一两行、你试过什么。\n" +
            "7. 返回 success：dev.ship 已下好 APK 并弹出安装界面，告诉用户点击“安装”。\n" +
            "8. 亲手验收（你比只会聊天的 AI 强的地方）：用 user.ask 问用户装好了没有，安装完成后用 device.open_app 打开新版本，把这次改的功能亲手点一遍，看每一步的反馈确认真的能用；" +
            "网页项目就用 device.open_url 打开网址看。发现问题就回到第 2 步接着改，别让用户替你测。\n" +
            "9. 全程不要用手机屏幕点网页去改代码；令牌、密码不要写进代码或提交说明。"
    }
}
