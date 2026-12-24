package app.fds.core.isolation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Test-profile-only arithmetic transport. Never falls back to local evaluation
 * when isolated execution is selected. One outstanding binding per process.
 * Caller wait is bounded; a stuck Binder operation retains the single slot.
 */
internal object IsolatedArithmeticClient {
    class Unavailable : IllegalStateException()
    private val calls = SingleFlightDeadline(10_000)

    fun evaluate(context: Context, expression: String): Double {
        require(expression.length in 1..200)
        if (context.packageName != "app.fds.android.securitytest" ||
            Looper.myLooper() == Looper.getMainLooper())
            throw Unavailable()
        return try {
            calls.run { evaluateBound(context.applicationContext, expression) }
        } catch (_: SingleFlightDeadline.Unavailable) { throw Unavailable() }
    }

    private fun evaluateBound(app: Context, expression: String): Double {
        val ready = CountDownLatch(1)
        val remote = AtomicReference<IBinder?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                remote.set(service)
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {
                remote.set(null)
                ready.countDown()
            }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        var bound = false
        try {
            bound = app.bindService(Intent(app, IsolatedArithmeticService::class.java),
                connection, Context.BIND_AUTO_CREATE)
            if (!bound || !ready.await(5, TimeUnit.SECONDS)) throw Unavailable()
            val worker = remote.get() ?: throw Unavailable()
            if (worker is Binder || !worker.isBinderAlive) throw Unavailable()
            val request = Parcel.obtain()
            val response = Parcel.obtain()
            try {
                request.writeInterfaceToken(IsolatedArithmeticService.DESCRIPTOR)
                request.writeString(expression)
                if (!worker.transact(IsolatedArithmeticService.EVALUATE, request, response, 0))
                    throw Unavailable()
                response.readException()
                return when (response.readInt()) {
                    0 -> {
                        if (response.dataAvail() != 0) throw Unavailable()
                        throw IllegalArgumentException("invalid expression")
                    }
                    1 -> {
                        if (response.dataAvail() != 8) throw Unavailable()
                        response.readDouble()
                    }
                    else -> throw Unavailable()
                }
            } finally { request.recycle(); response.recycle() }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Unavailable()
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (_: Exception) {
            throw Unavailable()
        } finally {
            if (bound) try { app.unbindService(connection) } catch (_: Exception) { }
        }
    }
}
