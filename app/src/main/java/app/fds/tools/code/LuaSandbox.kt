package app.fds.tools.code

import org.luaj.vm2.Globals
import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.DebugLib
import org.luaj.vm2.lib.VarArgFunction

/**
 * Lua 5.2 解释器，去掉文件、加载外部代码和 Java 入口。
 * 线程中断停不掉 luaj 的死循环，所以每条指令前检查截止时间，到点抛 Error（Lua 的 pcall 接不住）。
 * 解释器本身不是隔离边界，内存也没有硬上限，所以只在隔离进程里用，见 LuaBox。
 */
internal object LuaSandbox {
    const val MAX_OUT = 20_000
    private const val MAX_REP = 1_000_000
    class Result(val output: String, val result: String?, val error: String?, val timedOut: Boolean)
    private class Stopped : Error("stopped")

    fun run(code: String, limitMs: Long): Result {
        val out = StringBuilder()
        var result: String? = null
        var error: String? = null
        val deadline = System.nanoTime() + limitMs * 1_000_000
        val t = Thread({
            try {
                val g = Globals()
                g.load(org.luaj.vm2.lib.jse.JseBaseLib())
                g.load(org.luaj.vm2.lib.PackageLib())
                g.load(org.luaj.vm2.lib.Bit32Lib())
                g.load(org.luaj.vm2.lib.TableLib())
                g.load(org.luaj.vm2.lib.StringLib())
                g.load(org.luaj.vm2.lib.CoroutineLib())
                g.load(org.luaj.vm2.lib.jse.JseMathLib())
                g.load(object : DebugLib() {
                    override fun onInstruction(pc: Int, v: Varargs?, top: Int) {
                        if (System.nanoTime() >= deadline) throw Stopped()
                        super.onInstruction(pc, v, top)
                    }
                })
                org.luaj.vm2.LoadState.install(g)
                org.luaj.vm2.compiler.LuaC.install(g)
                for (k in listOf("dofile", "loadfile", "require", "package", "collectgarbage", "luajava", "debug"))
                    g.set(k, LuaValue.NIL)
                val str = g.get("string")
                val rep = str.get("rep")
                str.set("rep", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        val n = args.checkint(2).toLong()
                        if (n > 0 && n * (args.checkstring(1).length() + args.optjstring(3, "").length) > MAX_REP)
                            throw LuaError("string.rep 结果过长")
                        return rep.invoke(args)
                    }
                })
                g.set("print", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        synchronized(out) {
                            if (out.length < MAX_OUT)
                                out.append((1..args.narg()).joinToString("\t") { args.arg(it).tojstring() }).append('\n')
                        }
                        return LuaValue.NONE
                    }
                })
                val r = g.load(code, "main").call()
                if (!r.isnil()) result = r.tojstring()
            } catch (e: Stopped) {
            } catch (e: LuaError) {
                error = e.message ?: "Lua 出错"
            } catch (e: Throwable) {
                error = e.javaClass.simpleName + ": " + (e.message ?: "")
            }
        }, "fds-lua")
        t.isDaemon = true
        t.start()
        t.join(limitMs + 500)
        val timedOut = t.isAlive || System.nanoTime() >= deadline
        if (t.isAlive) t.interrupt()
        return Result(synchronized(out) { out.toString() }.take(MAX_OUT), result, error, timedOut)
    }
}
