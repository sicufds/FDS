package app.fds.qqarchive

import android.content.ComponentName
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Exercises Android SQLite, AndroidKeyStore and real Android JSON in the separate emulator test app.
 * Transport is a list of strings. Never starts a service, launches QQ or opens a socket. */
class PersonalInboxDeviceTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val binding = PersonalBinding("881001","881002",false,"ws://127.0.0.1:12345/",true,true)
    private fun store() = PersonalStore(c,binding.account,binding.room,AtomicBoolean(true))
    private fun message(id:Int, mine:Boolean):JSONObject {
        val user = if (mine) binding.account else binding.peer
        return JSONObject().put("self_id",binding.account).put("message_id",id).put("time",1700000000+id)
            .put("post_type",if (mine) "message_sent" else "message").put("message_type","private")
            .put("user_id",user).put("peer_id",binding.peer).put("sender",JSONObject().put("user_id",user))
            .put("message","fixture item $id")
    }

    @Test fun connectionIsPrivateAndVisible() {
        val service = c.packageManager.getServiceInfo(ComponentName(c,PersonalInboxService::class.java),0)
        assertFalse(service.exported)
        assertTrue((service.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) != 0)
    }

    @Test fun encryptedConversationSurvivesRestartAndNeverReplaysTheSameApproval() {
        check(c.packageName == "app.fds.android.securitytest")
        val key = UUID.randomUUID()
        val out = mutableListOf<JSONObject>()
        val b = binding
        var state = InboxState()
        store().use { it.erase() }
        try {
            store().use { db ->
                val engine = PersonalSession(b,{ out.add(JSONObject(it)) },
                    { rows,old -> db.accept(rows,old) },{ id,text,run -> db.submitApproved(id,text,run) },
                    { SystemClock.elapsedRealtime() },{ state=it })
                fun answer(what:String, data:JSONObject) {
                    assertEquals(what,out.last().getString("action"))
                    engine.receive(JSONObject().put("echo",out.last().getString("echo")).put("status","ok")
                        .put("retcode",0).put("data",data).toString())
                }
                fun login() = answer("get_login_info",JSONObject().put("user_id",b.account))
                engine.open()
                login()
                engine.receive(message(20,true).toString())
                engine.receive(message(21,false).toString())
                answer("get_history_msg",JSONObject().put("messages",JSONArray().put(message(20,true)).put(message(3,false))))
                login()
                assertEquals(3,state.added)
                assertEquals(1,state.mine)
                assertEquals(1,state.skipped)
                assertTrue(db.recent(true).single().contains("fixture item 20"))
                engine.approved(key,"fixture only")
                login()
                answer("send_private_msg",JSONObject().put("message_id",2026))
                assertEquals(3,db.count(false))
                assertEquals(1,out.count { it.getString("action")=="send_private_msg" })
                engine.close("test")
            }
            store().use { db ->
                val rows = db.recent(false)
                assertEquals(3,rows.size)
                assertTrue(rows.first().contains("fixture item 21"))
                assertTrue(rows.last().contains("fixture item 3"))
                var called = false
                val result = db.submitApproved(key,"fixture only",Runnable { called=true })
                assertEquals(PersonalChannel.Result.ALREADY_CLAIMED,result)
                assertFalse(called)
            }
        } finally { store().use { it.erase() } }
        store().use { assertEquals(0,it.count(false)) }
    }
}
