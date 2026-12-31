package app.fds.qqarchive;

import android.database.Cursor;
import android.net.Uri;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Single, explicit document binding. Its URI, label, sender alias, offset and digest
 * are sealed as one blob. File data and checkpoint advance in the same SQL transaction. */
final class FeedStore {
    private static final String AAD="file-feed/1";
    static void init(ArchiveDb d){
        d.db.execSQL("CREATE TABLE IF NOT EXISTS single_feed(id INTEGER PRIMARY KEY CHECK(id=1), body BLOB NOT NULL)");
    }
    static void clear(ArchiveDb d){
        d.db.execSQL("DELETE FROM single_feed");
        d.set("feedOn",0);
    }
    static final class Source {
        final String uri,sid,title,self,digest,zone;
        final boolean own;
        final int units,rows;
        final long scope,rev;
        Source(JSONObject v)throws Exception{
            uri=v.getString("uri");sid=v.getString("sid");title=v.getString("title");
            self=v.getString("me");digest=v.getString("digest");zone=v.getString("zone");
            units=Math.toIntExact(v.getLong("units"));rows=Math.toIntExact(v.getLong("rows"));
            scope=v.getLong("scope");rev=v.getLong("rev");own=v.getLong("own")==1;
        }
    }
    static Source read(ArchiveDb d)throws Exception{
        if(d.get("feedOn")!=1)return null;
        byte[] packed;
        try(Cursor c=d.db.rawQuery("SELECT body FROM single_feed WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("binding");
            packed=c.getBlob(0);
        }
        Source s=new Source(new JSONObject(ArchiveCore.open(d.vault().data,AAD,packed)));
        if(s.scope!=d.get("scope")||s.rev!=d.get("feedRev")||!"content".equals(Uri.parse(s.uri).getScheme()))
            throw new IllegalStateException("stale");
        return s;
    }

    static final class Update {
        private final Vault keys;
        private final long rev,scope;
        private final boolean first;
        private final byte[] config;
        private final ArchiveDb.SealedBatch batch;
        private final int count;
        Update(Vault v,long r,long part,boolean start,byte[] meta,ArchiveDb.SealedBatch data,int n){
            keys=v;rev=r;scope=part;first=start;config=meta;batch=data;count=n;
        }
    }

    static Update prepare(ArchiveDb d,Source old,AppendFeed page,long scope,Uri uri,
                          String self,boolean own)throws Exception{
        Vault v=d.vault();
        long rev=d.get("feedRev");
        if(scope!=d.get("scope")||old!=null&&(old.rev!=rev||scope!=old.scope||
            !old.zone.equals(page.doc.zone)||!old.title.equals(page.label)||!old.uri.equals(uri.toString())||
            !old.self.equals(self)||own!=old.own))throw new IllegalStateException("source changed");
        int skip=old==null?0:old.rows, size=page.doc.rows.size();
        if(size<skip||size==0||self.length()>160||page.doc.needsDay)throw new IllegalArgumentException();
        String id=old==null?ArchiveCore.token(v.index,"append-only/"+scope,UUID.randomUUID().toString()):old.sid;
        ArchiveDb.SealedBatch batch=null;
        if(size>skip){
            // Each position in the file is a distinct event, including same-second repeats.
            ArchiveDb.Draft plan=new ArchiveDb.Draft(id,page.label+"（文件）",self,scope,d.lastIn(id),page.doc,
                new MissingRows(page.doc.rows),v);
            boolean[] take=new boolean[size];Arrays.fill(take,skip,size,true);
            batch=d.prepare(plan,take,System.currentTimeMillis());
        }
        String config=new JSONObject().put("uri",uri.toString()).put("own",own?1:0).put("sid",id)
            .put("scope",scope).put("title",page.label).put("zone",page.doc.zone).put("me",self)
            .put("digest",page.digest).put("units",page.units).put("rows",size).put("rev",rev+1).toString();
        return new Update(v,rev,scope,old==null,ArchiveCore.seal(v.data,AAD,config),batch,size-skip);
    }
    static void save(ArchiveDb d,Update p,BooleanSupplier valid)throws Exception{
        d.db.beginTransactionNonExclusive();
        try{
            if(!valid.getAsBoolean()||d.get("feedRev")!=p.rev||d.get("scope")!=p.scope||
                d.get("feedOn")!=(p.first?0:1)||d.vault()!=p.keys)throw new IllegalStateException("stale");
            if(p.batch!=null&&d.commit(p.batch)!=p.count)throw new IllegalStateException("short merge");
            d.db.execSQL("INSERT OR REPLACE INTO single_feed(id,body) VALUES(1,?)",new Object[]{p.config});
            d.set("feedRev",p.rev+1);d.set("feedOn",1);d.set("feedError",0);
            d.set("feedTime",System.currentTimeMillis());d.set("feedRows",d.get("feedRows")+p.count);
            if(!valid.getAsBoolean())throw new IllegalStateException("cancelled");
            d.db.setTransactionSuccessful();
        }finally{d.db.endTransaction();}
    }
}
