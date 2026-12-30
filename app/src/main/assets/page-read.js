(function(){
if(window.__fdsp&&window.__fdsp.v===4){window.__fdsp.hook();return}
const P={v:4,els:[],ids:new WeakMap(),moved:0};
try{new MutationObserver(()=>{P.moved++}).observe(document,{childList:true,subtree:true,characterData:true,attributes:true})}catch(e){}
const one=s=>String(s||'').replace(/\s+/g,' ').trim();
const up=e=>(e.tagName||'').toUpperCase();
const SKIP={SCRIPT:1,STYLE:1,NOSCRIPT:1,TEMPLATE:1,HEAD:1,META:1,LINK:1,OBJECT:1,EMBED:1};
const secret=e=>up(e)==='INPUT'&&(e.type==='password'||/cc-|one-time-code|password/.test(e.getAttribute('autocomplete')||''));
const label=e=>{const t=up(e);let s=e.getAttribute('aria-label');
if(!s&&e.getAttribute('aria-labelledby'))s=e.getAttribute('aria-labelledby').split(/\s+/).map(i=>{const x=e.ownerDocument.getElementById(i);return x?x.innerText:''}).join(' ');
if(!s&&t==='INPUT'&&/^(submit|button|reset)$/.test(e.type))s=e.value;
if(!s&&e.labels&&e.labels.length)s=e.labels[0].innerText;
if(!s&&!/^(INPUT|TEXTAREA|SELECT)$/.test(t))s=e.innerText;
if(!one(s)&&e.querySelector){const i=e.querySelector('img[alt],[aria-label],svg title');if(i)s=i.getAttribute('alt')||i.getAttribute('aria-label')||i.textContent}
return one(one(s)||e.placeholder||e.title||e.getAttribute('data-placeholder')||e.name||'')};
const kind=e=>{const t=up(e),r=(e.getAttribute('role')||'').toLowerCase();
if(t==='A'&&e.hasAttribute('href'))return'链接';
if(t==='INPUT'){const y=e.type;if(y==='hidden')return'';if(y==='checkbox'||r==='switch')return'勾选';if(y==='radio')return'单选';if(y==='file')return'选文件';if(/^(submit|button|reset|image)$/.test(y))return'按钮';if(y==='range')return'滑块';return'输入框'}
if(t==='TEXTAREA'||r==='textbox'||r==='searchbox')return'输入框';
if(e.isContentEditable&&!(e.parentElement&&e.parentElement.isContentEditable))return'输入框';
if(t==='SELECT')return'下拉';
if(t==='BUTTON'||t==='SUMMARY'||r==='button')return'按钮';
if(r==='link')return'链接';if(r==='tab')return'标签页';if(r==='checkbox'||r==='switch')return'勾选';if(r==='radio')return'单选';
if(/^(menuitem|menuitemcheckbox|menuitemradio|option|treeitem)$/.test(r))return'选项';
if(t==='VIDEO'||t==='AUDIO')return'播放器';
if(e.hasAttribute('onclick'))return'按钮';return''};
// 有的搜索框里写的是热搜词，只有它或外面那几层的名字里带 search。只认一行的输入框；沾到评论、弹幕、私信的一律不算
const near=e=>{if(up(e)!=='INPUT'||!/^(text|search|)$/.test(e.getAttribute('type')||''))return false;let hit=false,x=e;
for(let i=0;x&&x.getAttribute&&i<7;i++,x=x.parentElement){const s=(x.id||'')+' '+(x.getAttribute('class')||'');if(/comment|reply|danm|barrage|message|whisper|chat|publish|compos|editor|(^|[-_ ])(dm|im|post|send)([-_ ]|$)/i.test(s))return false;if(i<4&&/search/i.test(s))hit=true}return hit};
const search=e=>near(e)||e.type==='search'||(e.getAttribute('role')||'')==='searchbox'||/search|搜/i.test([e.name,e.id,e.placeholder,e.getAttribute('aria-label'),e.getAttribute('aria-placeholder'),e.closest('form')&&e.closest('form').getAttribute('action'),e.closest('[role=search]')?'search':''].join(' '));
const shown=e=>{const s=getComputedStyle(e);if(s.display==='none'||s.visibility==='hidden'||Number(s.opacity)<0.02)return false;return true};
const what=e=>{const k=kind(e),o={kind:k,label:label(e).slice(0,80)};
if(k==='输入框'){if(secret(e))o.secret=true;else{const v=one('value'in e?e.value:e.innerText);if(v)o.value=v.slice(0,80);if(search(e))o.search=true}}
if(k==='下拉'){const c=e.options[e.selectedIndex];o.value=c?one(c.text):'';o.options=[...e.options].slice(0,30).map(x=>one(x.text))}
if(k==='勾选'||k==='单选')o.on=!!(e.checked||e.getAttribute('aria-checked')==='true');
if(k==='标签页')o.on=e.getAttribute('aria-selected')==='true';
if(k==='链接'){try{const u=new URL(e.href||e.getAttribute('href'),e.baseURI);o.to=u.origin===location.origin?u.pathname+u.search:u.href;o.to=o.to.slice(0,160)}catch(x){}}
const t=up(e);if(t==='INPUT'&&/^(submit|image)$/.test(e.type)||t==='BUTTON'&&e.form&&e.type==='submit')o.submit=true;
if(e.disabled||e.getAttribute('aria-disabled')==='true')o.off=true;return o};
// 给人看的地址：去掉跟踪码，转回看得懂的字，太长就截断（有 … 的不完整，要去就点编号）
const JUNK=/^(utm_.*|spm.*|track_?id|from|from_.*|ref|ref_.*|refer|referer|referrer|share.*|source|src|m?source|csource|vd_source|form|cvid|sp|pq|sc|qs|sk|lq|ghsh|ghacc|ghpl|ecount|efirst|filters|fbclid|gclid|mkt|hotrank|live_from|session.*|sid|fpig)$/i;
const plain=t=>{try{return decodeURIComponent(t)}catch(x){return t}};
const where=u=>{if(!u||/^javascript:/i.test(u))return'';let x;try{x=new URL(u)}catch(e){return u.slice(0,80)}
if(!/^https?:$/.test(x.protocol))return u.slice(0,80);const q=[];let cut=false;
for(const[k,v]of x.searchParams){if(JUNK.test(k))continue;if(q.length>=3||v.length>40){cut=true;if(v.length>40&&q.length<3)q.push(k+'='+v.slice(0,20))}else q.push(k+'='+v)}
let p=plain(x.pathname);if(p.length>90){p=p.slice(0,90);cut=true}
const own=x.origin===location.origin;if(own&&x.pathname===location.pathname&&!q.length)return plain(x.hash).slice(0,40);
return(own?'':x.host.replace(/^www\./,''))+(p==='/'&&!own&&!q.length?'':p)+(q.length?'?'+q.join('&'):'')+(cut?'…':'')};
// 嵌着别的网站的框：这边读不进去，给它一个名字，让 FDS 去问框里的那一份
const names=new WeakMap(),boxes=new Map();let round=0;
const box=e=>{let id=names.get(e);if(!id){id='f'+Math.random().toString(36).slice(2,12);names.set(e,id);boxes.set(id,e)}
const r=++round;try{e.contentWindow.postMessage({__fdsf:id,r},'*')}catch(x){}return{id,r}};
P.look=(base=0)=>{const out=[],frames=[];let line='',left=30000;
const br=()=>{const t=line.trim();if(t&&t!=='##')out.push({s:t});line=''};
const walk=n=>{if(--left<0)return;
if(n.nodeType===3){const t=one(n.data);if(t)line+=(line&&!line.endsWith(' ')?' ':'')+t;return}
if(n.nodeType!==1&&n.nodeType!==11)return;
if(n.nodeType===1){const t=up(n);if(SKIP[t]||t==='SVG'||t==='CANVAS')return;if(!shown(n))return;
if(t==='BR'){br();return}
if(t==='IFRAME'){let d=null;try{d=n.contentDocument}catch(e){}if(d&&d.body)walk(d.body);else{const r=n.getBoundingClientRect();if(r.width>60&&r.height>30){const f=box(n);frames.push(f);br();out.push({s:'\u0001'+f.id})}}return}
const k=kind(n);let r=null;
if(k){r=n.getBoundingClientRect();if(r.width>=1&&r.height>=1||n.type==='checkbox'||n.type==='radio'){
const o=what(n);const full=k==='输入框'||k==='下拉'?o.label:label(n);const deep=full.length>80||(k!=='输入框'&&k!=='下拉'&&n.querySelector&&n.querySelector('a[href],button,input,textarea,[role=button]'));
br();out.push({e:n,o,href:k==='链接'?(n.href||''):'',text:deep?o.label.slice(0,40)+(o.label.length>40?'…':''):o.label,also:'',deep:!!deep,
more:(o.secret?' 要用户自己填':'')+(o.search?'（搜索用）':'')+(o.value?' 现在是「'+o.value+'」':'')+(o.options?' 可选：'+o.options.join('、').slice(0,300):'')+('on'in o?(o.on?' 已选':' 未选'):'')+(o.off?' 不能点':'')});
if(!deep)return}else return}
const h=/^H[1-6]$/.test(t);const d=getComputedStyle(n).display;const b=!/^(inline|inline-block|inline-flex|contents)$/.test(d);
if(b)br();if(h)line='## ';
const root=n.shadowRoot||n;for(const c of(t==='SLOT'&&n.assignedNodes().length?n.assignedNodes():root.childNodes))walk(c);
if(b||h)br();return}
for(const c of n.childNodes)walk(c)};
walk(document.body||document.documentElement);br();
// 封面和标题是同一个链接：合成一条，点哪个都一样，字多的在前
const list=[];for(const x of out){const p=list[list.length-1];
if(x.e&&p&&p.e&&x.href&&x.href===p.href&&!x.more&&!p.more&&!p.deep&&!x.deep&&/^http/.test(x.href)&&x.href!==location.href.split('#')[0]){
if(x.text&&x.text!==p.text){const letters=t=>t.replace(/[\d\s.:,万亿kKmM]/g,'').length;if(letters(x.text)>letters(p.text)){p.also=[p.text,p.also].filter(Boolean).join(' ');p.e=x.e;p.o=x.o;p.text=x.text}else p.also=[p.also,x.text].filter(Boolean).join(' ')}continue}
list.push(x)}
// 编号跟着东西走：页面没换，同一个东西一直是同一个号
P.els.forEach((e,i)=>{if(e&&!e.isConnected){P.ids.delete(e);P.els[i]=null}});
for(const[i,e]of boxes)if(!e.isConnected)boxes.delete(i);
const found={};for(const x of list)if(x.e){let n=P.ids.get(x.e);if(!n){n=P.els.push(x.e);P.ids.set(x.e,n)}x.n=n;const to=x.o.kind==='链接'?where(x.o.kind==='链接'&&x.e.href?x.e.href:''):'';
x.line=x.o.kind+(x.text?'「'+x.text+'」':'（没有文字）')+(x.also?' '+x.also:'')+x.more+(to?' → '+to:'');found[base+n]=x.line.slice(0,80)}
// 一串短链接、短按钮（菜单）写成一行
const lines=[];for(let i=0;i<list.length;){const x=list[i];const short=y=>y&&y.e&&(y.o.kind==='链接'||y.o.kind==='按钮')&&y.o.kind===x.o.kind&&y.text&&y.text.length<=14&&!y.also&&!y.more&&!y.deep;
if(x.e&&short(x)){let j=i;while(short(list[j]))j++;if(j-i>=4){for(let a=i;a<j;a+=12)lines.push(x.o.kind+'：'+list.slice(a,Math.min(j,a+12)).map(y=>'['+(base+y.n)+'] '+y.text).join('　'));i=j;continue}}
lines.push(x.e?'['+(base+x.n)+'] '+x.line:x.s);i++}
// 和上次读的比：页面没换、变得不多，就能只说变化
const at=location.origin+location.pathname+location.search;const was=P.last&&P.last.at===at?P.last.lines:null;let diff=null;
if(was){const count=new Map();for(const l of was)count.set(l,(count.get(l)||0)+1);const added=[];for(const l of lines){const c=count.get(l)||0;if(c)count.set(l,c-1);else added.push(l)}
const gone=[];for(const[l,c]of count)for(let i=0;i<c;i++)gone.push(l);if(added.length+gone.length<=Math.max(12,lines.length*0.6))diff={added,gone}}
P.last={at,lines};
return JSON.stringify({title:document.title||'',url:location.href,text:lines.join('\n'),names:found,frames,diff,cut:left<0,busy:document.readyState!=='complete'})};
P.tell=i=>{const e=P.els[i-1];if(!e||!e.isConnected)return JSON.stringify({gone:true});return JSON.stringify(what(e))};
P.state=()=>JSON.stringify({ready:document.readyState,moved:P.moved,url:location.href});
// still = 只看现在在哪，不滚动：点之前再核对一次用
P.at=(i,still)=>{const e=P.els[i-1];if(!e||!e.isConnected)return JSON.stringify({gone:true});
if(!still)e.scrollIntoView({block:'center',inline:'center',behavior:'instant'});const o=what(e);
const f=e.ownerDocument.defaultView;const all=[...e.getClientRects()].filter(r=>r.width>0&&r.height>0);const r=all[0]||e.getBoundingClientRect();
const cx=r.left+r.width/2,cy=r.top+r.height/2;const hit=(e.getRootNode().elementFromPoint||document.elementFromPoint).call(e.getRootNode().elementFromPoint?e.getRootNode():document,cx,cy);
if(hit&&hit!==e&&!e.contains(hit)&&!hit.contains(e)&&!(e.labels&&[...e.labels].some(l=>l.contains(hit))))o.under=label(hit).slice(0,40)||up(hit).toLowerCase();
return JSON.stringify(point(o,cx,cy,f))};
// 某一层里的位置，换算成整页上的位置。cx、cy 留给外面那一层接着算
const point=(o,x,y,f)=>{while(f!==window&&f.frameElement){const q=f.frameElement.getBoundingClientRect();x+=q.left+f.frameElement.clientLeft;y+=q.top+f.frameElement.clientTop;f=f.parent}
const v=window.visualViewport;const s=v?v.scale:1;o.x=(x-(v?v.offsetLeft:0))*s*devicePixelRatio;o.y=(y-(v?v.offsetTop:0))*s*devicePixelRatio;o.cx=x;o.cy=y;
o.inside=x>=0&&y>=0&&x<innerWidth&&y<innerHeight;return o};
// 框里的一点在这一层的哪里。框比屏幕高时，把那一点挪到看得见的地方
P.through=(id,cx,cy,still)=>{const e=boxes.get(id);if(!e||!e.isConnected)return JSON.stringify({gone:true});const w=e.ownerDocument.defaultView,g=getComputedStyle(e);
const spot=()=>{const r=e.getBoundingClientRect();return[r.left+e.clientLeft+parseFloat(g.paddingLeft)+cx,r.top+e.clientTop+parseFloat(g.paddingTop)+cy]};
if(!still)e.scrollIntoView({block:'nearest',inline:'nearest',behavior:'instant'});let[x,y]=spot();
if(!still&&(x<0||y<0||x>=w.innerWidth||y>=w.innerHeight)){w.scrollBy({left:x<0||x>=w.innerWidth?x-w.innerWidth/2:0,top:y<0||y>=w.innerHeight?y-w.innerHeight/2:0,behavior:'instant'});[x,y]=spot()}
const o={};const hit=e.getRootNode().elementFromPoint(x,y);if(hit&&hit!==e)o.under=label(hit).slice(0,40)||up(hit).toLowerCase();return JSON.stringify(point(o,x,y,w))};
P.type=(i,text,more)=>{const e=P.els[i-1];if(!e||!e.isConnected)return JSON.stringify({gone:true});const o=what(e);
if(o.secret)return JSON.stringify({secret:true});
if(o.kind==='下拉'){const c=[...e.options].find(x=>one(x.text)===one(text))||[...e.options].find(x=>one(x.text).includes(one(text)));if(!c)return JSON.stringify({none:true});
if(e.multiple)for(const x of e.options)x.selected=x===c;else e.selectedIndex=c.index;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
const got=[...e.selectedOptions];return JSON.stringify({ok:got.length===1&&(got[0]===c||!c.isConnected&&one(got[0].text)===one(c.text)),now:got.map(x=>one(x.text)).join('、')})}
if(o.kind!=='输入框')return JSON.stringify({wrong:o.kind});
const d=e.ownerDocument;e.focus();
if('value'in e){try{e.setSelectionRange(more?e.value.length:0,e.value.length)}catch(x){if(!more)e.select()}}
else{const s=d.getSelection(),r=d.createRange();r.selectNodeContents(e);if(more)r.collapse(false);s.removeAllRanges();s.addRange(r)}
const want='value'in e?(more?e.value+text:text):null,had='value'in e?null:one(e.innerText).length;
let ok=false;try{ok=text===''?d.execCommand('delete'):d.execCommand('insertText',false,text)}catch(x){}
if(want!==null&&e.value!==want&&!(e.value&&ok)){const p=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');p&&p.set?p.set.call(e,want):e.value=want;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}
const now='value'in e?e.value:e.innerText;return JSON.stringify(want!==null?{ok:same(now,want),now:one(now).slice(0,120),...room(e)}:{ok:text===''?!one(now):one(now).includes(one(text))&&(!more||!one(text)||one(now).length>had),now:one(now).slice(0,120)})};
// 网页里留下的是不是想要的内容。普通文字一个字都不能差（只有换行的写法可以不同）。
// 只有要填的全是数字和排版符号时（电话、卡号、日期、金额），网页自己加减的空格、括号、横杠、千分位才不算差别；小数点和负号算
const same=(now,want)=>{const nl=x=>x.replace(/\r\n?/g,'\n');if(nl(now)===nl(want))return true;if(!/\d/.test(want)||!/^[\d\s()+\-.,/]+$/.test(want))return false;
const s=x=>x.replace(/[\s()/]|(?<=\d)-(?=\d)|(?<=\d),(?=\d{3}(?!\d))/g,'');return s(now)===s(want)};
const room=e=>e.maxLength>0?{max:e.maxLength}:{};
// 光标在哪：一层层往里找；停在别的网站的框上就说是哪个框
const aim=()=>{let e=document.activeElement;for(let i=0;e&&i<20;i++){if(e.shadowRoot&&e.shadowRoot.activeElement){e=e.shadowRoot.activeElement;continue}
if(up(e)==='IFRAME'){let d=null;try{d=e.contentDocument}catch(x){}if(!d)return{frame:box(e)};e=d.activeElement;continue}break}return{e}};
P.active=()=>{const{e,frame}=aim();if(frame)return JSON.stringify({frame});if(!e||up(e)==='BODY')return JSON.stringify({none:true});return JSON.stringify(what(e))};
// 用户点中的框：里面现在有什么，好拿到下面来改。密码只说是密码，不把内容带出来
const marks=new WeakMap();const mark=e=>{if(!marks.has(e))marks.set(e,'b'+Math.random().toString(36).slice(2,12));return marks.get(e)};
const plain1=e=>'value'in e&&kind(e)==='输入框'&&!e.readOnly&&!e.disabled;
P.box=()=>{const{e,frame}=aim();if(frame)return JSON.stringify({frame});if(!e||up(e)==='BODY')return JSON.stringify({none:true});if(!plain1(e))return JSON.stringify(e.isContentEditable?{rich:true}:{none:true});
if(secret(e))return JSON.stringify({id:mark(e),secret:true});return JSON.stringify(e.value.length>5000?{rich:true}:{id:mark(e),text:e.value})};
// 用户在下面的框里打的字。id 对得上（字是从这个框拿下去改的）或者是密码：整个换掉；不然插到光标那里
P.fill=(t,id)=>{const{e,frame}=aim();if(frame)return JSON.stringify({frame});if(!e||!('value'in e||e.isContentEditable))return JSON.stringify({none:true});const d=e.ownerDocument;
const short=want=>JSON.stringify(same(e.value,want)?{ok:true}:{ok:false,cut:true,...room(e),...(secret(e)?{}:{now:one(e.value).slice(0,120)})});
if(!plain1(e)||!(secret(e)||id&&mark(e)===id)){const at=plain1(e)&&e.selectionStart!==null?e.value.slice(0,e.selectionStart)+t+e.value.slice(e.selectionEnd):null;const ok=d.execCommand('insertText',false,t);return ok&&at!==null?short(at):JSON.stringify({ok})}
if(e.value!==t){try{e.select()}catch(x){}if(t)d.execCommand('insertText',false,t);else d.execCommand('delete');
if(e.value!==t&&(!e.value||!t)){const p=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');p&&p.set?p.set.call(e,t):e.value=t;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}}
return short(t)};
P.scroll=d=>{const c=document.scrollingElement||document.documentElement;const f=e=>e&&e.scrollHeight>e.clientHeight+40&&/(auto|scroll)/.test(getComputedStyle(e).overflowY);
let t=c.scrollHeight>innerHeight+40?c:null;if(!t){let e=document.elementFromPoint(innerWidth/2,innerHeight/2);while(e&&!f(e))e=e.parentElement;t=e||c}
const a=t.scrollTop;t.scrollBy({top:d*(t===c?innerHeight:t.clientHeight)*0.85,behavior:'instant'});return JSON.stringify({moved:Math.abs(t.scrollTop-a)>2,end:t.scrollTop+(t===c?innerHeight:t.clientHeight)>=t.scrollHeight-4})};
// 下拉、日期、颜色：系统会弹自己的小窗，在这块看不见的屏幕上点不到。不让它弹，改由 FDS 给用户一个能点的
const own=e=>e&&e.closest?e.closest('select,input[type=date],input[type=time],input[type=datetime-local],input[type=month],input[type=week],input[type=color]'):null;
const hooked=new WeakSet();
// 网页自己拼出来的文件（blob:、data:）：网址出了这一页就没用，所以在这里留住内容和名字，用户同意了再一块一块交出去
const blobs=new Map();let named=null,made=null,part=null;
const keepFiles=w=>{try{const U=w.URL,mk=U.createObjectURL,rm=U.revokeObjectURL,A=w.HTMLAnchorElement.prototype,ck=A.click,ev=w.EventTarget.prototype.dispatchEvent;
const name=a=>{try{if(a.hasAttribute('download')&&/^(blob|data):/.test(a.href))named={u:a.href,n:a.getAttribute('download'),new:true}}catch(x){}};
U.createObjectURL=function(b){const u=mk.apply(this,arguments);if(b&&typeof b.slice==='function'&&typeof b.size==='number')blobs.set(u,b);return u};
// 很多网页点完马上作废这个地址，手机上那样就下不了：晚半分钟再作废
U.revokeObjectURL=function(u){const b=blobs.get(u);if(!b)return rm.apply(this,arguments);setTimeout(()=>{blobs.delete(u);rm.call(U,u)},30000)};
A.click=function(){name(this);return ck.apply(this,arguments)};A.dispatchEvent=function(){name(this);return ev.apply(this,arguments)};
w.document.addEventListener('click',e=>{const a=e.target&&e.target.closest&&e.target.closest('a[download]');if(a)name(a)},true)}catch(x){}};
const about=()=>JSON.stringify(!made?{none:true}:made.b?{name:made.n,type:made.b.type||'',size:made.b.size}:made);
const inline=u=>{const m=/^data:([^,]*),/i.exec(u);if(!m)return null;try{const raw=u.slice(m[0].length),b64=/;base64$/i.test(m[1]);const t=b64?atob(plain(raw)):null;return new Blob([b64?Uint8Array.from(t,c=>c.charCodeAt(0)):plain(raw)],{type:m[1].replace(/;base64$/i,'')})}catch(x){return null}};
// 系统不一定会说有下载，所以点了带 download 的链接就自己记着，等 FDS 来问
P.want=()=>JSON.stringify({want:!!(named&&named.new)});
let took='',when=0;
P.grab=u=>{u=u||(named?named.u:'');if(named&&named.u===u)named.new=false;if(u===took&&Date.now()-when<3000)return JSON.stringify({again:true});took=u;when=Date.now();const n=named&&named.u===u?named.n:'',b=blobs.get(u)||inline(u);part=null;
if(b){made={b,n};return about()}const me=made={wait:true};fetch(u).then(r=>r.blob()).then(b=>{if(made===me)made={b,n}}).catch(()=>{if(made===me)made=null});return about()};
P.grabbed=about;
P.piece=(k,size)=>{if(!made||!made.b)return JSON.stringify({gone:true});if(!part||part.k!==k){const me=part={k,v:null};const f=new FileReader();f.onload=()=>{me.v=String(f.result).split(',')[1]||''};f.onerror=()=>{me.bad=true};f.readAsDataURL(made.b.slice(k*size,(k+1)*size))}
return JSON.stringify(part.bad?{gone:true}:part.v===null?{wait:true}:{v:part.v})};
P.hook=(d=document)=>{if(!hooked.has(d)){hooked.add(d);if(d.defaultView)keepFiles(d.defaultView);for(const k of['mousedown','click'])d.addEventListener(k,e=>{if(own(e.composedPath?e.composedPath()[0]:e.target))e.preventDefault()},true)}
for(const f of d.querySelectorAll('iframe')){let c=null;try{c=f.contentDocument}catch(x){}if(c)P.hook(c)}};
// 选择框一次最多列出这么多项。没列出来的保持原样，不能因为用户没看到就清掉
const LIST=500;
P.pick=(x,y)=>{const v=window.visualViewport,s=(v?v.scale:1)*devicePixelRatio;let cx=x/s+(v?v.offsetLeft:0),cy=y/s+(v?v.offsetTop:0),e=document.elementFromPoint(cx,cy);
for(let i=0;e&&i<20;i++){if(e.shadowRoot){const q=e.shadowRoot.elementFromPoint(cx,cy);if(!q||q===e)break;e=q}else if(up(e)==='IFRAME'){let d=null;try{d=e.contentDocument}catch(x){}const r=e.getBoundingClientRect();cx-=r.left+e.clientLeft;cy-=r.top+e.clientTop;if(!d)return JSON.stringify({frame:box(e),x:cx*devicePixelRatio,y:cy*devicePixelRatio});e=d.elementFromPoint(cx,cy)}else break}
e=own(e);if(!e||e.disabled||e.readOnly)return JSON.stringify({none:true});P.sel=e;
if(up(e)==='SELECT')return JSON.stringify({label:label(e).slice(0,60),many:e.multiple,all:e.options.length,list:[...e.options].slice(0,LIST).map(o=>({t:one(o.text).slice(0,120)||'（空）',on:o.selected,off:o.disabled||!!(o.parentElement&&o.parentElement.disabled)}))});
return JSON.stringify({label:label(e).slice(0,60),when:e.type,now:e.value})};
P.put=v=>{const e=P.sel;P.sel=null;if(!e||!e.isConnected)return JSON.stringify({gone:true});
if(up(e)==='SELECT')[...e.options].forEach((o,i)=>{if(i<LIST||!e.multiple&&v.length)o.selected=v.includes(i)});
else Object.getOwnPropertyDescriptor(e.ownerDocument.defaultView.HTMLInputElement.prototype,'value').set.call(e,v);
e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return JSON.stringify({ok:true,now:one(e.value)})};
Object.defineProperty(window,'__fdsp',{value:P,configurable:true});P.hook();
})()
