package app.fds.qqarchive;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses owner-selected plain text only. Preview the result and confirm it before writing.
 * A display name, including any numeric suffix, is not proof of identity or direction.
 * No I/O, clock access, clipboard access, logging or account discovery. */
public final class Transcript {
    private Transcript() {}
    public static final int MAX_CHARS=2*1024*1024, MAX_ROWS=10000, MAX_BODY=128*1024, MAX_SENDER=160;
    private static final String SPACE="[ \\t\\u3000\\u00a0]+";
    private static final String DATE="(?:[0-9]{4}[-./][0-9]{1,2}[-./][0-9]{1,2}|[0-9]{4}年[0-9]{1,2}月[0-9]{1,2}日)";
    private static final String CLOCK="[0-9]{1,2}:[0-9]{2}:[0-9]{2}";
    private static final Pattern TIME_FIRST=Pattern.compile("("+DATE+")"+SPACE+"("+CLOCK+")"+SPACE+"(.+)");
    private static final Pattern NAME_FIRST=Pattern.compile("(.+?)"+SPACE+"(?:("+DATE+")"+SPACE+")?("+CLOCK+")");
    private static final Pattern CELL_TIME=Pattern.compile("(?:("+DATE+")[T \\t]+)?("+CLOCK+")");
    private static final Pattern MILLIS=Pattern.compile("[0-9]{12,13}");
    private static final Pattern DATE_ONLY=Pattern.compile(DATE+"|"+CLOCK+"|今天|昨天|前天|昨日|今日");
    private static final Pattern UNCLEAR_DAY=Pattern.compile(".*"+SPACE+"(?:[0-9]{1,4}[-./][0-9./-]+|今天|昨天|前天|昨日|今日)");
    private static final Pattern DAY_INPUT=Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("HH:mm:ss",Locale.ROOT);
    private static final Pattern BLANK=Pattern.compile("[\\p{Z}\\s\\p{Cf}]*");
    private static final Pattern UNSAFE_DISPLAY=Pattern.compile("[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]");
    private static final Pattern SECRET=Pattern.compile(
        "验证码|校验码|动态码|短信码|安全码|授权码|支付码|激活码|密码|口令|认证码|登[录陆](?:码|验证|确认|保护)|"+
        "安全验证|安全中心|账号异常|异地登[录陆]|二次验证|一次性代码|password|passwd|passcode|"+
        "(?:verification|security|login|auth|2fa|mfa)code|onetime(?:code|pin|passcode)|"+
        "(?<![a-z])(?:otp|pin)(?![a-z])|(?:otp|pin|code)[0-9]{4,8}");
    private static final Pattern OTP=Pattern.compile("(?<![a-z])(?:o[ ._-]*t[ ._-]*p|pin)(?![a-z])");
    private static final Pattern NUMERIC_CODE=Pattern.compile("\\p{Nd}{4,8}");
    private static final Pattern BARE_CODE=Pattern.compile("(?m)^[\\p{Z}\\t\\p{Cf}.-]*(?:\\p{Nd}[\\p{Z}\\t\\p{Cf}.-]*){4,8}$");
    private static final Pattern NOISE=Pattern.compile("[\\p{Z}\\s\\p{Cf}\\p{P}\\p{S}]+");
    private static final Pattern DIVIDER=Pattern.compile("={6,}");
    private static final Pattern PREFACE=Pattern.compile("消息记录[（(]此消息记录为文本格式[，,]不支持重新导入[)）]");
    private static final Pattern GROUP=Pattern.compile("消息分组[:：].+");
    private static final Pattern TARGET=Pattern.compile("消息对象[:：].+");

    public static final class Row {
        public final String sender, text, clock, day;
        /** Milliseconds in the device zone at parsing time. Zero denotes a missing date. */
        public final long time;
        /** True if the header omitted its own date, even if a base date is later supplied. */
        public final boolean inferredDay;
        private Row(Header h,String body,LocalDate resolved,ZoneId zone) {
            sender=h.name;
            text=body;
            clock=TIME.format(h.clock);
            inferredDay=h.date==null;
            day=resolved==null ? "" : resolved.toString();
            if(h.millis>0){time=h.millis;return;}
            if(resolved==null){time=0;return;}
            LocalDateTime local=LocalDateTime.of(resolved,h.clock);
            List<ZoneOffset> offsets=zone.getRules().getValidOffsets(local);
            if(offsets.size()!=1)
                throw bad("本机时区下有不存在或重复的时刻，请核对时区或单独补录。");
            time=local.toInstant(offsets.get(0)).toEpochMilli();
            if(time<=0)throw bad("记录时间超出可保存范围。");
        }
    }

