package app.fds.linux

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor

/**
 * 隔离进程这一侧：环境里的程序全部由它启动，和它一样没有任何权限。
 * 里面的代码可以改掉这个进程的一切，所以它回答的内容一概当作不可信（见 [LinuxBox]）。
 */
class LinuxBoxService : Service() {
    private var door: ParcelFileDescriptor? = null

    override fun onBind(intent: Intent): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in OPEN..QUIT) return super.onTransact(code, data, reply, flags)
            if (getCallingUid() != applicationInfo.uid || reply == null) return false
            reply.writeInt(when (code) {
                OPEN -> { door = ParcelFileDescriptor.CREATOR.createFromParcel(data); 0 }
                SPAWN -> {
                    val io = List(3) { ParcelFileDescriptor.CREATOR.createFromParcel(data) }
                    try { LinuxNative.spawn(applicationInfo.nativeLibraryDir + "/libfdsbox.so", door!!.fd, "/", data.createStringArray()!!, data.createStringArray()!!, io[0].fd, io[1].fd, io[2].fd) }
                    finally { io.forEach { it.close() } }
                }
                AWAIT -> LinuxNative.await(data.readInt())
                SIGNAL -> LinuxNative.signal(data.readInt(), data.readInt())
                else -> { LinuxNative.signal(-1, 9); Thread { Thread.sleep(50); android.os.Process.killProcess(android.os.Process.myPid()) }.start(); 0 }
            })
            return true
        }
    }

    companion object { const val OPEN = 1; const val SPAWN = 2; const val AWAIT = 3; const val SIGNAL = 4; const val QUIT = 5 }
}
