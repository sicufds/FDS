package app.fds.qqarchive;

import java.util.UUID;

/**
 * One user-initiated handoff. No polling, implicit "sent" transition or automatic retry.
 * No draft is serialized. A confirmation records only the owner's statement.
 */
final class Outgoing {
    private enum Stage { EMPTY, OPENING, AWAY, REVIEW, SAVING }
    private Stage stage=Stage.EMPTY;
    private String text="",nonce="";
    private long partition;
    private Confirmation saving;
    static final class Confirmation {
        final String body,nonce;
        final long scope;
        private Confirmation(String body,String nonce,long part){
            this.body=body;this.nonce=nonce;scope=part;
        }
        String json(String id,String label,long recorded){
            if(recorded<=0)throw new IllegalArgumentException();
            return ArchiveCore.record(id,label,"我",body,"outgoing","owner_share","user_confirmed",0,recorded,false);
        }
    }

    static boolean safe(String value){
        if(value==null||value.trim().isEmpty()||value.length()>8192||
                value.matches("(?s).*[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F\\u202A-\\u202E\\u2066-\\u2069].*"))
            return false;
        boolean visible=false;
        for(int i=0;i<value.length();){
            int c=value.codePointAt(i);i+=Character.charCount(c);
            if(c>=0xd800&&c<=0xdfff)return false;
            if(!Character.isWhitespace(c)&&!Character.isSpaceChar(c)&&Character.getType(c)!=Character.FORMAT)
                visible=true;
        }
        return visible&&!Transcript.sensitive(value,true);
    }
    synchronized boolean begin(String body,long part){
        if(stage!=Stage.EMPTY||!safe(body)||part<0)return false;
        nonce=UUID.randomUUID().toString();partition=part;text=body;stage=Stage.OPENING;
        return true;
    }
    synchronized void left(){if(stage==Stage.OPENING)stage=Stage.AWAY;}
    synchronized boolean resumed(){
        if(stage!=Stage.AWAY)return false;
        stage=Stage.REVIEW;return true;
    }
    synchronized boolean pending(){return stage!=Stage.EMPTY;}
    synchronized boolean waiting(){return stage==Stage.OPENING||stage==Stage.AWAY;}
    synchronized boolean canReview(){return stage==Stage.REVIEW;}
    synchronized String reviewText(){return canReview()?text:"";}
    synchronized Confirmation confirm(long part,String actuallySent){
        if(!canReview()||part!=partition||!safe(actuallySent))return null;
        stage=Stage.SAVING;
        saving=new Confirmation(actuallySent,nonce,part);
        return saving;
    }
    synchronized boolean valid(Confirmation c){
        return c!=null&&saving==c&&stage==Stage.SAVING&&c.scope==partition&&nonce.equals(c.nonce);
    }
    synchronized void finished(Confirmation c,boolean saved){
        if(!valid(c))return;
        if(saved)clear();else{stage=Stage.REVIEW;text=c.body;saving=null;}
    }
    synchronized void clear(){
        stage=Stage.EMPTY;text="";nonce="";partition=-1;saving=null;
    }
}
