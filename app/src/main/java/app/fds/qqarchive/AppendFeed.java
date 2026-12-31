package app.fds.qqarchive;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Snapshot check for one owner-selected, append-only CSV. No file or network access.
 * The caller must decode UTF-8 strictly and retain the same BOM policy on each read.
 * A checkpoint detects replacement of previously observed content. It does not
 * authenticate the writer. Persist the returned checkpoint only after a successful
 * import, in the same transaction. Reconcile doc.rows against the chosen chat. */
final class AppendFeed {
    private static final String HEADER="会话,发送者,时间,正文\n";
    private static final String HEX="0123456789abcdef";

    final Transcript.Result doc;
    final int units;
    final String digest;
    final boolean unchanged;
    final String label;

    private AppendFeed(Transcript.Result doc,int units,String digest,boolean unchanged){
        this.doc=doc;
        this.units=units;
        this.digest=digest;
        this.unchanged=unchanged;
        this.label=doc.sourceLabel;
    }

    /** oldUnits counts UTF-16 code units in the exact decoded string, not UTF-8 bytes.
     * The only initial checkpoint is (0, ""). A partial write is retried later, never
     * joined to a different snapshot or acknowledged as a complete record. */
    static AppendFeed inspect(String text,int oldUnits,String oldDigest){
        if(text==null||text.isEmpty()||text.length()>Transcript.MAX_CHARS)
            throw new IllegalArgumentException("文件为空或超出可导入的大小。");
        if(oldUnits<0||oldUnits>text.length()||oldDigest==null||
            (oldUnits==0?!oldDigest.isEmpty():oldDigest.length()!=64||text.charAt(oldUnits-1)!='\n'))
            throw new IllegalArgumentException("旧位置无效或文件已缩短。");
        int start=text.charAt(0)=='\ufeff'?1:0;
        if(!text.startsWith(HEADER,start)||text.indexOf('\ufeff',start)>=0)
            throw new IllegalArgumentException("追加文件须以「会话,发送者,时间,正文」开头。");
        if(!text.endsWith("\n")||text.indexOf('\r')>=0)
            throw new IllegalArgumentException("请以 LF 换行并等待末条消息写入完成。");
        if(Thread.currentThread().isInterrupted())throw new IllegalArgumentException("检查已取消。");
        boolean same=oldUnits==text.length();
        if(oldUnits>0&&!sha256(text.substring(0,oldUnits)).equals(oldDigest))
            throw new IllegalArgumentException("文件原有部分已改写，未导入。");
        Transcript.Result doc=Transcript.parse(text,"",oldUnits);
        if(doc.rows.isEmpty()||doc.needsDay||doc.sourceLabel.isEmpty())
            throw new IllegalArgumentException("文件中没有可导入的完整消息。");
        return new AppendFeed(doc,text.length(),same?oldDigest:sha256(text),same);
    }

    private static String sha256(String text){
        try {
            byte[] data=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder(64);
            for(byte b:data)result.append(HEX.charAt((b&255)>>>4)).append(HEX.charAt(b&15));
            return result.toString();
        } catch(NoSuchAlgorithmException unavailable){
            throw new IllegalStateException("缺少 SHA-256。",unavailable);
        }
    }
}
