package app.fds.modules

import android.app.Activity
import android.content.Context
import android.os.*
import android.security.keystore.*
import android.util.AtomicFile
import app.fds.update.SensitiveConfirm
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.json.JSONArray
import app.fds.modules.ModuleGateway.*
import app.fds.modules.ModuleTrust.Signer
import app.fds.modules.ModuleGateway.Result
import app.fds.modules.ModuleMaker as Maker

internal object ModuleHost : ModuleGateway, ModuleTrust, Maker {
    @Volatile var initialized = false
        private set
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private const val alias = "fds.content.v2.phone"
    private val previews = ModuleKeyPreviews(SystemClock::elapsedRealtime)
    private fun token() = UUID.randomUUID().toString()
    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
    private fun un64(s:String) = Base64.getDecoder().decode(s)
    private lateinit var disk: AtomicFile
    private var db = JSONObject()
    private val listeners = CopyOnWriteArrayList<(Snapshot)->Unit>()
    @Volatile private var snap = ModuleGateway.Off.snapshot()
    @Volatile private var people = emptyList<Signer>()
    private var candidate: ByteArray? = null
    private var candidateToken = ""
    private var expires = 0L
    private var frozen: Pair<Maker.Preview,Map<String,ByteArray>>? = null
    override val ready get() = snap.ready
    override fun snapshot() = snap
    override fun signers() = people.toList()
    override fun observe(listener: (Snapshot)->Unit): ()->Unit {
        listeners.add(listener)
        listener(snap)
        return { listeners.remove(listener) }
    }
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun local() = ModuleKeyPolicy.Key.parse(b64(keys().getCertificate(alias).publicKey.encoded))
    /** 本机作者的钥匙，第一次用时生成。资料扩展和插件用同一把，签名用途分开。 */
    @Synchronized internal fun author(): ModuleKeyPolicy.Key {
        if(!keys().containsAlias(alias)) {
            KeyPairGenerator.getInstance("EC","AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build())
            }.generateKeyPair()
        }
        return local()
    }
    /** 只给用户在本机点「分享」时用，不注册成工具。 */
    internal fun signPlugin(raw:ByteArray):ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(keys().getKey(alias,null) as PrivateKey)
        update((ModuleKeyPolicy.PLUGIN+"\u0000").toByteArray())
        update(raw)
        sign()
    }
    fun init(c: Context) {
        disk = AtomicFile(File(c.noBackupFilesDir,"content-state-v2"))
        initialized = true
        io.execute {
            synchronized(this) {
                try {
                    db = try { JSONObject(disk.openRead().use { ContentArchive.bounded(it, 18*1024*1024) }.decodeToString()) }
                    catch (e: java.io.FileNotFoundException) {
                        check(!disk.baseFile.exists())
                        JSONObject().put("keys",JSONObject()).put("items",JSONObject()).put("history",JSONObject())
                    }
                    publish(db)
                } catch (_: Exception) { snap = Snapshot(false,"",emptyList(),"模块状态无法读取") }
            }
        }
    }
    private fun scopes(k: JSONObject) = k.getJSONArray("ids").let { a -> List(a.length()){a.getString(it)} }
    private fun entry(key: ModuleKeyPolicy.Key,label:String,ids:List<String>,phone:Boolean) =
        JSONObject().put("key",key.spkiBase64).put("label",label).put("ids",JSONArray(ids))
            .put("phone",phone).put("added",System.currentTimeMillis()).put("revoked",false)
    private fun read(d: JSONObject, bytes: ByteArray, incoming: Boolean = false): ContentArchive.Verified {
        val v = ContentArchive.read(bytes, checkContainer = incoming) { id ->
            val k = d.getJSONObject("keys").getJSONObject(id)
            require(!k.getBoolean("revoked"))
            ModuleKeyPolicy.Key.parse(k.getString("key")) to k.getString("label")
        }
        val k = d.getJSONObject("keys").getJSONObject(v.info.keyId)
        val key = ModuleKeyPolicy.Key.parse(k.getString("key"))
        require(scopes(k).any { ModuleKeyPolicy.allowsContent(it,v.info.ref.id,key) })
        return v
    }
    private fun accept(d: JSONObject, info: Details) {
        val h = d.getJSONObject("history").optJSONObject(info.ref.id) ?: return
        require(h.getString("owner")==info.keyId && info.ref.versionCode > h.getInt("version"))
    }
    private fun publish(d: JSONObject) {
        val items = d.getJSONObject("items")
        val trust = d.getJSONObject("keys")
        val installed = items.keys().asSequence().associateWith { id ->
            val row = items.getJSONObject(id)
            val info = read(d,un64(row.getString("zip"))).info
            val h = d.getJSONObject("history").getJSONObject(id)
            require(info.ref.id==id && h.getInt("version")==info.ref.versionCode &&
                h.getString("owner")==info.keyId && h.getString("hash")==info.ref.manifestSha256)
            info
        }
        val staged = candidate?.takeIf { SystemClock.elapsedRealtime()<expires }?.let {
            runCatching { read(d,it).info.also { v -> accept(d,v) } }.getOrNull()
        }
        val rows = (installed.keys + listOfNotNull(staged?.ref?.id)).map { id ->
            val current = installed[id]
            val next = staged?.takeIf { it.ref.id == id }
            val on = items.optJSONObject(id)?.optBoolean("enabled")==true
            val actions = mutableSetOf<Action>()
            if (next != null) actions.add(if (current==null) Action.INSTALL else Action.UPDATE)
            if (current!=null) {
                actions.add(Action.UNINSTALL)
                actions.add(if (on) Action.DISABLE else Action.ENABLE)
            }
            Item(id,if (current==null) Status.AVAILABLE else if(on) Status.ENABLED else Status.DISABLED,
                current,next,actions.toSet(),null)
        }
        people = trust.keys().asSequence().mapNotNull { id ->
            val k = trust.getJSONObject(id)
            if(k.getBoolean("revoked")) null else Signer(id,k.getString("label"),
                ModuleKeyPolicy.Key.parse(k.getString("key")).fingerprint,
                if(k.getBoolean("phone")) ModuleTrust.Source.LOCAL else ModuleTrust.Source.THIRD_PARTY,
                scopes(k),k.getLong("added"),installed.values.count { it.keyId==id },true)
        }.toList()
        snap = Snapshot(true,token(),rows,null)
        ui.post { listeners.forEach { it(snap) } }
    }
    @Synchronized private fun edit(rev:String, action:(JSONObject)->Unit) {
        check(ready && snap.revision==rev) { "模块状态已变化" }
        val next = JSONObject(db.toString())
        action(next)
        val bytes = next.toString().toByteArray()
        require(bytes.size <= 18*1024*1024) { "模块存储已满" }
        val stream = disk.startWrite()
        try { stream.write(bytes); disk.finishWrite(stream) }
        catch(e: Exception) { disk.failWrite(stream); throw e }
        try {
            check(disk.openRead().use { ContentArchive.bounded(it,bytes.size) }.contentEquals(bytes))
            db = next
            publish(next)
        } catch(e: Exception) {
            snap = Snapshot(false,"",emptyList(),"模块存储异常")
            people = emptyList()
            ui.post { listeners.forEach { it(snap) } }
            throw e
        }
    }
    override fun preview(publicKeyText:String,onError:(String)->Unit):ModuleTrust.Preview? = try {
        val (t,f) = previews.preview(publicKeyText)
        ModuleTrust.Preview(t,f,"请通过独立渠道核对公钥指纹。")
    } catch(_:Exception){ onError("需要有效的 P-256 公钥"); null }
    override fun add(context:Context,preview:ModuleTrust.Preview,label:String,allowedModuleIds:List<String>,onResult:(String)->Unit) {
        val key = previews.consume(preview.token,preview.fingerprintHex) ?: return onResult("预览已失效")
        val ids = try {
            ContentArchive.text(label,48)
            ModuleKeyPolicy.scopes(allowedModuleIds, emptyList(),key)
        } catch(_:Exception){return onResult("名称或模块范围无效")}
        val rev=snap.revision
        SensitiveConfirm.request(context,"信任资料模块签名者","$label\n${key.fingerprint}\n仅允许\n"+ids.joinToString("\n"),{
            edit(rev) { d ->
                val ks=d.getJSONObject("keys")
                require(ks.length()<128 && !ks.has(key.keyId))
                ModuleKeyPolicy.scopes(ids,ks.keys().asSequence().flatMap { scopes(ks.getJSONObject(it)) }.toList(),key)
                ks.put(key.keyId,entry(key,label,ids,false))
            }
            "已添加"
        },onResult)
    }
    override fun revoke(context:Context,keyId:String,onResult:(String)->Unit) {
        val view=snap
        val signer=people.firstOrNull { it.keyId==keyId } ?: return onResult("签名者已变化")
        SensitiveConfirm.request(context,"永久撤销并移除签名者的模块",
            signer.label+"\n"+signer.fingerprintHex+"\n移除 "+signer.moduleCount+" 个模块，保留防降级记录。本机钥匙撤销后不能再用它制作模块。",{
            edit(view.revision) { d ->
                d.getJSONObject("keys").getJSONObject(keyId).put("revoked",true)
                val items=d.getJSONObject("items")
                view.items.filter { it.installed?.keyId==keyId }.forEach { items.remove(it.id) }
            }
            "已撤销"
        },onResult)
    }
    @Synchronized private fun stage(bytes:ByteArray):String {
        check(ready)
        accept(db,read(db,bytes,incoming=true).info)
        candidateToken=token()
        expires=SystemClock.elapsedRealtime()+600000
        candidate=bytes
        publish(db)
        val t=candidateToken
        ui.postDelayed({ io.execute { discard(t) } },600000)
        return t
    }
    fun importFile(c:Context,uri:android.net.Uri,done:(String)->Unit) {
        io.execute {
            val result=try {
                require(uri.scheme=="content")
                val bytes=c.contentResolver.openInputStream(uri)!!.use { ContentArchive.bounded(it,ContentArchive.MAX) }
                stage(bytes)
                "已验签，请核对后安装"
            } catch(_:Exception){ "未导入。请核对签名者、范围、格式、大小和版本。" }
            ui.post { done(result) }
        }
    }
    @Synchronized private fun bytes(ref:Ref):ByteArray {
        check(ready)
        val row=snap.items.single { it.id==ref.id }
        return if(row.candidate?.ref==ref) {
            check(SystemClock.elapsedRealtime()<expires)
            requireNotNull(candidate)
        } else {
            check(row.installed?.ref==ref)
            un64(db.getJSONObject("items").getJSONObject(ref.id).getString("zip"))
        }
    }
    fun export(c:Context,ref:Ref,uri:android.net.Uri,done:(String)->Unit) {
        val rev=snap.revision
        SensitiveConfirm.request(c,"导出完整资料模块",ref.id+"\n包含原始资料、范例和提示语。请核对所选保存位置。",{
            val data=synchronized(this) { check(rev==snap.revision); bytes(ref) }
            require(uri.scheme=="content")
            c.contentResolver.openOutputStream(uri,"wt")!!.use { it.write(data) }
            "已导出"
        },done)
    }
    @Synchronized fun publicKey(id:String):String {
        check(ready)
        return db.getJSONObject("keys").getJSONObject(id).getString("key")
    }
    override fun request(context:Context,command:Command,onResult:(Result)->Unit) {
        val view=snap
        val row=view.items.singleOrNull { it.id==command.target.id }
        val install=command.action==Action.INSTALL || command.action==Action.UPDATE
        val target=if(install) row?.candidate else row?.installed
        if(!view.ready || row==null || command.action !in row.availableActions ||
            command.revision!=view.revision || target==null || target.ref!=command.target)
            return onResult(Result(Outcome.STALE,"已变化"))
        val id=row.id
        val body=listOf(target.title,id,"版本 "+target.ref.versionCode,"签名者 "+target.signerLabel,
            target.keyId,"清单 "+target.ref.manifestSha256,
            "安装或更新后默认停用。启用只允许在本机查看和选用，不会自动发送给模型。").joinToString("\n")
        var state=Outcome.DENIED
        SensitiveConfirm.request(context,ModuleView.action(command.action)+"资料模块",body,{
            state=Outcome.FAILED
            edit(view.revision) { d ->
                val data=bytes(command.target)
                val checked=read(d,data).info
                check(checked.ref==command.target)
                val items=d.getJSONObject("items")
                when(command.action) {
                    Action.INSTALL,Action.UPDATE -> {
                        accept(d,checked)
                        val h=d.getJSONObject("history")
                        require((items.has(id)||items.length()<64) && (h.has(id)||h.length()<1024))
                        h.put(id,JSONObject().put("owner",checked.keyId).put("version",checked.ref.versionCode)
                            .put("hash",checked.ref.manifestSha256))
                        items.put(id,JSONObject().put("enabled",false).put("zip",b64(data)))
                    }
                    Action.UNINSTALL -> items.remove(id)
                    else -> items.getJSONObject(id).put("enabled",command.action==Action.ENABLE)
                }
            }
            state=Outcome.APPLIED
            "已完成"
        },{ msg -> onResult(Result(if(state!=Outcome.APPLIED && view.revision!=snap.revision) Outcome.STALE else state,msg)) })
    }
    @Synchronized fun materialAt(ref:Ref, index:Int):String {
        check(snap.items.any { it.installed?.ref==ref && it.status==Status.ENABLED })
        return read(db,bytes(ref)).materials[index]
    }
    @Synchronized fun material(ref:Ref):String {
        check(snap.items.any { it.installed?.ref==ref && it.status==Status.ENABLED })
        return read(db,bytes(ref)).materials.joinToString("\n\n")
    }
    @Synchronized override fun discard(token:String) {
        if(frozen?.first?.previewToken==token) frozen=null
        if(candidateToken==token && candidate!=null) {
            candidate=null
            if(ready) publish(db)
        }
    }
    @Synchronized private fun prepare(draft:Maker.Draft):Maker.Preview {
        check(ready)
        require(draft.sources.size in 1..64)
        ContentArchive.text(draft.title,48)
        ContentArchive.text(draft.summary,240)
        val key=author()
        val previous=draft.replacing
        if(previous!=null) check(snap.items.any { it.installed?.ref==previous && it.installed.keyId==key.keyId })
        val id=previous?.id ?: ModuleKeyPolicy.phoneId(key,"m"+token().replace("-","").take(18))
        val version=Math.addExact(previous?.versionCode ?: 0,1)
        val entries=linkedMapOf<String,ByteArray>()
        val files=JSONArray()
        var total=0L
        val details=draft.sources.mapIndexed { i,src ->
            val role=src.role.name.lowercase()
            val path="$role/f$i.txt"
            require(src.text.length in 1..1048576 && !src.text.startsWith('\uFEFF') && '\u0000' !in src.text)
            val b=src.text.encodeToByteArray(throwOnInvalidSequence=true)
            total+=b.size
            require(b.size<=1048576 && total<=8388608)
            entries[path]=b
            val hash=ContentArchive.digest(b)
            files.put(JSONObject().put("path",path).put("role",role).put("bytes",b.size).put("sha256",hash))
            Maker.FileInfo(src.role,path,b.size.toLong(),hash)
        }
        val raw=JSONObject().put("schemaVersion",2).put("hostApi",2).put("kind","content").put("runtime","none")
            .put("id",id).put("versionCode",version).put("keyId",key.keyId)
            .put("display",JSONObject().put("title",draft.title).put("summary",draft.summary))
            .put("files",files).put("capabilities",JSONArray()).put("toolRequests",JSONArray()).toString().toByteArray()
        entries["module.json"]=raw
        val view=Maker.Preview(token(),SystemClock.elapsedRealtime()+120000,Ref(id,version,ContentArchive.digest(raw)),
            draft.title,draft.summary,key.fingerprint,details,total)
        frozen=view to entries
        return view
    }
    override fun prepareContent(draft:Maker.Draft,onResult:(Maker.Reply<Maker.Preview>)->Unit) {
        val copy=draft.copy(sources=draft.sources.toList())
        io.execute {
            val reply=try { Maker.Reply.Ok(prepare(copy)) }
                catch(_:Exception){ Maker.Reply.Failure(Maker.Error.INVALID,"内容、大小或本机钥匙无效") }
            ui.post { onResult(reply) }
        }
    }
    override fun signContent(activity:Activity,previewToken:String,onResult:(Maker.Reply<Maker.Signed>)->Unit) {
        val plan=synchronized(this) { frozen?.takeIf { it.first.previewToken==previewToken }?.also { frozen=null } }
        if(plan==null || SystemClock.elapsedRealtime()>=plan.first.expiresAtElapsedMs)
            return onResult(Maker.Reply.Failure(Maker.Error.STALE,"预览过期"))
        val v=plan.first
        val revision=snap.revision
        var signed:Maker.Signed?=null
        SensitiveConfirm.request(activity,"使用本机钥匙签名",listOf(v.title,v.ref.id,v.fingerprintHex,
            v.ref.manifestSha256,"共 "+v.totalBytes+" 字节，签名不代表安装或上传").joinToString("\n"),{
            synchronized(this) {
                val key=local()
                check(key.fingerprint==v.fingerprintHex && revision==snap.revision && SystemClock.elapsedRealtime()<v.expiresAtElapsedMs)
                val sig=Signature.getInstance("SHA256withECDSA").run {
                    initSign(keys().getKey(alias,null) as PrivateKey)
                    update("FDS-MODULE-V2\u0000".toByteArray())
                    update(plan.second.getValue("module.json"))
                    sign()
                }
                val data=ContentArchive.pack(plan.second+("module.sig" to sig))
                val k=db.getJSONObject("keys").optJSONObject(key.keyId)
                if(k==null) edit(revision) { d ->
                    val ks=d.getJSONObject("keys")
                    val ids=ModuleKeyPolicy.scopes(listOf(ModuleKeyPolicy.phonePrefix(key)+".*"),
                        ks.keys().asSequence().flatMap { scopes(ks.getJSONObject(it)) }.toList(),key)
                    ks.put(key.keyId,entry(key,"本机制作",ids,true))
                } else check(k.getBoolean("phone") && !k.getBoolean("revoked"))
                val t=stage(data)
                signed=Maker.Signed(t,expires,v.ref,key.fingerprint,"-----BEGIN PUBLIC KEY-----\n"+key.spkiBase64+"\n-----END PUBLIC KEY-----")
            }
            "签名完成"
        },{ msg -> onResult(signed?.let { Maker.Reply.Ok(it) } ?: Maker.Reply.Failure(Maker.Error.DENIED,msg)) })
    }
}