    public static final class Result {
        public final List<Row> rows;
        public final int skippedSensitive,skippedIncomplete;
        public final boolean needsDay, crossesMidnight;
        public final String zone,sourceLabel;
        private Result(Batch b) {
            rows=Collections.unmodifiableList(b.rows);
            skippedSensitive=b.skipped;
            skippedIncomplete=b.incomplete;
            sourceLabel=b.label;
            needsDay=b.needsDay;
            crossesMidnight=b.crossed;
            zone=b.zone.getId();
        }
        /** Bounded excerpts for a local preview. The records themselves retain full text. */
        public String preview() {
            StringBuilder s=new StringBuilder("原文识别出 ").append(rows.size()).append(" 条，已跳过疑似敏感记录 ")
                .append(skippedSensitive).append(" 条。时区 ").append(zone);
            if(!sourceLabel.isEmpty())s.append("\n原文会话「").append(excerpt(sourceLabel,80)).append("」，请与目标会话核对。");
            if(skippedIncomplete>0)s.append("\n另有 ").append(skippedIncomplete).append(" 条预览或信息不全，已跳过。");
            if(needsDay)s.append("\n缺少日期，请填写第一条记录的日期后重新预览。");
            if(crossesMidnight)s.append("\n记录跨日，请核对日期和顺序。");
            int n=rows.size();
            for(int i=0;i<n;i++) {
                if(i==3 && n>4){s.append("\n… 省略 ").append(n-4).append(" 条预览");i=n-1;}
                Row row=rows.get(i);
                s.append("\n\n").append(row.day.isEmpty()?"日期待填":row.day);
                if(row.inferredDay && !row.day.isEmpty())s.append("（补）");
                s.append(" ").append(row.clock).append("  ").append(excerpt(row.sender,80))
                 .append("\n").append(excerpt(row.text,140));
            }
            return s.toString();
        }
        private static String excerpt(String raw,int cap) {
            int end=Math.min(raw.length(),cap);
            if(end>0 && Character.isHighSurrogate(raw.charAt(end-1)))end--;
            String part=raw.substring(0,end).replace('\n','↵');
            return UNSAFE_DISPLAY.matcher(part).replaceAll(" ")+(end<raw.length()?"…":"");
        }
    }

