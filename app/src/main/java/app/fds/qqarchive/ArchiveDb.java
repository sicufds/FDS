package app.fds.qqarchive;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.OutputStream;
import java.io.Writer;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Single-process. The host serializes writes; export and page run off the writer thread.
 * No plaintext names, senders or bodies in SQLite, diagnostics or indexes. */
final class ArchiveDb {
    final SQLiteDatabase db;
    private volatile Vault vault;
    private final Object keys = new Object();
    private final String keySlot;
    private static final String SCHEMA =
        "CREATE TABLE IF NOT EXISTS msg(rowid INTEGER PRIMARY KEY AUTOINCREMENT,"+
        "sid TEXT NOT NULL, dk TEXT NOT NULL UNIQUE, at INTEGER NOT NULL, body BLOB NOT NULL)";
    ArchiveDb(Context context) {
        this(context.getNoBackupFilesDir(), "main.");
    }
    ArchiveDb(File directory, String slot) {
        this.keySlot=slot;
        File file = new File(directory, "qq-observed-v1.db");
        db = SQLiteDatabase.openOrCreateDatabase(file, null);
        db.enableWriteAheadLogging();
        db.execSQL(SCHEMA);
        FeedStore.init(this);
        db.execSQL("CREATE INDEX IF NOT EXISTS msg_sid ON msg(sid,rowid)");
        db.execSQL("CREATE TABLE IF NOT EXISTS chat(sid TEXT PRIMARY KEY, label BLOB NOT NULL,"+
                   "part INTEGER NOT NULL DEFAULT 1, stable INTEGER NOT NULL, muted INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS state(k TEXT PRIMARY KEY,v INTEGER NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO state SELECT 'n',(SELECT count(*) FROM msg) WHERE NOT EXISTS (SELECT 1 FROM state WHERE k='n')");
        db.execSQL("INSERT OR IGNORE INTO state SELECT 'bytes',(SELECT coalesce(sum(length(body)),0) FROM msg) WHERE NOT EXISTS (SELECT 1 FROM state WHERE k='bytes')");
    }
    private long num(String sql, String... args) {
        return DatabaseUtils.longForQuery(db,sql,args);
    }
    long get(String k) {
        return num("SELECT coalesce((SELECT v FROM state WHERE k=?),0)",k);
    }
    void set(String k,long v) {
        db.execSQL("INSERT OR REPLACE INTO state(k,v) VALUES (?,?)",new Object[]{k,v});
    }
    void bump(String k) { set(k, get(k)+1); }
    Vault vault() throws Exception {
        Vault existing=vault;
        if (existing!=null) return existing;
        synchronized(keys) {
            if (vault==null) vault = new Vault(get("n")==0,keySlot);
            return vault;
        }
    }
    void changeCapture(boolean enabled, long at) throws Exception {
        if (enabled) vault();
        db.beginTransactionNonExclusive();
        try {
            if (enabled && get("enabled")==0) set("since",at);
            set("enabled",enabled?1:0);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    void changeMute(String sid, boolean muted) {
        ContentValues cv = new ContentValues();
        cv.put("muted",muted?1:0);
        if (db.update("chat",cv,"sid=? AND stable=1",new String[]{sid})!=1)
            throw new IllegalStateException("unknown conversation");
    }
    private static String aad(String sid, String dk, long at) {
        return "msg.v1/"+sid+"/"+dk+"/"+at;
    }
    /** Only the picker label may be abbreviated. The record carries its original title. */
    private static String pickerLabel(String label) {
        return label.codePointCount(0,label.length())<=256 ? label :
            label.substring(0,label.offsetByCodePoints(0,256))+"…";
    }
    /** Use only inside the same transaction as the archive counters and progress. */
    void insert(Vault v, String sid, String dk, long at, String json, String label,
                        boolean stable, long scope) throws Exception {
        byte[] ciphertext=ArchiveCore.seal(v.data,aad(sid,dk,at),json);
        insertSealed(v,sid,dk,at,ciphertext,label,stable,scope);
    }
    private void insertSealed(Vault v, String sid, String dk, long at, byte[] ciphertext, String label,
                              boolean stable, long scope) throws Exception {
        ContentValues cv = new ContentValues();
        cv.put("sid",sid); cv.put("dk",dk); cv.put("at",at);
        cv.put("body",ciphertext);
        db.insertOrThrow("msg",null,cv);
        if (num("SELECT count(*) FROM chat WHERE sid=?",sid)==0) {
            ContentValues c = new ContentValues();
            c.put("sid",sid); c.put("part",scope+1); c.put("stable",stable?1:0);
            c.put("label",ArchiveCore.seal(v.data,"name/"+sid,pickerLabel(label)));
            db.insertOrThrow("chat",null,c);
        }
        set("n",Math.addExact(get("n"),1L));
        set("bytes",Math.addExact(get("bytes"),(long)ciphertext.length));
    }
    void ingest(List<QqParser.Sample> samples, long posted, long observed, boolean recovery) throws Exception {
        ingest(samples,posted,observed,recovery,0);
    }
    void ingest(List<QqParser.Sample> samples, long posted, long observed, boolean recovery, int historicStatus) throws Exception {
        long since=get("since");
        if (get("enabled")==0 || posted<since) return;
        Vault v=vault();
        long scope=get("scope");
        boolean includeMuted=get("includeMuted")==1, allowPreview=get("noPreview")==0;
        db.beginTransactionNonExclusive();
        try {
            set("last",observed);
            if(historicStatus>0&&get("historicFrom")>0){
                bump("historyChecks");
                if(historicStatus==2)bump("historyFields");
            }
            if (samples.isEmpty()) bump("unusable");
            for (QqParser.Sample m:samples) {
                if ("historic".equals(m.quality) && (get("historicFrom")<=0 ||
                    m.time<Math.max(since,get("historicFrom")) || m.time>posted)){
                    bump("filtered");continue;
                }
                String sid=sessionFor(v,scope,m);
                String dk=keyFor(v,scope,sid,m);
                boolean muted=mutedNow(sid);
                boolean seen=alreadyStored(dk);
                boolean preview="preview".equals(m.quality);
                ArchiveCore.Result result=ArchiveCore.decide(true,since,posted,m.time,muted,
                    includeMuted,preview,allowPreview,seen);
                if (result!=ArchiveCore.Result.STORE) {
                    if (result==ArchiveCore.Result.DUPLICATE) bump("duplicates");
                    else bump("filtered");
                    continue;
                }
                String body=ArchiveCore.record(sid,m.session,m.sender,m.text,m.direction,m.source,m.quality,
                                               m.time,m.capturedAt,m.reliableSession);
                insert(v,sid,dk,m.capturedAt,body,m.session,m.reliableSession,scope);
                if (preview) bump("previews");
                if ("historic".equals(m.quality)) bump("historicRows");
                if ("self_candidate".equals(m.direction)) bump("self");
                if (recovery) bump("recovered");
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    /** Explicit local UI only. Never infer identity or merge these rows with notifications.
     * Each intentional paste is a new row, even when both text and timestamp match. */
    void importManual(String sessionName,String text,long observed,boolean self) throws Exception {
        String name=ArchiveCore.manualLabel(sessionName,text);
        if(observed<=0) throw new IllegalArgumentException("invalid capture time");
        Vault v=vault();
        long scope=get("scope");
        String sid=ArchiveCore.token(v.index,"manual-session/"+scope,name);
        String dk=ArchiveCore.token(v.index,"manual-entry/"+scope+"/"+sid,UUID.randomUUID().toString());
        String json=ArchiveCore.manualRecord(sid,name,text,observed,self);
        db.beginTransactionNonExclusive();
        try {
            insert(v,sid,dk,observed,json,name,false,scope);
            bump("manual");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    /** Owner report only. Never infer the recipient or timestamp from a handoff. */
    boolean confirmedShare(Outgoing.Confirmation item,Chat target,String label,long at,
                           java.util.function.BooleanSupplier valid)throws Exception{
        if(item==null||at<=0||!valid.getAsBoolean()||item.scope!=get("scope")||
            !Outgoing.safe(item.body)||target!=null&&target.partition!=item.scope+1)return false;
        String name=target==null?ArchiveCore.manualLabel(label,item.body):target.label;
        Vault v=vault();
        String key=ArchiveCore.token(v.index,"owner-entry/"+item.scope,item.nonce);
        String sid=target==null?ArchiveCore.token(v.index,"owner-share/"+item.scope,item.nonce):target.sid;
        String json=item.json(sid,name,at);
        byte[] sealed=ArchiveCore.seal(v.data,aad(sid,key,at),json);
        db.beginTransactionNonExclusive();
        try{
            if(vault!=v||!valid.getAsBoolean()||get("scope")!=item.scope||
                (target!=null&&lastIn(sid)==0))return false;
            if(alreadyStored(key))return true;
            insertSealed(v,sid,key,at,sealed,name,false,item.scope);
            bump("userSent");
            if(!valid.getAsBoolean())return false;
            db.setTransactionSuccessful();
            return true;
        }finally{db.endTransaction();}
    }

    long lastIn(String sid) {
        return num("SELECT ifnull(max(rowid),0) FROM msg WHERE sid=?",sid);
    }
    static final class Draft {
        final String sid, label, self;
        final long scope, before;
        final Transcript.Result parsed;
        final int[] missing;
        final int hits, unknown;
        private final Vault keys;
        Draft(String id,String display,String me,long section,long watermark,Transcript.Result doc,MissingRows found,Vault v) {
            sid=id;label=display;self=me;scope=section;before=watermark;keys=v;parsed=doc;
            missing=found.missing();hits=found.hits;unknown=found.unknown;
        }
    }
    /** UI supplies an actual chat from the current partition or a separate text-only name.
     * The scan runs on the reader pool and sees exactly the rows at the watermark. */
    synchronized Draft compare(Transcript.Result parsed,Chat target,String name,String me,long scope)throws Exception{
        if(parsed.needsDay || parsed.rows.isEmpty() || scope!=get("scope") || me.length()>160)
            throw new IllegalArgumentException("请核对日期、本人显示名和当前分区。");
        if(target!=null && target.partition!=scope+1) throw new IllegalArgumentException("会话不在当前分区。");
        String label=target==null?ArchiveCore.manualLabel(name,"ok"):target.label;
        Vault v=vault();
        String id=target==null?ArchiveCore.token(v.index,"text-import/"+scope,UUID.randomUUID().toString()):target.sid;
        long before=lastIn(id);
        if(before==0 && target!=null)throw new IllegalStateException("unknown conversation");
        MissingRows existing=new MissingRows(parsed.rows);
        scan(before,0,Long.MAX_VALUE,Collections.singleton(id),true,(row,sid,json)->{
            JSONObject r=new JSONObject(json);
            existing.observe(r.optLong("time",0),r.optString("sender",""),r.optString("text",""),
                r.optString("source",""),r.optString("quality",""));
            return true;
        });
        return new Draft(id,label,me,scope,before,parsed,existing,v);
    }

    static final class SealedBatch {
        private final Draft plan;
        private final long at;
        private final List<String> ids=new ArrayList<>();
        private final List<Transcript.Row> selected=new ArrayList<>();
        private final List<byte[]> bodies=new ArrayList<>();
        SealedBatch(Draft d,long ms){plan=d;at=ms;}
    }

    /** Do the costly Keystore work away from the notification writer. */
    synchronized SealedBatch prepare(Draft plan,boolean[] checked,long now)throws Exception{
        if(checked.length!=plan.missing.length || vault!=plan.keys || get("scope")!=plan.scope || now<=0)
            throw new IllegalStateException("expired plan");
        SealedBatch out=new SealedBatch(plan,now);
        for(int i=0;i<checked.length;i++){
            if(!checked[i])continue;
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            Transcript.Row r=plan.parsed.rows.get(plan.missing[i]);
            String dk=ArchiveCore.token(plan.keys.index,"text-row/"+plan.scope+"/"+plan.sid,UUID.randomUUID().toString());
            String json=MissingRows.asJson(r,plan.sid,plan.label,plan.self,now);
            out.selected.add(r);
            out.ids.add(dk);
            out.bodies.add(ArchiveCore.seal(plan.keys.data,aad(plan.sid,dk,now),json));
        }
        if(out.ids.isEmpty())throw new IllegalArgumentException("未选择任何记录");
        return out;
    }
    /** Only the serial writer may commit. Never replace a draft after concurrent changes. */
    int commit(SealedBatch batch)throws Exception {
        Draft p=batch.plan;
        db.beginTransactionNonExclusive();
        try{
            if(vault!=p.keys || get("scope")!=p.scope)return 0;
            long current=lastIn(p.sid);
            if(current<p.before)return 0;
            // Do not discard an entire import just because the group stayed active
            // during review. Recheck the chosen rows against arrivals since preview.
            MissingRows left=new MissingRows(batch.selected);
            if(current>p.before)scan(current,0,Long.MAX_VALUE,Collections.singleton(p.sid),true,(row,sid,json)->{
                if(row<=p.before)return false;
                JSONObject r=new JSONObject(json);
                left.observe(r.optLong("time",0),r.optString("sender",""),r.optString("text",""),
                    r.optString("source",""),r.optString("quality",""));
                return left.hits<batch.selected.size();
            });
            int[] keep=left.missing();
            for(int i:keep){
                insertSealed(p.keys,p.sid,batch.ids.get(i),batch.at,batch.bodies.get(i),p.label,false,p.scope);
            }
            set("textRows",get("textRows")+keep.length);
            db.setTransactionSuccessful();
            return keep.length;
        }finally{db.endTransaction();}
    }

    boolean alreadyStored(String dk){
        return num("SELECT count(*) FROM msg WHERE dk=?",dk)>0;
    }
    boolean mutedNow(String sid) {
        return num("SELECT count(*) FROM chat WHERE sid=? AND muted=1",sid)>0;
    }
/** Separate from the rolling capture gate. An owner may select older, dated items
     * only once, without changing "since", "enabled" or "historicFrom". */
    static final class Prior {
        final long scope,from,to;
        final List<QqParser.Sample> rows;
        final int duplicates,excluded;
        private final Vault keys;
        Prior(long scope,long from,long to,List<QqParser.Sample> rows,int duplicates,int excluded,Vault v){
            this.scope=scope;this.from=from;this.to=to;this.rows=Collections.unmodifiableList(rows);
            this.duplicates=duplicates;this.excluded=excluded;keys=v;
        }
    }
    private static String sessionFor(Vault v,long scope,QqParser.Sample m) throws Exception {
        return ArchiveCore.token(v.index,"session/"+scope,m.sessionId);
    }
    private static String keyFor(Vault v,long scope,String sid,QqParser.Sample m) throws Exception {
        return ArchiveCore.token(v.index,"message/"+scope+"/"+sid,m.dedupKey);
    }
    synchronized Prior prior(List<QqParser.Sample> input,long from,long to,long scope)throws Exception{
        if(input.size()>RetainedInbox.LIMIT||scope!=get("scope")||from<=0||from>to)throw new IllegalArgumentException();
        Vault v=vault();
        int duplicates=0,excluded=0;
        List<QqParser.Sample> rows=new ArrayList<>();
        boolean includeMuted=get("includeMuted")==1;
        for(QqParser.Sample m:input){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            if(!RetainedInbox.inRange(m,from,to)){excluded++;continue;}
            String sid=sessionFor(v,scope,m);
            if(!includeMuted&&mutedNow(sid)){excluded++;continue;}
            if(alreadyStored(keyFor(v,scope,sid,m))){duplicates++;continue;}
            rows.add(m);
        }
        return new Prior(scope,from,to,rows,duplicates,excluded,v);
    }

    /** Serialize the final merge with notifications. Use the same keys as live ingestion.
     * An intervening notification wins. No record here can be selected for AI sharing. */
    int restore(Prior p,boolean[] keep,java.util.function.BooleanSupplier valid)throws Exception{
        if(keep.length!=p.rows.size()||!valid.getAsBoolean())return 0;
        db.beginTransactionNonExclusive();
        try{
            if(vault!=p.keys||get("scope")!=p.scope||!valid.getAsBoolean())return 0;
            boolean includeMuted=get("includeMuted")==1;
            int n=0;
            for(int i=0;i<keep.length;i++){
                if(!keep[i])continue;
                if((i&31)==0&&!valid.getAsBoolean())return 0;
                QqParser.Sample m=p.rows.get(i);
                if(!RetainedInbox.inRange(m,p.from,p.to))throw new IllegalStateException("invalid selection");
                String sid=sessionFor(p.keys,p.scope,m);
                if(!includeMuted&&mutedNow(sid))continue;
                String dk=keyFor(p.keys,p.scope,sid,m);
                if(alreadyStored(dk))continue;
                String json=ArchiveCore.record(sid,m.session,m.sender,m.text,m.direction,"retained",m.quality,
                    m.time,m.capturedAt,m.reliableSession);
                insert(p.keys,sid,dk,m.capturedAt,json,m.session,m.reliableSession,p.scope);
                if("self_candidate".equals(m.direction))bump("self");
                n++;
            }
            if(!valid.getAsBoolean())return 0;
            set("retainedRows",get("retainedRows")+n);
            db.setTransactionSuccessful();
            return n;
        }finally{db.endTransaction();}
    }

    static final class Chat {
        final String sid, label;
        final boolean stable,muted;
        final long n, partition;
        Chat(String id,String name,boolean canonical,boolean silent,long total,long section) {
            sid=id; label=name; stable=canonical; muted=silent; n=total; partition=section;
        }
    }
    List<Chat> chats() throws Exception {
        List<Chat> result = new ArrayList<>();
        try (Cursor c=db.rawQuery("SELECT chat.sid,label,stable,muted,count(*),max(msg.rowid),part "+
                 "FROM chat JOIN msg ON chat.sid=msg.sid GROUP BY chat.sid ORDER BY 6 DESC",null)) {
            while (c.moveToNext()) {
                String sid=c.getString(0);
                String name=ArchiveCore.open(vault().data, "name/"+sid,c.getBlob(1));
                result.add(new Chat(sid,name,c.getInt(2)!=0,c.getInt(3)!=0,c.getLong(4),c.getLong(6)));
            }
        }
        return result;
    }
    long endId() { return num("SELECT coalesce(max(rowid),0) FROM msg"); }
    static final class Page {
        final List<JSONObject> rows;
        final long next;
        Page(List<JSONObject> records,long nextUpper) {
            rows=Collections.unmodifiableList(records);
            next=nextUpper;
        }
    }
    // CursorWindow size is device dependent. Never request an entire long BLOB in one row.
    private byte[] packed(Cursor rows,long id) throws Exception {
        byte[] first=rows.getBlob(4);
        int size=rows.getInt(5);
        if(first.length==size)return first;
        if(size<first.length)throw new IllegalStateException("invalid data length");
        byte[] all=java.util.Arrays.copyOf(first,size);
        int n=first.length;
        while(n<size) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            try(Cursor c=db.rawQuery("SELECT substr(body,?,65536) FROM msg WHERE rowid=?",
                                    new String[]{""+(n+1),""+id})) {
                if(!c.moveToNext())throw new IllegalStateException("missing data");
                byte[] chunk=c.getBlob(0);
                if(chunk.length==0 || chunk.length>size-n)throw new IllegalStateException("invalid chunk");
                System.arraycopy(chunk,0,all,n,chunk.length);
                n+=chunk.length;
            }
        }
        // The entire ciphertext, including the final tag, is verified by ArchiveCore.open().
        return all;
    }
    private interface RowSink { boolean accept(long id, String sid, String json) throws Exception; }
    /**
     * Keyset-scan short cursor windows. A writer can keep appending in WAL mode.
     * Capture time is used for dates only; rowid distinguishes same-millisecond rows
     * and also fixes the upper bound against later inserts with old timestamps.
     */
    private void scan(long upper,long since,long until,Set<String> requested,boolean desc,RowSink sink)
        throws Exception {
        if(since<0 || until<=since) throw new IllegalArgumentException("invalid date range");
        Set<String> selected=requested==null ? null : new HashSet<>(requested);
        if (upper<1 || (selected!=null && selected.isEmpty())) return;
        String only=selected!=null && selected.size()==1 ? selected.iterator().next() : null;
        final Vault v=vault();
        long low=0;
        while(upper>low) {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String[] args = only==null
                ? new String[]{""+low,""+upper,""+since,""+until}
                : new String[]{""+low,""+upper,""+since,""+until,only};
            Cursor c;
            if(only==null && desc) {
                c=db.rawQuery("SELECT rowid,sid,dk,at,substr(body,1,65536),length(body) FROM msg WHERE rowid>? AND rowid<=? AND at>=? AND at<? ORDER BY rowid DESC LIMIT 128",args);
            } else if(only==null) {
                c=db.rawQuery("SELECT rowid,sid,dk,at,substr(body,1,65536),length(body) FROM msg WHERE rowid>? AND rowid<=? AND at>=? AND at<? ORDER BY rowid ASC LIMIT 128",args);
            } else if(desc) {
                c=db.rawQuery("SELECT rowid,sid,dk,at,substr(body,1,65536),length(body) FROM msg WHERE rowid>? AND rowid<=? AND at>=? AND at<? AND sid=? ORDER BY rowid DESC LIMIT 128",args);
            } else {
                c=db.rawQuery("SELECT rowid,sid,dk,at,substr(body,1,65536),length(body) FROM msg WHERE rowid>? AND rowid<=? AND at>=? AND at<? AND sid=? ORDER BY rowid ASC LIMIT 128",args);
            }
            int fetched=0;
            try(Cursor rows=c) {
                while(rows.moveToNext()) {
                    if(Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    fetched++;
                    long id=rows.getLong(0);
                    if (desc) upper=id-1; else low=id;
                    String sid=rows.getString(1);
                    if(selected!=null && !selected.contains(sid))continue;
                    String clear=ArchiveCore.open(v.data,aad(sid,rows.getString(2),rows.getLong(3)),packed(rows,id));
                    if(!sink.accept(id,sid,clear))return;
                }
            }
            if(fetched<128)return;
        }
    }
    enum Direction {
        ALL, OWN, OWN_AND_POSSIBLE;
        boolean accepts(String direction){
            return this==ALL || "outgoing".equals(direction) ||
                (this==OWN_AND_POSSIBLE && "self_candidate".equals(direction));
        }
    }
    Page page(long upperInclusive,long sinceInclusive,long untilExclusive,Set<String> allowed,
              String keyword,int limit) throws Exception {
        return page(upperInclusive,sinceInclusive,untilExclusive,allowed,keyword,limit,Direction.ALL);
    }
    /** Local, authorized browsing only. 'next' is the inclusive upper bound for
     * the next request, zero on exhaustion. allowed==null means all partitions. */
    synchronized Page page(long upperInclusive,long sinceInclusive,long untilExclusive,Set<String> allowed,
                           String keyword,int limit,Direction direction) throws Exception {
        if(direction==null || limit<1 || limit>100 || keyword==null || keyword.length()>512)
            throw new IllegalArgumentException("invalid query");
        String q=keyword.trim();
        ArrayList<JSONObject> list=new ArrayList<>(limit);
        long[] next={0};
        int[] chars={0};
        scan(upperInclusive,sinceInclusive,untilExclusive,allowed,true,(id,sid,clear)->{
            JSONObject row=new JSONObject(clear);
            if(!direction.accepts(row.optString("direction","")))return true;
            if(!ArchiveCore.matches(q,row.optString("sender",""),row.optString("session",""),
                                   row.optString("text",""))) return true;
            if(list.size()==limit || (!list.isEmpty() && chars[0]+clear.length()>1024*1024)) {
                next[0]=id;
                return false;
            }
            chars[0]+=clear.length();
            list.add(row);
            return true;
        });
        return new Page(list,next[0]);
    }

    private static void validateExport(long upper,long since,long until,Set<String> allowed) {
        if(upper<1 || since<0 || until<=since || allowed==null || allowed.isEmpty())
            throw new IllegalArgumentException("empty selection or invalid range");
    }
    int export(Writer writer, long upperBound, long since, Set<String> allowed) throws Exception {
        return export(writer,upperBound,since,Long.MAX_VALUE,allowed);
    }
    synchronized int export(Writer writer,long upperBound,long since,long until,Set<String> allowed)
        throws Exception {
        validateExport(upperBound,since,until,allowed);
        ArchiveCore.Batch batch = new ArchiveCore.Batch(writer);
        scan(upperBound,since,until,allowed,false,(id,sid,clear)->{batch.add(clear);return true;});
        return batch.finish();
    }
    synchronized int exportZip(OutputStream out,long upperBound,long since,long until,Set<String> allowed)
        throws Exception {
        validateExport(upperBound,since,until,allowed);
        try(ArchiveCore.ZipParts parts=new ArchiveCore.ZipParts(out)) {
            scan(upperBound,since,until,allowed,false,(id,sid,clear)->{parts.add(sid,clear);return true;});
            return parts.finish();
        }
    }
    synchronized void erase() throws Exception {
        db.beginTransactionNonExclusive();
        try {
            db.execSQL("DELETE FROM msg");
            db.execSQL("DELETE FROM chat");
            FeedStore.clear(this);
            db.execSQL("DELETE FROM state");
            set("n",0); set("bytes",0);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        vault=null;
        Vault.wipeKeys(keySlot);
    }
}
