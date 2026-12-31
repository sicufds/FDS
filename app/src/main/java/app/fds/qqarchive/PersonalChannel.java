package app.fds.qqarchive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * An in-process consumer for a future, explicitly authorized PERSONAL account API.
 * No QQ client, listener, transport, account discovery, login or bot is included.
 * Run on a worker. Network/IPC belongs outside the archive writer and SQL transaction.
 * Public app entry points cannot instantiate a grant or submit events.
 */
final class PersonalChannel {
    enum Kind { DIRECT, GROUP }
    enum Right { LIVE, HISTORY, SEND }
    enum Result { ACCEPTED, REJECTED, UNKNOWN, ALREADY_CLAIMED }
    static final class VerificationRequired extends Exception {}
    static final class Gap extends Exception {}
    static final class Conflict extends Exception {}
    interface DispatchGuard { void authorize() throws Exception; }
    static final int MAX_ROWS=128, MAX_CHARS=512*1024;
    private static String key(String value) {
        if(value==null || !value.matches("[A-Za-z0-9_.:@+=/-]{1,256}"))
            throw new IllegalArgumentException("Invalid opaque ID");
        return value;
    }
    private static String label(String s) {
        if(s==null || s.trim().isEmpty() || s.length()>160 ||
           s.matches("(?s).*[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069].*"))
            throw new IllegalArgumentException("Invalid display name");
        return s;
    }
    static final class Chat {
        final Kind kind;
        final String id, name;
        Chat(Kind kind, String peerOrGroup, String display) {
            if(kind==null)throw new IllegalArgumentException();
            this.kind=kind; id=key(peerOrGroup); name=label(display);
        }
        boolean same(Chat b){return b!=null && b.kind==kind && id.equals(b.id);}
    }
    static final class Event {
        final String account,id,author,nickname,body;
        final Chat chat;
        final long sentAt;
        Event(String account, Chat chat, String messageId, String author,
              String nickname, String body, long timeMillis) {
            this.account=key(account);this.chat=chat;this.id=key(messageId);
            this.author=key(author);this.nickname=label(nickname);
            if(chat==null || body==null || body.trim().isEmpty() || body.length()>65536 ||
                timeMillis<=0 || timeMillis>253402300799999L)
                throw new IllegalArgumentException("Malformed message");
            this.body=body;sentAt=timeMillis;
        }
        String json(String sid, Chat target, Right path, long at) {
            boolean own=author.equals(account);
            return ArchiveCore.record(sid,target.name,own?"我":nickname,body,own?"outgoing":"incoming",
                "personal_source",path==Right.HISTORY?"history":"live",sentAt,at,true);
        }
    }
    // Positions are source-specific monotonic offsets within ONE stream, never message IDs or timestamps.
    static final class Page {
        final String account;
        final Chat chat;
        final Right path;
        final long from,next;
        final boolean continuous,more,muted;
        final List<Event> events;
        Page(String account,Chat chat,Right path,long from,long next,boolean continuous,
             boolean more,boolean muted,List<Event> input) {
            if(chat==null||path==null||path==Right.SEND||from<0||next<from||
               input==null||input.size()>MAX_ROWS || (next==from && (more||!input.isEmpty())))
                throw new IllegalArgumentException("Invalid page");
            this.account=key(account);this.chat=chat;this.path=path;
            this.from=from;this.next=next;this.continuous=continuous;
            this.more=more;this.muted=muted;
            ArrayList<Event> copy=new ArrayList<>();
            int chars=0;
            for(Event row:input){
                if(row==null||copy.size()>=MAX_ROWS||(chars+=row.body.length())>MAX_CHARS||
                   !account.equals(row.account)||!chat.same(row.chat)||
                   (chat.kind==Kind.DIRECT && !row.author.equals(account) && !row.author.equals(chat.id)))
                    throw new IllegalArgumentException("Event does not belong to this page");
                copy.add(row);
            }
            events=Collections.unmodifiableList(copy);
        }
    }
    static final class Report {
        int added,own,duplicate,muted,filtered;
        final boolean more;
        Report(boolean more){this.more=more;}
    }
    // This immutable object must be the same object reviewed and approved by the owner.
    static final class Draft {
        final UUID request;
        final String account,text;
        final Chat chat;
        private final PersonalChannel link;
        private Draft(PersonalChannel link,UUID request,String account,Chat chat,String text) {
            this.link=link;
            if(request==null||chat==null||!Outgoing.safe(text))throw new IllegalArgumentException();
            this.request=request;this.account=key(account);this.chat=chat;this.text=text;
        }
    }
    Draft draft(UUID request, Chat room, String text)throws Exception {
        if(room==null)throw new IllegalArgumentException();
        check(room,Right.SEND);
        return new Draft(this,request,account,room,text);
    }
    interface Authority {
        // Local checks only. Include current host policy, session, account and explicit per-chat grant.
        boolean permitted(String source,String account,Chat chat,Right right);
        // Consume a fresh single-use owner confirmation binding all fields, including the request ID.
        boolean consume(Draft exact);
    }
    interface Source {
        // Never accepts a robot identity. Throw VerificationRequired on any challenge.
        String personalAccount() throws Exception;
        Page read(String account,Chat chat,Right right,long after,int maximum) throws Exception;
        // Serialize the final guard with logout/revocation. In that same operation check
        // the account, call guard.authorize() once just before dispatch and never retry.
        // Never hold the DB transaction or a network lock across a user confirmation.
        Result submit(Draft request, DispatchGuard guard) throws Exception;
    }
    private final ArchiveDb d;
    private final Source port;
    private final Authority auth;
    private final Vault keys;
    private final String origin,account;
    private final long scope,lease;
    private volatile boolean stopped;
    private static final String LEASE="personal.lease";

