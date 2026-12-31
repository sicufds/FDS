package app.fds.qqarchive;

import android.app.Notification;
import android.app.Notification.MessagingStyle.Message;
import android.app.Person;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** API 30+. No IPC, media reads or logging. A Sample is evidence from a notification only. */
public final class QqParser {
    private QqParser() {}
    private static final String QQ = "com.tencent.mobileqq";
    private static final int SKIP = Notification.FLAG_GROUP_SUMMARY |
            Notification.FLAG_FOREGROUND_SERVICE | Notification.FLAG_ONGOING_EVENT;
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Z}\\s\\p{Cf}]+");
    // Classification uses a compatibility-normalized copy. Store the original message unchanged.
    private static final Pattern SENSITIVE = Pattern.compile(
            "验证码|校验码|动态码|短信码|安全码|授权码|支付码|密码|口令|登[录陆](?:码|验证|确认|保护)|" +
            "安全验证|安全中心|账号异常|异地登[录陆]|二次验证|一次性代码|" +
            "(?<![a-z])(?:o[ ._-]*t[ ._-]*p|password|passcode|(?:verification|security|login|auth|2fa|mfa)" +
            "[ ._-]*code|one[ ._-]*time[ ._-]*(?:code|password|pin|passcode))(?![a-z])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_CODE = Pattern.compile("[0-9]{4,8}");
    // Keep an ordinary sentence containing these words, but do not follow a redaction
    // placeholder into another representation of the same notification.
    private static final Pattern REDACTED = Pattern.compile(
            "(?:(?:(?:你|您)?(?:有|收到)(?:了)?(?:一条)?(?:敏感)?(?:消息|通知)[,，:：]?)?" +
            "(?:(?:敏感)?(?:消息|通知)?(?:内容|详情)?(?:已隐藏|不可见)|已隐藏(?:敏感)?(?:消息|通知)?(?:内容|详情)?)" +
            "(?:[，,]?请?解锁(?:后)?查看(?:详情|消息|内容)?)?|" +
            "请?解锁(?:后)?查看(?:详情|消息|内容)?|sensitivenotificationcontenthidden|contenthidden)[.!！。]?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HIDDEN = Pattern.compile(
            "(?:\\[QQ\\]|QQ)?(?:你|您)?(?:有|收到|收到来自.{1,60}的)?了?" +
            "(?:\\d+[个位](?:联系人|好友|群|群聊)(?:发来|发来的)?)?" +
            "(?:一|[0-9]+\\+?)?条?(?:QQ)?(?:新|未读)?群?消息[!！。]?|newmessage",
            Pattern.CASE_INSENSITIVE);
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public static final class Sample {
        public final String sessionId, session, sender, text, direction, source, quality, dedupKey;
        public final long time, capturedAt;
        public final boolean reliableSession;
        private Sample(String sessionId, String session, String sender, String text, String direction,
                       String quality, String dedupKey, long time, long capturedAt, boolean reliable) {
            this.sessionId = sessionId;
            this.session = session;
            this.sender = sender;
            this.text = text;
            this.direction = direction;
            this.source = "notification";
            this.quality = quality;
            this.dedupKey = dedupKey;
            this.time = time;
            this.capturedAt = capturedAt;
            this.reliableSession = reliable;
        }
    }

    /** Ordinary opt-in alone never enables historic context. */
    public static List<Sample> parse(StatusBarNotification sbn, long observedAt) {
        return parse(sbn, observedAt, Long.MAX_VALUE);
    }

    /**
     * Caller independently enforces opt-in, app policy and the recording start time.
     * historicSince is the later of recording and context opt-in times, inclusive.
     * Long.MAX_VALUE or a nonpositive value disables only the historic supplement.
     * Run off the main thread. Never use undated RemoteInput history as a sent record.
     */
    @SuppressWarnings("deprecation") // API 30 compatibility for Bundle accessors
    public static List<Sample> parse(StatusBarNotification sbn, long observedAt, long historicSince) {
        try {
            if (sbn == null || !QQ.equals(sbn.getPackageName())) return Collections.emptyList();
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null || (n.flags & SKIP) != 0 ||
                    n.visibility == Notification.VISIBILITY_SECRET ||
                    (n.category != null && !n.category.isEmpty() &&
                            !Notification.CATEGORY_MESSAGE.equals(n.category))) return Collections.emptyList();

            Bundle e = n.extras;
            String title = label(e.getCharSequence(Notification.EXTRA_TITLE));
            String conversation = label(e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
            if (sensitive(title) || sensitive(conversation) || redacted(title) || redacted(conversation))
                return Collections.emptyList();
            CharSequence shown = e.getCharSequence(Notification.EXTRA_TEXT);
            if (shown != null && redacted(shown.toString())) return Collections.emptyList();
            String display = conversation.isEmpty() ? title : conversation;
            String shortcut = label(n.getShortcutId());
            boolean reliable = !shortcut.isEmpty();
            String uid = Integer.toString(sbn.getUid());
            String key = sbn.getKey();
            // A shortcut is app supplied, not proof of QQ identity. Other groups are provisional.
            boolean unnamed = display.isEmpty() || display.equalsIgnoreCase("QQ") || hidden(display);
            boolean anonymous = !reliable && unnamed;
            String sessionId = reliable ? hash("shortcut", QQ, uid, shortcut) :
                    hash("provisional", QQ, uid, key, display);
            if (unnamed) display = "未识别会话";

            Parcelable[] data = e.getParcelableArray(Notification.EXTRA_MESSAGES);
            Parcelable[] context = historicData(e, shown, historicSince, sbn.getPostTime(), observedAt);
            boolean current = data != null && data.length > 0;
            Collector rows = new Collector(sessionId, display, key, anonymous, reliable,
                    sbn.getPostTime(), observedAt);
            if (!current) {
                // A context bundle is supplemental. It does not replace a separate new preview.
                // Do not fall back to a preview if actual current messages were rejected.
                rows.preview = previewBody(e, shown, anonymous && n.category == null);
            }
            if (current || context != null) {
                Parcelable own = e.getParcelable(Notification.EXTRA_MESSAGING_PERSON);
                String ownKey = own instanceof Person ? label(((Person) own).getKey()) : "";
                // Per-array ordinals allow exact overlap without collapsing genuine repeats.
                if (context != null) rows.append(context, ownKey, true, historicSince);
                if (current) rows.append(data, ownKey, false, 0);
            }
            return rows.finish();
        } catch (RuntimeException badPayload) {
            // Untrusted parcel data may be malformed. Never log or retry via a broader reader.
            return Collections.emptyList();
        }
    }

    // A field may be empty or redacted. This diagnostic is not a message count.
    // 0 = not inspected, 1 = no field, 2 = history key present.
    static int contextStatus(StatusBarNotification item, long since, long observed){
        if(since<=0 || since==Long.MAX_VALUE || item==null)return 0;
        try{
            if(!QQ.equals(item.getPackageName()) || item.getPostTime()<since || item.getPostTime()>observed)return 0;
            Notification n=item.getNotification();
            if(n==null || n.extras==null || (n.flags&SKIP)!=0 || n.visibility==Notification.VISIBILITY_SECRET ||
               (n.category!=null&&!n.category.isEmpty()&&!Notification.CATEGORY_MESSAGE.equals(n.category)))return 0;
            return n.extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES)?2:1;
        }catch(RuntimeException malformed){return 0;}
    }

    /** Historic messages are optional contextual bundles on this one notification.
     * No extraction from redacted/summary previews or a future/old notification. */
    @SuppressWarnings("deprecation")
    private static Parcelable[] historicData(Bundle extras, CharSequence shown, long since,
                                              long postedAt, long observedAt) {
        if (since <= 0 || since == Long.MAX_VALUE || postedAt < since || postedAt > observedAt)
            return null;
        try {
            Parcelable[] items = extras.getParcelableArray(Notification.EXTRA_HISTORIC_MESSAGES);
            if (items == null || items.length == 0) return null;
            if (blockedPreview(shown) || blockedPreview(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)))
                return null;
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) {
                for (CharSequence line : lines) if (blockedPreview(line)) return null;
            }
            return items;
        } catch (RuntimeException malformedContext) {
            return null; // Optional history must not break the current array.
        }
    }

    private static boolean blockedPreview(CharSequence text) {
        return text != null && text.length() != 0 && content(text).isEmpty();
    }

    private static String previewBody(Bundle e, CharSequence shown, boolean ambiguous) {
        try {
            if (ambiguous) return "";
            CharSequence[] lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 1) return "";
            CharSequence expanded = e.getCharSequence(Notification.EXTRA_BIG_TEXT);
            String condensed = content(shown);
            if (shown != null && shown.length() > 0 && condensed.isEmpty()) return "";
            CharSequence line = lines != null && lines.length == 1 ? lines[0] : null;
            String single = content(line);
            if (line != null && line.length() > 0 && single.isEmpty()) return "";
            String fallback = !condensed.isEmpty() ? condensed : single;
            return expanded != null && expanded.length() > 0 ? content(expanded) : fallback;
        } catch (RuntimeException malformedPreview) {
            return "";
        }
    }

    private static String comparison(CharSequence s) {
        return INVISIBLE.matcher(Normalizer.normalize(s.toString(), Normalizer.Form.NFKC)).replaceAll("");
    }

    // Only compare renderings, never infer a sender by splitting ordinary prose.
    private static boolean repeats(String preview, CharSequence raw) {
        if (raw == null || raw.length() == 0) return false;
        String old = comparison(raw);
        if (old.isEmpty()) return false;
        if (preview.equals(old) || preview.endsWith(":" + old)) return true;
        if (preview.endsWith("...") && preview.length() > 3) {
            String prefix = preview.substring(0, preview.length() - 3);
            int separator = prefix.indexOf(':');
            return old.startsWith(prefix) || (separator > 0 && separator < prefix.length() - 1 &&
                    old.startsWith(prefix.substring(separator + 1)));
        }
        return false;
    }

    private static final class Collector {
        final String sessionId, display, key, posted;
        final boolean anonymous, reliable;
        final long postedAt, observedAt;
        final Map<String, Sample> samples = new LinkedHashMap<>();
        String preview = "";

        Collector(String sessionId, String display, String key, boolean anonymous, boolean reliable,
                  long postedAt, long observedAt) {
            this.sessionId = sessionId;
            this.display = display;
            this.key = key;
            this.anonymous = anonymous;
            this.reliable = reliable;
            this.postedAt = postedAt;
            this.observedAt = observedAt;
            this.posted = Long.toString(postedAt);
        }

        void append(Parcelable[] items, String ownKey, boolean historic, long since) {
            Map<String, Integer> counts = new HashMap<>();
            String rendered = preview.isEmpty() ? "" : comparison(preview);
            for (Parcelable item : items) {
                if (!(item instanceof Bundle)) continue;
                try {
                    List<Message> decoded = Message.getMessagesFromBundleArray(new Parcelable[]{item});
                    if (decoded.isEmpty()) continue;
                    Message message = decoded.get(0);
                    if (message == null) continue;
                    // Compare even an ineligible item's text to avoid reimporting it as a preview.
                    // Never substitute notification time for an absent historical timestamp.
                    if (!preview.isEmpty() && repeats(rendered, message.getText())) preview = "";
                    long when = Math.max(0L, message.getTimestamp());
                    if (historic && (when < since || when > postedAt)) continue;
                    String body = content(message.getText());
                    if (body.isEmpty()) continue;
                    Person person = message.getSenderPerson();
                    String senderKey = person == null ? "" : label(person.getKey());
                    String sender = person == null ? "" : label(person.getName());
                    if (sensitive(sender) || redacted(sender)) continue;
                    boolean self = person == null || (!ownKey.isEmpty() && ownKey.equals(senderKey));
                    String direction = self ? "self_candidate" : "incoming";
                    String group = anonymous ? hash(sessionId, when > 0 ? Long.toString(when) : posted) : sessionId;
                    String base = hash("structured", group, direction,
                            senderKey.isEmpty() ? "name" : "key",
                            senderKey.isEmpty() ? sender : senderKey, body,
                            Long.toString(when), when == 0 ? key : "", when == 0 ? posted : "");
                    int ordinal = counts.getOrDefault(base, 0);
                    counts.put(base, ordinal + 1);
                    String dedupKey = hash(base, Integer.toString(ordinal));
                    // Primary evidence wins, with the same keys used in v0.2.
                    if (!historic) samples.remove(dedupKey);
                    samples.put(dedupKey, new Sample(group, display, sender, body, direction,
                            historic ? "historic" : "structured", dedupKey, when, observedAt, reliable));
                } catch (RuntimeException malformedItem) {
                    // A corrupt item must not destroy valid siblings. Never log the payload.
                }
            }
        }

        List<Sample> finish() {
            List<Sample> result = new ArrayList<>(samples.values());
            if (!preview.isEmpty()) {
                String group = anonymous ? hash(sessionId, posted) : sessionId;
                result.add(new Sample(group, display, "", preview, "unknown", "preview",
                        hash("preview", group, key, posted, preview), 0L, observedAt, reliable));
            }
            return result;
        }
    }

    private static String label(CharSequence value) {
        if (value == null) return "";
        String s = value.toString().trim();
        return INVISIBLE.matcher(s).matches() ? "" : s;
    }

    private static boolean sensitive(String value) {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        return sensitive(normalized, INVISIBLE.matcher(normalized).replaceAll(""));
    }

    private static boolean sensitive(String normalized, String compact) {
        return SENSITIVE.matcher(normalized).find() ||
                (!normalized.equals(compact) && SENSITIVE.matcher(compact).find());
    }

    private static boolean redacted(String value) {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        return REDACTED.matcher(INVISIBLE.matcher(normalized).replaceAll("")).matches();
    }

    private static boolean hidden(String value) {
        return HIDDEN.matcher(INVISIBLE.matcher(value).replaceAll("")).matches();
    }

    private static String content(CharSequence value) {
        if (value == null || value.length() == 0) return "";
        String s = value.toString();
        String normalized = Normalizer.normalize(s, Normalizer.Form.NFKC);
        String compact = INVISIBLE.matcher(normalized).replaceAll("");
        if (s.trim().isEmpty() || compact.isEmpty() || sensitive(normalized, compact) ||
                REDACTED.matcher(compact).matches() || HIDDEN.matcher(compact).matches()) return "";
        // A bare code has no safe contextual disambiguation; never expose it as a preview.
        return BARE_CODE.matcher(compact.replace("-", "")).matches() ? "" : s;
    }

    // Length-framed fields avoid delimiter collisions. Digests are identifiers, not encryption.
    private static String hash(String... fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] bytes = (field == null ? "" : field).getBytes(StandardCharsets.UTF_8);
                for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (bytes.length >>> shift));
                digest.update(bytes);
            }
            byte[] result = digest.digest();
            char[] hex = new char[result.length * 2];
            int i = 0;
            for (byte b : result) {
                hex[i++] = HEX[(b & 255) >>> 4];
                hex[i++] = HEX[b & 15];
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException unsupported) {
            throw new IllegalStateException(unsupported);
        }
    }
}
