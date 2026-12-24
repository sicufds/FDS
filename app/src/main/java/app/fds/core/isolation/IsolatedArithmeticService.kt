package app.fds.core.isolation

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel

/** Fixed arithmetic operation only. No path, callback, tool name or executable code input. */
class IsolatedArithmeticService : Service() {
    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != EVALUATE) return super.onTransact(code, data, reply, flags)
            if (reply == null || (flags and IBinder.FLAG_ONEWAY) != 0) return false
            if (Binder.getCallingUid() != applicationInfo.uid)
                throw SecurityException("invalid arithmetic caller")
            if (data.dataSize() > 2048 || data.hasFileDescriptors())
                throw SecurityException("invalid arithmetic envelope")
            data.enforceInterface(DESCRIPTOR)
            val expression = data.readString() ?: throw SecurityException("missing expression")
            if (data.dataAvail() != 0 || expression.length !in 1..200)
                throw SecurityException("invalid arithmetic payload")
            val result = try { ArithmeticKernel.evaluate(expression) } catch (_: Exception) { null }
            reply.writeNoException()
            reply.writeInt(if (result == null) 0 else 1)
            if (result != null) reply.writeDouble(result)
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = endpoint

    companion object {
        internal const val DESCRIPTOR = "app.fds.core.isolation.ARITHMETIC_V1"
        internal const val EVALUATE = IBinder.FIRST_CALL_TRANSACTION
    }
}