    PersonalChannel(ArchiveDb db,String source,String expected,Source port,Authority auth)throws Exception{
        if(db==null||port==null||auth==null)throw new SecurityException("No personal source");
        origin=key(source);account=key(expected);
        this.port=port;this.auth=auth;d=db;
        if(!account.equals(port.personalAccount()))throw new SecurityException("Account changed");
        synchronized(d){
            keys=d.vault();
            d.db.beginTransactionNonExclusive();
            try{
                scope=d.get("scope");
                lease=Math.addExact(d.get(LEASE),1);
                d.set(LEASE,lease);
                d.db.setTransactionSuccessful();
            }finally{d.db.endTransaction();}
        }
    }
    // Separate local-preview permission. No use of SEND, notification or AI-account consent.
    interface PreviewConsent { boolean permits(String source,String account,Chat room); }
    interface PreviewClock { long wall(); long elapsed(); }
    private static final class Watch {
        final Chat room;
        final PreviewConsent permit;
        final PreviewClock clock;
        final String key;
        final ReplyWindow window;
        boolean usedHistory;
        Watch(Chat room,PreviewConsent permit,PreviewClock clock,String key){
            this.room=room;this.permit=permit;this.clock=clock;this.key=key;
            window=new ReplyWindow(key);
            window.enable(clock.wall(),clock.elapsed());
        }
    }
    // A single time marker per authorized direct room, partitioned by opaque archive key.
    // No new message text or identifiers are written, even for filtered owner rows.
    private static String ownerStamp(String key){return "personal.ownerAt."+key;}
    private volatile Watch watch;
    void stopPreview(){Watch old=watch;watch=null;if(old!=null)old.window.close();}
    void close(){stopped=true;stopPreview();}
    // Preview only. Caller must explicitly establish a fresh grant after any disconnect.
    void watchDirect(Chat room,PreviewConsent permission,PreviewClock clock)throws Exception{
        if(room==null||room.kind!=Kind.DIRECT||permission==null||clock==null)throw new SecurityException();
        try {verify(room,Right.LIVE);} catch(VerificationRequired need){close();throw need;}
        synchronized(d){
            stopPreview();
            String key=sid(room);
            if(!permission.permits(origin,account,room)||d.mutedNow(key))throw new SecurityException();
            check(room,Right.LIVE);
            Watch next=new Watch(room,permission,clock,key);
            long previous=d.get(ownerStamp(key));
            if(previous!=0)next.window.ownerAt(previous,clock.wall(),clock.elapsed());
            if(next.window.state()==ReplyWindow.State.OFF)throw new SecurityException("Invalid time");
            watch=next;
            if(stopped)stopPreview();
        }
    }
    private boolean validPreview(Watch target){
        if(target==null||target!=watch||target.window.state()==ReplyWindow.State.OFF)return false;
        try{
            check(target.room,Right.LIVE);
            if(target.usedHistory)check(target.room,Right.HISTORY);
            if(!d.mutedNow(target.key)&&target.permit.permits(origin,account,target.room)&&target==watch&&!stopped)
                return true;
        }catch(Exception invalid){}
        target.window.close();
        return false;
    }
    ReplyWindow.Task beginPreview()throws Exception{
        Watch w=watch;if(w==null)return null;
        try {verify(w.room,Right.LIVE);}catch(Exception failed){w.window.close();throw failed;}
        synchronized(d){
            if(!validPreview(w))return null;
            return w.window.begin(w.clock.wall(),w.clock.elapsed());
        }
    }
    String finishPreview(ReplyWindow.Task result,String candidate)throws Exception{
        Watch w=watch;if(w==null)return "";
        synchronized(d){
            if(w!=watch||!w.window.pending(result))return "";
            try{check(w.room,Right.LIVE);}catch(Exception failed){w.window.close();throw failed;}
            if(!validPreview(w))return "";
        }
        // Reconcile one LIVE page after model work. No DB lock across I/O and no retry.
        // A missing event cannot be recovered if the source itself omits it from this page.
        // sync invalidates preview on an error, a gap or a verification requirement.
        if(sync(w.room,Right.LIVE).more)return "";
        synchronized(d){
            if(!validPreview(w)||!w.window.pending(result))return "";
            return w.window.finish(result,candidate,w.clock.wall(),w.clock.elapsed(),true);
        }
    }
    private void afterCommit(Watch w,Page p,List<Event> inserted,boolean blocked,long ownerTime) {
        if(w==null||!w.room.same(p.chat)||!validPreview(w))return;
        if(blocked){w.window.close();return;}
        if(p.path==Right.HISTORY&&!inserted.isEmpty())w.usedHistory=true;
        long wall=w.clock.wall(),tick=w.clock.elapsed();
        if(ownerTime!=0)w.window.ownerAt(ownerTime,wall,tick);
        if(p.path==Right.LIVE&&p.more)w.window.uncertain(wall,tick);
        for(Event e:inserted) {
            w.window.accept(w.key,e.id,e.author.equals(account)?ReplyWindow.Side.OWNER:ReplyWindow.Side.PEER,
                e.body,e.sentAt,p.path==Right.HISTORY,wall,tick);
        }
        if(p.path==Right.LIVE&&!p.more)w.window.caughtUp(wall,tick);
    }
    boolean paused(){return stopped;}
    private void check(Chat chat,Right right)throws Exception{
        if(stopped||Thread.currentThread().isInterrupted()||d.get(LEASE)!=lease||
           d.get("scope")!=scope||d.vault()!=keys){
            close();throw new SecurityException("Session expired");
        }
        if(!auth.permitted(origin,account,chat,right)||stopped)throw new SecurityException("Not granted");
    }
    private void verify(Chat chat,Right right)throws Exception {
        check(chat,right);
        if(!account.equals(port.personalAccount())) {
            close();throw new SecurityException("Account changed");
        }
        check(chat,right);
    }
    private String sid(Chat room)throws Exception {
        return ArchiveCore.token(keys.index,"personal.v1/"+scope,
            origin+"\0"+account+"\0"+room.kind.name()+"\0"+room.id);
    }
    private static String progress(String sid,Right path) {return "personal."+path.name()+"."+sid;}

