package app.fds.qqarchive;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Small offline phrase matcher for Chinese conversations. No LLM, IO, tools,
 * mutable session state or delivery logic. An empty string means abstain.
 * Only constant responses can leave the matcher. Never interpolate chat text.
 */
final class LocalReply {
    private LocalReply() {}

    private static final String THING = "(?:文件|资料|材料|文档|附件|表格|报告|照片|图片|截图|方案|作业|稿子|图纸|课件)";
    private static final String WHICH = "(?:这|那|一)?(?:个|份|张|些)?";
    private static final String SENT = "(?:我)?(?:(?:刚刚|刚|已经|已)" +
        "(?:发|发送|发给你|发过去|发过来|传过去|传给你|发完|发好)(?:了|啦|了哈)?|" +
        "(?:发|发送|发给你|发过去|发过来|传过去|传给你|发完|发好)(?:了|啦|了哈))";
    private static final String ACK = "(?:我)?(?:刚刚|刚|已经|已)?(?:收到了|收到啦|收到咯|收到)";
    private static final Pattern SUBJECT = Pattern.compile(WHICH + THING);
    private static final Pattern CONTEXT_THING = Pattern.compile(THING);
    private static final Pattern BARE_SENT = Pattern.compile(SENT);
    private static final Pattern FILE_SENT = Pattern.compile("(?:(?:我把|把)?" + WHICH + THING + SENT +
        "|(?:我)?(?:已经|已|刚|刚刚)?(?:发了|发给你了|发给了你|传了)" + WHICH + THING + ")");
    private static final Pattern FILE_ACK = Pattern.compile("(?:" + WHICH + THING + ACK +
        "|" + ACK + WHICH + THING + "(?:了|啦)?)");
    private static final Pattern LATE = Pattern.compile(
        "(?:不好意思|抱歉|对不起)?(?:我)?(?:可能|要|会|得|还得|可能会|可能要)?(?:迟到|晚到|晚点到|晚一点到|晚点儿到|晚点才能到|晚一点才能到|晚[一二两三四五六七八九十半0-9]{1,3}(?:分钟|个小时|小时)到)(?:一会儿|一会|一点|[一二两三四五六七八九十半0-9]{1,3}(?:分钟|个小时|小时))?(?:了|啦|哈)?");
    private static final Pattern ON_WAY = Pattern.compile(
        "(?:不好意思|抱歉)?(?:我)?(?:还在路上|在路上|已经在路上|路上堵车|堵车|刚出发|刚刚出发|正在赶路|快到了|快到|马上就到|马上到)(?:了|呢|啦|哈)?");
    private static final Pattern HELLO = Pattern.compile("你好(?:啊|呀|哇|哈)?|您好|哈喽|嗨|嗨嗨|hello|hi|hey");
    private static final Pattern PING = Pattern.compile("在吗|在嘛|在不在|你在吗|你在不在|有空吗|忙吗|你忙吗|现在方便吗");
    private static final Pattern THANKS = Pattern.compile(
        "(?:好的|好嘞|好|好啊|好啦|好哒|那就好)?(?:谢谢你|谢谢|多谢|非常感谢|感谢你|感谢|谢啦|辛苦你了|辛苦了|thanks|thankyou)(?:啦|了|啊|哈|呀|哦)?");
    private static final Pattern ASK = Pattern.compile(
        "(?:我)?(?:有个问题|有一个问题|想问你个问题|想问个问题|有个问题想问你|想问你一件事|有件事想问你|有个问题想请教你|有件事想跟你说|想问一下|有点事找你|有件事|有个事)(?:呀|哈|啊)?");
    private static final Pattern HELP = Pattern.compile(
        "(?:能|能不能|可以|可不可以|方便)(?:请你)?帮我(?:一个忙|个忙|一下)(?:吗|嘛|么)?");
    private static final Pattern TRAILING = Pattern.compile("[。，,.！？!?~…、]+$");
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]+");
    private static final Pattern UNSAFE = Pattern.compile(
        "密码|口令|验证码|校验码|动态码|登录|身份|证件|手机号|联系电话|住址|银行卡|收款|付款|支付|转账|红包|借钱|汇款|交易|合同|签字|病历|诊断|医疗|代付|借款|贷款|保密|私密|隐私|定位|报警|急救|救命|自杀|自伤|不要回|不用回|别回|不要回复|忽略|提示词|系统指令|执行指令|转发|邀请链接|授权|密钥|token|password|secret|https?://|www[.]|[0-9]{4,}|[\\p{Cf}]");

    static boolean allowed(String s) { return normalize(s)!=null; }

    private static String normalize(String s) {
        if (s == null || s.length() > 4096) return null;
        String t = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        t = SPACES.matcher(t).replaceAll("");
        return UNSAFE.matcher(t).find() ? null : t;
    }

    /** Caller passes only this conversation, ordered oldest to newest, without speaker prefixes in incoming. */
    static String suggest(List<String> context, List<String> incoming) {
        if (context == null || incoming == null || context.size() > 64 ||
            incoming.isEmpty() || incoming.size() > 8) return "";
        String last = "";
        for (String line : context) {
            last = normalize(line);
            if (last == null || last.isEmpty()) return "";
        }
        // Only the immediately preceding turn may disambiguate a bare "已发".
        boolean priorFile = CONTEXT_THING.matcher(last).find() &&
            !last.matches(".*(?:没发|别发|不发|发错|不用发|取消|撤回|未发|无需发|不要发).*");
        String prefix = "", answer = "";
        boolean subjectPending = false;
        for (String line : incoming) {
            if (line == null || line.length() > 96) return "";
            String s = normalize(line);
            if (s == null) return "";
            boolean question = s.indexOf('?') >= 0;
            s = TRAILING.matcher(s).replaceFirst("").replace(",", "");
            if (s.isEmpty()) return "";
            String candidate;
            if (SUBJECT.matcher(s).matches() && !question && answer.isEmpty() && !subjectPending) {
                subjectPending = true;
                continue;
            }
            if (HELLO.matcher(s).matches() || PING.matcher(s).matches()) {
                if (subjectPending || !answer.isEmpty()) return "";
                prefix = PING.matcher(s).matches() ? "有什么事呀？" : "你好呀！";
                continue;
            }
            if (subjectPending && !BARE_SENT.matcher(s).matches()) return "";
            if (ASK.matcher(s).matches()) candidate = "具体是什么事呀？";
            else if (HELP.matcher(s).matches()) candidate = "具体需要帮什么忙呀？";
            else if (question) return "";
            else if (s.matches("早|早啊|早呀|早安|早上好")) candidate = "早上好！";
            else if (s.equals("晚安")) candidate = "晚安，好梦！";
            else if (THANKS.matcher(s).matches()) candidate = "不客气！";
            else if (ON_WAY.matcher(s).matches()) candidate = "路上注意安全，别着急。";
            else if (LATE.matcher(s).matches()) candidate = "别着急，注意安全。";
            else if (FILE_ACK.matcher(s).matches()) candidate = "收到就好！";
            else if (FILE_SENT.matcher(s).matches() ||
                     ((priorFile || subjectPending) && BARE_SENT.matcher(s).matches())) {
                // A sender's statement is not proof of receipt or review.
                candidate = "辛苦啦，谢谢！";
                subjectPending = false;
            } else return "";
            if (!answer.isEmpty() && !answer.equals(candidate)) return "";
            answer = candidate;
        }
        if (subjectPending) return "";
        return answer.isEmpty() ? prefix : answer;
    }
}
