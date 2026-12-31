package app.fds.qqarchive;

import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An explicit, bounded look at still-retained notifications. No listener or polling here.
 * Caller checks owner permission, profile, package and account scope for every run. */
final class RetainedInbox {
    static final int LIMIT=2048, UNITS=1024*1024;
    private final long floor,now;
    private final Map<String,QqParser.Sample> items=new LinkedHashMap<>();
    private int units;
    int notifications;
    boolean truncated;
    RetainedInbox(long floor,long now){
        if(floor<=0||floor>now)throw new IllegalArgumentException("invalid range");
        this.floor=floor;this.now=now;
    }
    void add(StatusBarNotification sbn){
        if(sbn==null||truncated)return;
        long posted=sbn.getPostTime();
        if(posted<floor||posted>now||!"com.tencent.mobileqq".equals(sbn.getPackageName()))return;
        notifications++;
        for(QqParser.Sample m:QqParser.parse(sbn,now,floor)){
            if(!inRange(m,floor,now)||m.time>posted)continue;
            QqParser.Sample existing=items.get(m.dedupKey);
            if(existing!=null){
                if("historic".equals(existing.quality)&&"structured".equals(m.quality))items.put(m.dedupKey,m);
                continue;
            }
            int size=m.text.length()+m.session.length()+m.sender.length();
            if(items.size()>=LIMIT||size>UNITS-units){truncated=true;break;}
            items.put(m.dedupKey,m);
            units+=size;
        }
    }
    static boolean inRange(QqParser.Sample m,long first,long until){
        return m!=null&&first>0&&m.time>=first&&m.time<=until&&m.capturedAt==until&&
            "notification".equals(m.source)&&("structured".equals(m.quality)||"historic".equals(m.quality));
    }
    List<QqParser.Sample> rows(){
        List<QqParser.Sample> out=new ArrayList<>(items.values());
        out.sort(Comparator.comparingLong((QqParser.Sample x)->x.time));
        return out;
    }
}
