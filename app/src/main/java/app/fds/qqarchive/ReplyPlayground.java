package app.fds.qqarchive;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Interactive, strictly offline test page. This class has no QQ transport or message export. */
public final class ReplyPlayground {
    public interface LocalModel { String predict(String system,String text) throws Exception; }
    private static final AtomicBoolean working=new AtomicBoolean();
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private ReplyPlayground(){}
    public static AlertDialog show(Context c,String readiness,LocalModel model){
        LinearLayout form=new LinearLayout(c);form.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(18*c.getResources().getDisplayMetrics().density);form.setPadding(p,p,p,p);
        ScrollView scroll=new ScrollView(c);scroll.addView(form);
        TextView help=new TextView(c);
        help.setText(readiness);
        form.addView(help);
        Spinner choices=new Spinner(c);
        choices.setAdapter(new ArrayAdapter<String>(c,android.R.layout.simple_spinner_dropdown_item,ReplyCases.NAMES));
        form.addView(choices);
        Button basic=new Button(c);basic.setText("回放所选案例 · 本地规则");form.addView(basic);
        Button ai=new Button(c);ai.setText("用当前本地模型试跑");form.addView(ai);
        TextView output=new TextView(c);output.setTextSize(16);output.setPadding(0,p,0,p);form.addView(output);
        AlertDialog dlg=new AlertDialog.Builder(c).setTitle("个人 QQ 接入检查").setView(scroll)
            .setNegativeButton("关闭",null).create();
        if(dlg.getWindow()!=null)dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dlg.show();
        Handler ui=new Handler(Looper.getMainLooper());
        basic.setFilterTouchesWhenObscured(true);ai.setFilterTouchesWhenObscured(true);
        Runnable runRules=()->{
            try {output.setText(render(ReplyCases.play(Math.max(0,choices.getSelectedItemPosition()),null),false));}
            catch(Exception e){output.setText("案例运行失败，未发送。");}
        };
        basic.setOnClickListener(v->runRules.run());
        ai.setOnClickListener(v->{
            if(!working.compareAndSet(false,true)){output.setText("本地模型正在试跑，请稍后再试。");return;}
            int n=Math.max(0,choices.getSelectedItemPosition());
            choices.setEnabled(false);basic.setEnabled(false);ai.setEnabled(false);
            output.setText("正在本机处理虚构示例…");
            java.lang.ref.WeakReference<AlertDialog> target=new java.lang.ref.WeakReference<>(dlg);
            java.lang.ref.WeakReference<Spinner> selection=new java.lang.ref.WeakReference<>(choices);
            java.lang.ref.WeakReference<Button> runButton=new java.lang.ref.WeakReference<>(ai);
            java.lang.ref.WeakReference<Button> simple=new java.lang.ref.WeakReference<>(basic);
            java.lang.ref.WeakReference<TextView> result=new java.lang.ref.WeakReference<>(output);
            worker.execute(()->{
                String status;
                try {
                    ReplyCases.Run r=ReplyCases.play(n,model::predict);
                    status=render(r,true);
                }catch(Exception | LinkageError e){
                    status="本地模型暂不可用或角色已更换。请核对本地模型插件与模型选择。未使用云端或自动切换到规则。";
                }finally{working.set(false);}
                final String message=status;
                ui.post(()->{
                    AlertDialog active=target.get();
                    Spinner spinner=selection.get();
                    Button rules=simple.get(),local=runButton.get();
                    TextView text=result.get();
                    if(active==null||!active.isShowing()||spinner==null||rules==null||local==null||text==null)return;
                    spinner.setEnabled(true);rules.setEnabled(true);local.setEnabled(true);text.setText(message);
                });
            });
        });
        runRules.run();
        return dlg;
    }
    private static String render(ReplyCases.Run r,boolean ai){
        return ReplyCases.NAMES[r.index]+" · "+(!r.invoked?"无需生成":ai?"本地模型":"短句规则")+
            "\n"+ReplyCases.DESC[r.index]+"\n\n"+r.transcript()+"\n"+
            (r.reply.isEmpty()?"本轮不回复":"候选文字  "+r.reply)+"\n"+r.reason+"\n未发送";
    }
}
