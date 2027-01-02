package app.fds.launcher

import android.annotation.SuppressLint
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 触摸这条线上的话。数字都是大端整数，位置是浮点。 */
internal object TouchWire {
    /** 和普通连接分开：第一个数不一样。 */
    const val BASE = 1000
    const val HELLO = BASE + ShellWire.VERSION
    const val SCREEN = 1; const val JOIN = 2; const val FINGERS = 3; const val PING = 4
    const val HAND = 1; const val JOINED = 2; const val WRONG = 3
    /** 这么久没有 FDS 的消息，就把触摸屏还给系统。 */
    const val SILENT = 2_000L
}

/**
 * 在系统 shell 那一端：读触摸屏，知道真实手指在哪；需要一起操作时，把真实手指和插件的手指合成一条触摸流交给系统。
 *
 * 安卓同一时间只认一个来源的触摸，两边各发各的会互相取消，所以要先把触摸屏接过来，再合在一起发出去。
 * 接过来的这段时间，用户的手全靠这里转发：连接断开、FDS 没有回应、发不出去，都马上还回去；进程没了，系统自己会收回。
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi")
internal class ShellTouch(private val i: DataInputStream, private val o: DataOutputStream) {
    private class Dev(val panel: TouchMath.Panel, var fd: FileDescriptor) { val hands = panel.reader(); val seen = HashMap<Int, TouchMath.P>() }
    private val lock = Any(); private val merge = TouchMath.Merge(); private var born = 0L
    @Volatile private var w = 0; @Volatile private var h = 0; @Volatile private var turn = 0
    @Volatile private var want = false; @Volatile private var joined = false; @Volatile private var heard = 0L; @Volatile private var over = false
    private var mine: Map<Int, TouchMath.P> = emptyMap()

    private fun open(path: String) = Os.open(path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
    /** 独占。系统的调用要一个不为空的地址，里面写什么都行。 */
    private fun take(fd: FileDescriptor) {
        val m = Os::class.java.declaredMethods.firstOrNull { it.name == "ioctlInt" } ?: throw UnsupportedOperationException("ioctl"); m.isAccessible = true
        val a = arrayOfNulls<Any>(m.parameterTypes.size); a[0] = fd; a[1] = 0x40044590
        for (n in 2 until a.size) { val t = m.parameterTypes[n]; a[n] = if (t == Int::class.java) 1 else t.getDeclaredConstructor(Int::class.java).apply { isAccessible = true }.newInstance(1) }
        m.invoke(null, *a)
    }

    private val put: (InputEvent) -> Boolean by lazy {
        val c = try { Class.forName("android.hardware.input.InputManagerGlobal") } catch (_: ClassNotFoundException) { Class.forName("android.hardware.input.InputManager") }
        val at = c.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null); val m = c.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java); { e -> m.invoke(at, e, 0) as Boolean }
    }
    private fun send(steps: List<TouchMath.Merge.Step>) { for (s in steps) {
        val now = SystemClock.uptimeMillis(); val act = when (s.act) {
            TouchMath.Merge.Act.DOWN -> if (s.first) MotionEvent.ACTION_DOWN.also { born = now } else MotionEvent.ACTION_POINTER_DOWN or (s.index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            TouchMath.Merge.Act.UP -> if (s.first) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or (s.index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            TouchMath.Merge.Act.MOVE -> MotionEvent.ACTION_MOVE; TouchMath.Merge.Act.CANCEL -> MotionEvent.ACTION_CANCEL }
        val who = Array(s.all.size) { n -> MotionEvent.PointerProperties().apply { id = s.all[n].first; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val at = Array(s.all.size) { n -> MotionEvent.PointerCoords().apply { x = s.all[n].second.x; y = s.all[n].second.y; pressure = 1f; size = 0.05f } }
        val e = MotionEvent.obtain(born, now, act, s.all.size, who, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { put(e) } finally { e.recycle() }
    } }

    private fun say(f: () -> Unit) { try { synchronized(o) { f(); o.flush() } } catch (_: java.io.IOException) { over = true } }
    private fun hand(kind: Int, id: Int, p: TouchMath.P, at: Long) = say { o.writeInt(TouchWire.HAND); o.writeInt(kind); o.writeInt(id); o.writeFloat(p.x); o.writeFloat(p.y); o.writeLong(at) }
    private fun joined(on: Boolean, why: String) = say { o.writeInt(if (why.isEmpty()) TouchWire.JOINED else TouchWire.WRONG); o.writeInt(if (on) 1 else 0); ShellWire.put(o, why.toByteArray()) }

    /** 一直到连接断开。 */
    fun serve() {
        val devs = ArrayList<Dev>(); val shut = ArrayList<String>()
        try {
            val list = ProcessBuilder("getevent", "-pl").redirectErrorStream(true).start().let { p -> p.outputStream.close(); p.inputStream.readBytes().decodeToString().also { p.waitFor() } }
            for (p in TouchMath.panels(list)) try { devs.add(Dev(p, open(p.path))) } catch (e: Exception) { shut.add(e.message ?: e.javaClass.simpleName) }
            if (devs.isEmpty()) { joined(false, TouchMath.why(list, shut).take(300)); return }
            joined(false, ""); heard = System.nanoTime()
            Thread({ listen() }, "fds-touch-in").apply { isDaemon = true; start() }
            val buf = ByteBuffer.allocateDirect(24 * 64).order(ByteOrder.nativeOrder())
            while (!over) {
                val polls = devs.map { d -> StructPollfd().apply { fd = d.fd; events = OsConstants.POLLIN.toShort() } }.toTypedArray()
                val n = try { Os.poll(polls, 100) } catch (e: android.system.ErrnoException) { if (e.errno == OsConstants.EINTR) 0 else throw e }
                if (n > 0) for ((k, d) in devs.withIndex()) if (polls[k].revents.toInt() != 0) read(d, buf, k)
                val quiet = (System.nanoTime() - heard) / 1_000_000 > TouchWire.SILENT; val should = want && !quiet && w > 0
                if (should && !joined && devs.all { it.hands.clear }) join(devs) else if (!should && joined) leave(devs)
            }
        } catch (e: Throwable) { System.err.println("$e"); joined(false, "触摸屏读到一半发生错误：" + (e.message ?: e.javaClass.simpleName).take(120)) }
        finally { over = true; synchronized(lock) { try { send(merge.drop()) } catch (_: Throwable) { }; joined = false }; devs.forEach { try { Os.close(it.fd) } catch (_: Exception) { } } }
    }

    private fun join(devs: List<Dev>) {
        val got = ArrayList<FileDescriptor>()
        try { for (d in devs) { val f = open(d.panel.path); got.add(f); take(f) } } catch (e: Throwable) { got.forEach { try { Os.close(it) } catch (_: Exception) { } }; want = false
            joined(false, "本机的系统不让两边一起操作（" + (generateSequence(e) { it.cause }.last().message ?: "").take(80) + "）"); return }
        for ((d, f) in devs.zip(got)) { Os.close(d.fd); d.fd = f }
        synchronized(lock) { joined = true; send(merge.set("plugin", mine)) }; joined(true, "")
    }
    /** 还给系统。还按着的手指在应用那边算作取消，下一次再按就是系统自己的了。 */
    private fun leave(devs: List<Dev>) {
        synchronized(lock) { joined = false; send(merge.drop()) }
        for (d in devs) { val f = open(d.panel.path); Os.close(d.fd); d.fd = f }
        joined(false, "")
    }

    private fun read(d: Dev, buf: ByteBuffer, k: Int) {
        while (true) {
            buf.clear(); val n = try { Os.read(d.fd, buf) } catch (e: android.system.ErrnoException) { if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) return else throw e }
            if (n <= 0) return; buf.position(0)
            // struct input_event：两个 long 的时间，然后是类型、编号、数值
            for (e in 0 until n / EVENT) { val at = e * EVENT + EVENT - 8; if (d.hands.feed(buf.getShort(at).toInt() and 0xffff, buf.getShort(at + 2).toInt() and 0xffff, buf.getInt(at + 4))) frame(d, k) }
            if (n < buf.capacity()) return
        }
    }
    private fun frame(d: Dev, k: Int) {
        if (w == 0) return
        val at = System.nanoTime(); val now = d.hands.down.mapValues { (_, f) -> d.panel.at(f.x, f.y, w, h, turn) }
        synchronized(lock) { if (joined) send(merge.set("hand$k", now)) }
        for ((s, p) in d.seen.toMap()) if (s !in now) { d.seen.remove(s); hand(UP, k * 100 + s, p, at) }
        for ((s, p) in now) { val old = d.seen.put(s, p); if (old == null) hand(DOWN, k * 100 + s, p, at) else if (old != p) hand(MOVE, k * 100 + s, p, at) }
    }

    private fun listen() { try { while (!over) {
        when (i.readInt()) {
            TouchWire.SCREEN -> { w = i.readInt(); h = i.readInt(); turn = i.readInt() }
            TouchWire.JOIN -> want = i.readInt() == 1
            TouchWire.FINGERS -> { val n = i.readInt(); if (n !in 0..10) throw java.io.IOException(); val m = LinkedHashMap<Int, TouchMath.P>(); repeat(n) { m[i.readInt()] = TouchMath.P(i.readFloat(), i.readFloat()) }
                synchronized(lock) { mine = m; if (joined) send(merge.set("plugin", m)) } }
            TouchWire.PING -> { }
            else -> throw java.io.IOException()
        }
        heard = System.nanoTime()
    } } catch (_: Throwable) { over = true } }

    companion object {
        const val DOWN = 0; const val UP = 1; const val MOVE = 2
        private val EVENT = if (android.os.Process.is64Bit()) 24 else 16
    }
}
