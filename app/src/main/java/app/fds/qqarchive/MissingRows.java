package app.fds.qqarchive;

import java.util.*;

/** One explicitly selected conversation. Never group by a display name across sessions. */
final class MissingRows {
    private static final class Tuple {
        final long second;
        final String sender, text;
        Tuple(long millis,String sender,String body){
            this.second=millis/1000; this.sender=sender; this.text=body.replace("\r\n","\n").replace('\r','\n');
        }
        @Override public int hashCode(){return Objects.hash(second,sender,text);}
        @Override public boolean equals(Object other){
            if(!(other instanceof Tuple))return false;
            Tuple x=(Tuple)other;
            return second==x.second && sender.equals(x.sender) && text.equals(x.text);
        }
    }
    private final Map<Tuple,Deque<Integer>> remaining=new HashMap<>();
    private final boolean[] matched;
    int hits;
    int unknown;
    MissingRows(List<Transcript.Row> input){
        if(input.isEmpty())throw new IllegalArgumentException("没有能导入的消息");
        matched=new boolean[input.size()];
        for(int i=0;i<input.size();i++){
            Transcript.Row r=input.get(i);
            if(r.time<=0||r.sender.trim().isEmpty())throw new IllegalArgumentException("缺少发送者或明确日期");
            remaining.computeIfAbsent(new Tuple(r.time,r.sender,r.text),key->new ArrayDeque<>()).add(i);
        }
    }
    void observe(long time,String sender,String body,String source,String quality){
        // No date inference based on postTime or capturedAt. Previews may be abbreviated.
        if(time<=0 || sender.trim().isEmpty() ||
           !("transcript".equals(source) || (("notification".equals(source)||"retained".equals(source)) &&
              ("structured".equals(quality) || "historic".equals(quality))))){
            unknown++;
            return;
        }
        Deque<Integer> bucket=remaining.get(new Tuple(time,sender,body));
        if(bucket!=null && !bucket.isEmpty()){ matched[bucket.removeFirst()]=true; hits++; }
    }
    int[] missing(){
        int[] indexes=new int[matched.length-hits]; int j=0;
        for(int i=0;i<matched.length;i++) if(!matched[i])indexes[j++]=i;
        return indexes;
    }
    static String asJson(Transcript.Row r,String sid,String label,String self,long at){
        boolean byMe=!self.isEmpty()&&r.sender.equals(self);
        return ArchiveCore.record(sid,label,r.sender,r.text,byMe?"outgoing":"unknown","transcript",
            r.inferredDay?"date_assigned":"dated",r.time,at,false);
    }
    static String readUtf8(java.io.InputStream stream)throws java.io.IOException {
        if(stream==null)throw new java.io.IOException("no document");
        java.nio.charset.CharsetDecoder decoder=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        StringBuilder text=new StringBuilder(); char[] part=new char[8192];
        try(java.io.Reader reader=new java.io.InputStreamReader(stream,decoder)){
            int n;
            while((n=reader.read(part))!=-1) {
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                if(text.length()+n>Transcript.MAX_CHARS)throw new IllegalArgumentException("文本过长，请按会话或日期拆分。");
                text.append(part,0,n);
            }
        }
        if(text.length()>0&&text.charAt(0)=='\ufeff')text.deleteCharAt(0);
        if(text.indexOf("\u0000")>=0)throw new IllegalArgumentException("请选择 UTF-8 纯文本，不支持 QQ 备份包。");
        return text.toString();
    }
}