    // Pull a bounded page on a live event or a history request. Two independent cursors,
    // a shared ID index. No spin on an empty page, no jump across a reported gap.
    Report sync(Chat room,Right path)throws Exception {
        if(room==null||path==null||path==Right.SEND)throw new IllegalArgumentException();
        try{
            verify(room,path);
            String sid=sid(room),cursor=progress(sid,path);
            long start=d.get(cursor);
            Page page=port.read(account,room,path,start,MAX_ROWS);
            verify(room,path);
            if(page==null||page.path!=path||!account.equals(page.account)||!room.same(page.chat)){
                close();throw new SecurityException("Unbound page");
            }
            if(!page.continuous||page.from!=start)throw new Gap();
            return merge(room,page,sid,cursor);
        }catch(VerificationRequired need){close();throw need;}
        catch(Exception failure){stopPreview();throw failure;}
    }
    private Report merge(Chat room,Page p,String sid,String cursor)throws Exception {
        Report r=new Report(p.more);
        long now=System.currentTimeMillis();
        synchronized(d){
            Watch w=watch;
            boolean watching=w!=null&&w.room.same(room);
            List<Event> inserted=new ArrayList<>();
            boolean blocked=false;
            long ownerTime=0;
            d.db.beginTransactionNonExclusive();
            try{
                check(room,p.path);
                if(d.get(cursor)!=p.from)throw new Gap();
                blocked=p.muted||d.mutedNow(sid);
                boolean muted=blocked&&d.get("includeMuted")!=1;
                boolean trackOwner=watching&&!blocked&&validPreview(w);
                for(Event row:p.events){
                    if(muted){r.muted++;continue;}
                    if(trackOwner&&row.author.equals(account)){
                        if(row.sentAt>w.clock.wall())throw new Gap();
                        ownerTime=Math.max(ownerTime,row.sentAt);
                    }
                    if(Transcript.sensitive(row.body,true)||Transcript.sensitive(row.nickname,false)||
                       Transcript.sensitive(room.name,false)){
                        if(watching&&!row.author.equals(account)&&
                           (p.path==Right.LIVE||w.window.overlaps(row.sentAt)))blocked=true;
                        r.filtered++;continue;
                    }
                    String dk=ArchiveCore.token(keys.index,"personal.record/"+sid,row.id);
                    String proof="personal.match."+ArchiveCore.token(keys.index,"match/"+dk,
                        row.author+"\0"+row.sentAt+"\0"+row.body);
                    if(d.alreadyStored(dk)){
                        if(d.get(proof)!=1)throw new Conflict();
                        r.duplicate++;continue;
                    }
                    d.set(proof,1);
                    d.insert(keys,sid,dk,now,row.json(sid,room,p.path,now),room.name,true,scope);
                    if(watching)inserted.add(row);
                    r.added++;
                    if(row.author.equals(account))r.own++;
                }
                // Marker and progress commit or roll back together. Only retain a useful
                // timestamp, including the lookback for delayed peers inside a past hold.
                if(ownerTime>0 && validPreview(w) &&
                   w.clock.wall()-ownerTime<=ReplyWindow.HOLD+ReplyWindow.MAX_AGE &&
                   d.get(ownerStamp(sid))<ownerTime)d.set(ownerStamp(sid),ownerTime);
                d.set(cursor,p.next);
                check(room,p.path);
                d.db.setTransactionSuccessful();
            }finally{d.db.endTransaction();}
            // Commit succeeded. No model or untrusted I/O under this lock.
            if(watching){
                try {afterCommit(w,p,inserted,blocked,ownerTime);}
                catch(RuntimeException fail){w.window.close();}
            }
        }
        return r;
    }
    // Reserve BEFORE the external side effect. A crash or timeout leaves an unresolved claim.
    // Send results have no archival authority. Only an observed event is an authored row.
    Result submit(Draft draft)throws Exception{
        if(draft==null||draft.link!=this||!account.equals(draft.account))throw new SecurityException("Wrong sender");
        try{
            verify(draft.chat,Right.SEND);
            String marker="personal.sent."+ArchiveCore.token(keys.index,"personal.request",draft.request.toString());
            if(d.get(marker)!=0)return Result.ALREADY_CLAIMED;
            if(!auth.consume(draft))throw new SecurityException("No bound approval");
            synchronized(d){
                d.db.beginTransactionNonExclusive();
                try{
                    check(draft.chat,Right.SEND);
                    if(d.get(marker)!=0)return Result.ALREADY_CLAIMED;
                    d.set(marker,1);
                    d.db.setTransactionSuccessful();
                }finally{d.db.endTransaction();}
            }
            verify(draft.chat,Right.SEND);
            try{
                java.util.concurrent.atomic.AtomicBoolean dispatched=new java.util.concurrent.atomic.AtomicBoolean();
                Result result=port.submit(draft,()->{
                    check(draft.chat,Right.SEND);
                    if(!dispatched.compareAndSet(false,true))throw new SecurityException("Duplicate dispatch");
                });
                return !dispatched.get()||result==null?Result.UNKNOWN:result;
            }catch(VerificationRequired need){throw need;}
            catch(InterruptedException stop){Thread.currentThread().interrupt();return Result.UNKNOWN;}
            catch(Exception uncertain){return Result.UNKNOWN;}
        }catch(VerificationRequired need){close();throw need;}
    }
}
