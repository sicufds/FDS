package app.fds.tools.device

import app.fds.core.cage.CageTarget
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * 读取网页、下载文件时跟随跳转：每一站都重新查网站禁令、内网地址和协议，不交给系统自动跟随。
 * 提交内容的请求（web.call）不跟随，把新网址交还给智能体，由它重新提交、重新判断。
 */
internal object WebHop {
    /** 第一站也要过：禁令已由 Core 查过，这里再查内网地址。 */
    fun check(u: URL) {
        if (u.protocol != "http" && u.protocol != "https") throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "只支持 http/https")
        if (u.host.isNullOrEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "网址没有主机名")
        if (!app.fds.CageRuntime.siteAllowed(u.host))
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "用户禁止该智能体访问 ${u.host}，没有继续。不要换其他方式访问。")
        val addrs = try { InetAddress.getAllByName(u.host) } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "找不到这个网站（可能没网）")
        }
        if (addrs.any { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress })
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "不能访问本机或局域网地址")
    }

    fun next(from: URL, location: String?): URL {
        val to = try { URL(from, location ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "重定向失败")) }
            catch (e: java.net.MalformedURLException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "重定向地址无效") }
        if (!CageTarget.hop(from, to)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "网站要跳转到不安全的地址，没有继续：" + to.toExternalForm().take(200))
        check(to)
        return to
    }

    /** 打开网址并跟随跳转，返回最后一站的连接；调用方负责断开。 */
    fun open(start: URL, max: Int = 5, setup: (HttpURLConnection) -> Unit): HttpURLConnection {
        var u = start
        check(u)
        for (hop in 0..max) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            setup(c)
            val code = try { c.responseCode } catch (e: Exception) { c.disconnect(); throw e }
            if (code !in setOf(301, 302, 303, 307, 308)) return c
            val loc = c.getHeaderField("Location"); c.disconnect()
            u = next(u, loc)
        }
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "重定向太多次")
    }
}
