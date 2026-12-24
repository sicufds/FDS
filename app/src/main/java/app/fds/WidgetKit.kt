package app.fds

/**
 * 1.9.262 小部件预装的通用底子：好看的默认样式 + 一个很小的画图函数。
 * AI 不用每次从零写样式和画图逻辑，代码更短、更省 token；能画什么不受限制。不联网、不碰手机。
 */
object WidgetKit {
    private const val CSS = """
:root{color-scheme:light dark;--fg:#1d1b2e;--bg:#fff;--muted:#6b6880;--line:#e3e0ee;--accent:#5b4bd6;--card:#f6f4fc}
@media (prefers-color-scheme:dark){:root{--fg:#ecebf5;--bg:#16151f;--muted:#a19fb5;--line:#2c2a3a;--accent:#9d90ff;--card:#1f1d2b}}
*{box-sizing:border-box}body{margin:12px;font:15px/1.5 system-ui,sans-serif;color:var(--fg);background:var(--bg)}
h1,h2,h3{margin:.2em 0 .5em;line-height:1.3}h1{font-size:20px}h2{font-size:17px}
.card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:12px;margin:8px 0}
.row{display:flex;gap:8px;align-items:center;flex-wrap:wrap}.row>*{flex:1}
.muted{color:var(--muted);font-size:13px}.big{font-size:28px;font-weight:700;color:var(--accent)}
label{display:block;margin:8px 0 2px;color:var(--muted);font-size:13px}
input,select,textarea{width:100%;padding:8px 10px;border:1px solid var(--line);border-radius:10px;background:var(--bg);color:var(--fg);font:inherit}
input[type=range]{padding:0;accent-color:var(--accent)}input[type=checkbox],input[type=radio]{width:auto;accent-color:var(--accent)}
button{padding:8px 14px;border:0;border-radius:10px;background:var(--accent);color:#fff;font:inherit}
button.ghost{background:transparent;color:var(--accent);border:1px solid var(--line)}
table{width:100%;border-collapse:collapse;font-size:14px}th,td{padding:6px;border-bottom:1px solid var(--line);text-align:left}
canvas{width:100%;display:block}
"""

    private const val JS = """
window.fds={
 fmt:function(n,d){return Number(n).toLocaleString('zh-CN',{maximumFractionDigits:d==null?2:d})},
 chart:function(el,o){
  if(typeof el==='string')el=document.querySelector(el);
  var c=el.tagName==='CANVAS'?el:el.appendChild(document.createElement('canvas'));
  var r=window.devicePixelRatio||1,W=c.clientWidth||300,H=o.height||200;c.style.height=H+'px';c.width=W*r;c.height=H*r;
  var g=c.getContext('2d');g.scale(r,r);g.clearRect(0,0,W,H);
  var cs=getComputedStyle(document.documentElement),fg=cs.getPropertyValue('--muted')||'#888',ac=cs.getPropertyValue('--accent')||'#5b4bd6',ln=cs.getPropertyValue('--line')||'#ddd';
  var pal=[ac,'#e0a030','#3aa37a','#d05a6e','#4a90d9','#9a6fd0'];
  var S=o.series||[{data:o.data||[]}],L=o.labels||S[0].data.map(function(_,i){return i+1});
  g.font='11px system-ui';g.fillStyle=fg;
  if(o.type==='pie'){var d=S[0].data,t=d.reduce(function(a,b){return a+b},0)||1,a=-Math.PI/2,R=Math.min(W,H)/2-8;
   d.forEach(function(v,i){g.beginPath();g.moveTo(W/2,H/2);g.arc(W/2,H/2,R,a,a+v/t*2*Math.PI);g.fillStyle=pal[i%pal.length];g.fill();a+=v/t*2*Math.PI});return c}
  var all=[].concat.apply([],S.map(function(s){return s.data})),mx=Math.max.apply(null,all.concat([0])),mn=Math.min.apply(null,all.concat([0]));if(mx===mn)mx=mn+1;
  var pl=40,pb=20,pt=8,pw=W-pl-6,ph=H-pb-pt,y=function(v){return pt+ph-(v-mn)/(mx-mn)*ph};
  g.strokeStyle=ln;for(var k=0;k<=4;k++){var v=mn+(mx-mn)*k/4,yy=y(v);g.beginPath();g.moveTo(pl,yy);g.lineTo(W-6,yy);g.stroke();g.fillStyle=fg;g.fillText(fds.fmt(v,1),2,yy+4)}
  var n=L.length,step=pw/Math.max(n,1);L.forEach(function(l,i){if(n<=12||i%Math.ceil(n/12)===0)g.fillText(String(l),pl+i*step+2,H-6)});
  S.forEach(function(s,si){var col=s.color||pal[si%pal.length];g.fillStyle=col;g.strokeStyle=col;g.lineWidth=2;
   if(o.type==='bar'){var bw=step/(S.length+1);s.data.forEach(function(v,i){var x=pl+i*step+bw*si+bw/2;g.fillRect(x,y(Math.max(v,0)),bw*.9,Math.abs(y(v)-y(0)))})}
   else{g.beginPath();s.data.forEach(function(v,i){var x=pl+i*step+step/2;i?g.lineTo(x,y(v)):g.moveTo(x,y(v))});g.stroke()}});
  return c}
};
"""

    /** 一句话告诉 AI 有什么现成的（不用就算了，写自己的也行）。 */
    const val HINT = "小部件里已预装：默认好看的样式（自动深浅色；可用 class card/row/muted/big/ghost），和 fds.chart(元素或选择器, {type:'line'|'bar'|'pie', labels:[...], data:[...] 或 series:[{data:[...]}], height:200})、fds.fmt(数字, 小数位)。用它们能少写很多代码。"

    private val HEAD = "<meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><style>" + CSS + "</style><script>" + JS + "</script>"

    fun wrap(html: String): String {
        if (!html.contains("<html", true)) return "<!doctype html><html><head>" + HEAD + "</head><body>" + html + "</body></html>"
        val m = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
        if (m != null) return html.substring(0, m.range.last + 1) + HEAD + html.substring(m.range.last + 1)
        val h = Regex("<html[^>]*>", RegexOption.IGNORE_CASE).find(html) ?: return html
        return html.substring(0, h.range.last + 1) + "<head>" + HEAD + "</head>" + html.substring(h.range.last + 1)
    }
}