    private static final class Header {
        final String name;
        final LocalDate date;
        final LocalTime clock;
        final long millis;
        private static String senderName(String sender){
            String n=sender.trim();
            if(BLANK.matcher(n).matches() || n.length()>MAX_SENDER || DATE_ONLY.matcher(n).matches())
                throw bad("发言人名称缺失、过长或与日期混淆，请检查标题。");
            return n;
        }
        Header(String sender,String day,String at) {
            name=senderName(sender);
            millis=0;
            if(day==null && UNCLEAR_DAY.matcher(name).matches())
                throw bad("日期格式不明确，请补全年月日后重试。");
            date=day==null?null:date(day);
            int i=at.indexOf(':');
            clock=LocalTime.of(Integer.parseInt(at.substring(0,i)),
                Integer.parseInt(at.substring(i+1,i+3)),Integer.parseInt(at.substring(i+4)));
        }
        Header(String sender,long epoch,ZoneId zone){
            name=senderName(sender);
            millis=epoch;
            LocalDateTime local=LocalDateTime.ofInstant(Instant.ofEpochMilli(epoch),zone);
            date=local.toLocalDate();
            clock=local.toLocalTime();
        }
    }
    private static Header header(String line) {
        // Bound all header matching. Preserve indented or long prose as body text.
        if(line.length()>MAX_SENDER+64 || line.indexOf(':')<0 || line.isEmpty()
                || Character.isWhitespace(line.charAt(0)))return null;
        String t=line.trim();
        Matcher m=TIME_FIRST.matcher(t);
        if(m.matches())return new Header(m.group(3),m.group(1),m.group(2));
        m=NAME_FIRST.matcher(t);
        if(m.matches())return new Header(m.group(1),m.group(2),m.group(3));
        return null;
    }
    private static LocalDate date(String s) {
        if(s.indexOf('年')<0 && s.lastIndexOf(s.charAt(4))==4)
            throw bad("日期分隔符不一致，请检查年月日。");
        String[] parts=s.replace('年','-').replace('月','-').replace("日","")
            .replace('/','-').replace('.','-').split("-");
        LocalDate d=LocalDate.of(Integer.parseInt(parts[0]),Integer.parseInt(parts[1]),Integer.parseInt(parts[2]));
        if(d.getYear()<1970)throw bad("日期超出可保存范围。");
        return d;
    }
    static boolean sensitive(String raw,boolean body) {
        String normal=Normalizer.normalize(raw,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        String compact=NOISE.matcher(normal).replaceAll("");
        return SECRET.matcher(compact).find() || OTP.matcher(normal).find()
            || (body && (NUMERIC_CODE.matcher(compact).matches() || BARE_CODE.matcher(normal).find()));
    }

    private static final class Batch {
        final List<Row> rows=new ArrayList<>();
        final ZoneId zone=ZoneId.systemDefault();
        LocalDate day;
        LocalTime previous;
        int skipped,incomplete;
        String label="";
        boolean crossed,needsDay;
        Batch(LocalDate start){day=start;}
        void accept(Header h,String body) {
            if(rows.size()+skipped+incomplete>=MAX_ROWS)throw bad("一次最多解析 10000 条，请分批处理。");
            if(body.length()>MAX_BODY)throw bad("单条记录超过 131072 个字符，请分段补录。");
            if(BLANK.matcher(body).matches())throw bad("有标题缺少正文，请核对分段。");
            if(h.date!=null) {
                if(previous!=null && day!=null && !day.equals(h.date))crossed=true;
                day=h.date;
            } else if(previous!=null && h.clock.isBefore(previous)) {
                if(previous.getHour()<18 || h.clock.getHour()>=6)
                    throw bad("无日期的记录出现时间倒序，请按日期分批导入。");
                crossed=true;
                if(day!=null) {
                    day=day.plusDays(1);
                    if(day.getYear()>9999)throw bad("记录日期超出范围。");
                }
            }
            // Even a filtered header can establish that midnight was crossed.
            previous=h.clock;
            if(sensitive(h.name,false) || sensitive(body,true)){skipped++;return;}
            Row row=new Row(h,body,day,zone);
            rows.add(row);
            if(row.time==0)needsDay=true;
        }
    }

    /**
     * Single conversation only. Decode CSV as fields, never via synthetic TXT headers.
     * A quoted body can contain valid-looking QQ headers, commas, quotes and line breaks.
     * For archive exports use the message epoch only, never the capture or display time.
     */
    private static final class Csv {
        private static final List<String> EXPORT=Arrays.asList("会话标识","会话","发送者","消息时间（本地）",
            "毫秒时间戳","方向","正文","来源","质量","采集时间（本地）");
        private final String raw;
        private int pos;
        Csv(String raw,int pos){this.raw=raw;this.pos=pos;}
        static boolean looksLikeTable(String text,int pos){
            while(pos<text.length() && Character.isWhitespace(text.charAt(pos)))pos++;
            int end=text.indexOf('\n',pos);
            if(end<0)end=text.length();
            if(end-pos>512)return false;
            String first=text.substring(pos,end);
            if(first.indexOf(',')<0)return false;
            if(first.length()<=MAX_SENDER+64 && first.indexOf(':')>=0 &&
                (TIME_FIRST.matcher(first.trim()).matches()||NAME_FIRST.matcher(first.trim()).matches()))return false;
            for(String field:first.split(",")){
                String key=field.trim().replace("\"","");
                if(key.equals("会话")||key.equalsIgnoreCase("session"))return true;
            }
            return false;
        }
        private List<String> record(){
            while(pos<raw.length() && raw.charAt(pos)=='\n')pos++;
            if(pos>=raw.length())return null;
            if(Thread.currentThread().isInterrupted())throw bad("解析已取消。");
            List<String> cells=new ArrayList<>(10);
            while(true){
                if(cells.size()>=10)throw bad("表格列数过多，请检查表头和引号。");
                StringBuilder value=new StringBuilder();
                boolean quoted=pos<raw.length() && raw.charAt(pos)=='"';
                if(quoted)pos++;
                while(pos<raw.length()){
                    char c=raw.charAt(pos);
                    if(!quoted && (c==','||c=='\n'))break;
                    pos++;
                    if(c=='"'){
                        if(!quoted)throw bad("表格的引号用法不正确。");
                        if(pos>=raw.length()||raw.charAt(pos)!='"'){quoted=false;break;}
                        pos++;
                    }
                    if(value.length()>=MAX_BODY)throw bad("表格单元格过长，请分段补录。");
                    value.append(c);
                }
                if(quoted)throw bad("表格引号未闭合，请检查原文。");
                cells.add(value.toString());
                if(pos==raw.length())return cells;
                char delimiter=raw.charAt(pos++);
                if(delimiter=='\n')return cells;
                if(delimiter!=',')throw bad("表格引号后应为逗号或换行。");
            }
        }
        Result parse(Batch b,int appendCheckpoint){
            boolean append=appendCheckpoint>=0,atBoundary=appendCheckpoint<=0;
            while(pos<raw.length()&&Character.isWhitespace(raw.charAt(pos)))pos++;
            List<String> fields=record();
            boolean archive=EXPORT.equals(fields);
            int session=-1,id=-1,from=-1,when=-1,body=-1;
            boolean requireMillis=archive;
            if(archive){id=0;session=1;from=2;when=4;body=6;}
            else{
                for(int i=0;i<fields.size();i++){
                    String key=fields.get(i).trim().toLowerCase(Locale.ROOT);
                    if(session<0&&("会话".equals(key)||"session".equals(key)))session=i;
                    else if(id<0&&("会话标识".equals(key)||"sessionid".equals(key)))id=i;
                    else if(from<0&&("发送者".equals(key)||"发送人".equals(key)||"sender".equals(key)))from=i;
                    else if(when<0&&("时间".equals(key)||"发送时间".equals(key)||"time".equals(key)
                        ||"毫秒时间戳".equals(key))){when=i;requireMillis="毫秒时间戳".equals(key);}
                    else if(body<0&&("正文".equals(key)||"内容".equals(key)||"text".equals(key)))body=i;
                    else throw bad("表格列名重复或无法识别，请用「会话,发送者,时间,正文」表头。");
                }
                if(session<0||from<0||when<0||body<0)throw bad("表格必须含会话、发送者、时间和正文四列。");
            }
            String identity=null;
            List<String> row;
            int count=0;
            while(pos<raw.length()){
                if(append&&raw.charAt(pos)=='\n')throw bad("追加文件不能有空白记录。");
                row=record();
                if(row==null)break;
                if(++count>MAX_ROWS)throw bad("一次最多解析 10000 条，请分批处理。");
                if(row.size()!=fields.size())throw bad("表格行列数与表头不符，请检查逗号和引号。");
                String label=row.get(session),key=id<0?label:row.get(id);
                if(label.length()>256||key.length()>512||BLANK.matcher(label).matches()||BLANK.matcher(key).matches()
                    ||UNSAFE_DISPLAY.matcher(label).find()||UNSAFE_DISPLAY.matcher(key).find()||sensitive(label,false))
                    throw bad("表格会话名称或标识无效，请核对后重试。");
                if(identity==null){identity=key;b.label=label;}
                else if(!identity.equals(key)||!b.label.equals(label))
                    throw bad("检测到多个会话，请按会话标识和名称拆分文件。");
                String sender=row.get(from),time=row.get(when).trim(),text=row.get(body);
                if(archive&&(sender.trim().isEmpty()||time.isEmpty()||BLANK.matcher(text).matches()
                    ||"preview".equals(row.get(8))||"manual".equals(row.get(8)))){
                    b.incomplete++;continue;
                }
                if(UNSAFE_DISPLAY.matcher(sender).find()||time.length()>48)
                    throw bad("表格发送者或时间无效，请检查原文。");
                Header h;
                if(!append&&MILLIS.matcher(time).matches()&&time.charAt(0)!='0')
                    h=new Header(sender,Long.parseLong(time),b.zone);
                else{
                    Matcher m=CELL_TIME.matcher(time);
                    if(requireMillis||!m.matches())throw bad("消息时间应精确到秒，或使用毫秒时间戳。");
                    if(append&&(m.group(1)==null||!time.equals(row.get(when))))
                        throw bad("追加文件每条消息都需完整日期和时分秒。");
                    h=new Header(sender,m.group(1),m.group(2));
                }
                b.accept(h,text);
                // A quoted body can contain LF. Only a parsed record may end a checkpoint.
                if(pos==appendCheckpoint&&!b.rows.isEmpty())atBoundary=true;
            }
            if(count==0)throw bad("表格中没有消息行。");
            if(!atBoundary)throw bad("旧位置未落在有效的完整记录末尾。");
            return new Result(b);
        }
    }

    /** baseDay is the date of the first undated header at the start of the batch.
     * An explicit date in the source always takes precedence. No guessed "today".
     * Empty baseDay enables an incomplete preview only, check Result.needsDay.
     * Throws an exception without private text for malformed or unrecognized input. */
    public static Result parse(String raw,String baseDay) {
        return parse(raw,baseDay,-1);
    }
    /** A nonnegative checkpoint is used by AppendFeed after the exact file header
     * and LF-only line endings have been checked, so offsets must remain unchanged. */
    static Result parse(String raw,String baseDay,int appendCheckpoint) {
        if(raw==null || raw.isEmpty())throw bad("请先选择或粘贴聊天文字。");
        if(raw.length()>MAX_CHARS)throw bad("文本超过 2097152 个字符，请分批导入。");
        String initial=baseDay==null?"":baseDay.trim();
        if(!initial.isEmpty() && !DAY_INPUT.matcher(initial).matches())
            throw bad("首日请填写为 yyyy-MM-dd，例如 2024-05-01。");
        validateText(raw);
        try {
            Batch b=new Batch(initial.isEmpty()?null:date(initial));
            String text=raw.replace("\r\n","\n").replace('\r','\n');
            int pos=text.startsWith("\ufeff")?1:0, start=0;
            if(appendCheckpoint>=0||Csv.looksLikeTable(text,pos))return new Csv(text,pos).parse(b,appendCheckpoint);
            Header current=null;
            boolean preface=false,object=false,divider=false;
            while(pos<text.length()) {
                if(Thread.currentThread().isInterrupted())throw bad("解析已取消。");
                int end=text.indexOf('\n',pos);
                if(end<0)end=text.length();
                String line=text.substring(pos,end);
                Header next=header(line);
                if(next!=null) {
                    if(current!=null)b.accept(current,body(text,start,pos,true));
                    else if(preface && !object)throw bad("旧版记录缺少消息对象，请只选择一个会话。");
                    current=next;
                    start=end<text.length()?end+1:end;
                } else if(current==null && !line.trim().isEmpty()) {
                    String meta=line.trim();
                    if(!preface && PREFACE.matcher(meta).matches())preface=true;
                    else if(preface && !object && TARGET.matcher(meta).matches())object=true;
                    else if(!preface || !(DIVIDER.matcher(meta).matches() || (!object && GROUP.matcher(meta).matches())))
                        throw bad("开头无法识别，请选择一个会话。每条需有单独一行发言人和时分秒，下行放正文。");
                } else if(current!=null && (PREFACE.matcher(line).matches()
                    || ((preface||divider) && (TARGET.matcher(line).matches() || GROUP.matcher(line).matches()))))
                    throw bad("检测到多个会话，请按消息对象分开导入。");
                if(!line.trim().isEmpty())divider=DIVIDER.matcher(line.trim()).matches();
                pos=end+1;
            }
            if(current==null)throw bad("未识别出聊天标题，未导入。");
            b.accept(current,body(text,start,text.length(),false));
            return new Result(b);
        } catch(DateTimeException | NumberFormatException badDate) {
            throw bad("日期或时刻无效，请核对记录和首日。");
        }
    }

    private static String body(String text,int from,int end,boolean beforeHeader) {
        // Ignore one line terminator and the optional empty separator before a header.
        if(end>from && text.charAt(end-1)=='\n')end--;
        if(beforeHeader && end>from && text.charAt(end-1)=='\n')end--;
        return text.substring(from,end);
    }
    private static void validateText(String raw) {
        for(int i=0;i<raw.length();i++) {
            char c=raw.charAt(i);
            if(c=='\0' || c=='\ufffd' || Character.isLowSurrogate(c) ||
                (Character.isHighSurrogate(c) && (++i==raw.length() || !Character.isLowSurrogate(raw.charAt(i)))))
                throw bad("检测到非文本或编码错误，请改用 UTF-8 纯文本。");
        }
    }
    private static IllegalArgumentException bad(String message){return new IllegalArgumentException(message);}
}
