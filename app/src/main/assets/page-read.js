(function(){
if(window.__fdsp&&window.__fdsp.v===3){window.__fdsp.hook();return}
const P={v:3,els:[],ids:new WeakMap(),moved:0};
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
P.look=()=>{const out=[];let line='',left=30000,frames=0;
const br=()=>{const t=line.trim();if(t&&t!=='##')out.push({s:t});line=''};
const walk=n=>{if(--left<0)return;
if(n.nodeType===3){const t=one(n.data);if(t)line+=(line&&!line.endsWith(' ')?' ':'')+t;return}
if(n.nodeType!==1&&n.nodeType!==11)return;
if(n.nodeType===1){const t=up(n);if(SKIP[t]||t==='SVG'||t==='CANVAS')return;if(!shown(n))return;
if(t==='BR'){br();return}
if(t==='IFRAME'){let d=null;try{d=n.contentDocument}catch(e){}if(d&&d.body)walk(d.body);else{const r=n.getBoundingClientRect();if(r.width>60&&r.height>30)frames++}return}
const k=kind(n);let r=null;
if(k){r=n.getBoundingClientRect();if(r.width>=1&&r.height>=1||n.type==='checkbox'||n.type==='radio'){
const o=what(n);const full=k==='输入框'||k==='下拉'?o.label:label(n);const deep=full.length>80||(k!=='输入框'&&k!=='下拉'&&n.querySelector&&n.querySelector('a[href],button,input,textarea,[role=button]'));
br();out.push({e:n,o,href:k==='链接'?(n.href||'').split('#')[0]:'',text:deep?o.label.slice(0,40)+(o.label.length>40?'…':''):o.label,also:'',deep:!!deep,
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
const names={};for(const x of list)if(x.e){let n=P.ids.get(x.e);if(!n){n=P.els.push(x.e);P.ids.set(x.e,n)}x.n=n;const to=x.o.kind==='链接'?where(x.o.kind==='链接'&&x.e.href?x.e.href:''):'';
x.line=x.o.kind+(x.text?'「'+x.text+'」':'（没有文字）')+(x.also?' '+x.also:'')+x.more+(to?' → '+to:'');names[n]=x.line.slice(0,80)}
// 一串短链接、短按钮（菜单）写成一行
const lines=[];for(let i=0;i<list.length;){const x=list[i];const short=y=>y&&y.e&&(y.o.kind==='链接'||y.o.kind==='按钮')&&y.o.kind===x.o.kind&&y.text&&y.text.length<=14&&!y.also&&!y.more&&!y.deep;
if(x.e&&short(x)){let j=i;while(short(list[j]))j++;if(j-i>=4){for(let a=i;a<j;a+=12)lines.push(x.o.kind+'：'+list.slice(a,Math.min(j,a+12)).map(y=>'['+y.n+'] '+y.text).join('　'));i=j;continue}}
lines.push(x.e?'['+x.n+'] '+x.line:x.s);i++}
if(frames)lines.push('（还有 '+frames+' 块嵌在别的网站里的内容，读不出来，可以截图看）');
// 和上次读的比：页面没换、变得不多，就能只说变化
const at=location.origin+location.pathname+location.search;const was=P.last&&P.last.at===at?P.last.lines:null;let diff=null;
if(was){const count=new Map();for(const l of was)count.set(l,(count.get(l)||0)+1);const added=[];for(const l of lines){const c=count.get(l)||0;if(c)count.set(l,c-1);else added.push(l)}
const gone=[];for(const[l,c]of count)for(let i=0;i<c;i++)gone.push(l);if(added.length+gone.length<=Math.max(12,lines.length*0.6))diff={added,gone}}
P.last={at,lines};
return JSON.stringify({title:document.title||'',url:location.href,text:lines.join('\n'),names,count:Object.keys(names).length,diff,cut:left<0,busy:document.readyState!=='complete'})};
P.tell=i=>{const e=P.els[i-1];if(!e||!e.isConnected)return JSON.stringify({gone:true});return JSON.stringify(what(e))};
P.state=()=>JSON.stringify({ready:document.readyState,moved:P.moved,url:location.href});
P.at=i=>{const e=P.els[i-1];if(!e||!e.isConnected)return JSON.stringify({gone:true});
e.scrollIntoView({block:'center',inline:'center',behavior:'instant'});const o=what(e);
let x=0,y=0,f=e.ownerDocument.defaultView;const all=[...e.getClientRects()].filter(r=>r.width>0&&r.height>0);const r=all[0]||e.getBoundingClientRect();
const cx=r.left+r.width/2,cy=r.top+r.height/2;const hit=(e.getRootNode().elementFromPoint||document.elementFromPoint).call(e.getRootNode().elementFromPoint?e.getRootNode():document,cx,cy);
if(hit&&hit!==e&&!e.contains(hit)&&!hit.contains(e)&&!(e.labels&&[...e.labels].some(l=>l.contains(hit))))o.under=label(hit).slice(0,40)||up(hit).toLowerCase();
x=cx;y=cy;while(f!==window&&f.frameElement){const q=f.frameElement.getBoundingClientRect();x+=q.left+f.frameElement.clientLeft;y+=q.top+f.frameElement.clientTop;f=f.parent}
const v=window.visualViewport;const s=v?v.scale:1;o.x=(x-(v?v.offsetLeft:0))*s*devicePixelRatio;o.y=(y-(v?v.offsetTop:0))*s*devicePixelRatio;
o.inside=x>=0&&y>=0&&x<innerWidth&&y<innerHeight;return JSON.stringify(o)};
P.type=(i,text,more)=>{const e=P.els[i-1];if(!e||!e.isConnected)return JSON.stringify({gone:true});const o=what(e);
if(o.secret)return JSON.stringify({secret:true});
if(o.kind==='下拉'){const c=[...e.options].find(x=>one(x.text)===one(text))||[...e.options].find(x=>one(x.text).includes(one(text)));if(!c)return JSON.stringify({none:true});e.value=c.value;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return JSON.stringify({ok:true,now:one(c.text)})}
if(o.kind!=='输入框')return JSON.stringify({wrong:o.kind});
const d=e.ownerDocument;e.focus();
if('value'in e){try{e.setSelectionRange(more?e.value.length:0,e.value.length)}catch(x){if(!more)e.select()}}
else{const s=d.getSelection(),r=d.createRange();r.selectNodeContents(e);if(more)r.collapse(false);s.removeAllRanges();s.addRange(r)}
const want='value'in e?(more?e.value+text:text):null;
let ok=false;try{ok=text===''?d.execCommand('delete'):d.execCommand('insertText',false,text)}catch(x){}
if(want!==null&&e.value!==want&&!(e.value&&ok)){const p=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');p&&p.set?p.set.call(e,want):e.value=want;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}
const now='value'in e?e.value:e.innerText;return JSON.stringify({ok:text===''?!one(now):one(now).includes(one(text)),now:one(now).slice(0,120)})};
P.active=()=>{let e=document.activeElement;while(e&&e.shadowRoot&&e.shadowRoot.activeElement)e=e.shadowRoot.activeElement;if(!e||e===document.body)return JSON.stringify({none:true});return JSON.stringify(what(e))};
P.scroll=d=>{const c=document.scrollingElement||document.documentElement;const f=e=>e&&e.scrollHeight>e.clientHeight+40&&/(auto|scroll)/.test(getComputedStyle(e).overflowY);
let t=c.scrollHeight>innerHeight+40?c:null;if(!t){let e=document.elementFromPoint(innerWidth/2,innerHeight/2);while(e&&!f(e))e=e.parentElement;t=e||c}
const a=t.scrollTop;t.scrollBy({top:d*(t===c?innerHeight:t.clientHeight)*0.85,behavior:'instant'});return JSON.stringify({moved:Math.abs(t.scrollTop-a)>2,end:t.scrollTop+(t===c?innerHeight:t.clientHeight)>=t.scrollHeight-4})};
// 下拉、日期、颜色：系统会弹自己的小窗，在这块看不见的屏幕上点不到。不让它弹，改由 FDS 给用户一个能点的
const own=e=>e&&e.closest?e.closest('select,input[type=date],input[type=time],input[type=datetime-local],input[type=month],input[type=week],input[type=color]'):null;
const hooked=new WeakSet();
P.hook=(d=document)=>{if(!hooked.has(d)){hooked.add(d);for(const k of['mousedown','click'])d.addEventListener(k,e=>{if(own(e.composedPath?e.composedPath()[0]:e.target))e.preventDefault()},true)}
for(const f of d.querySelectorAll('iframe')){let c=null;try{c=f.contentDocument}catch(x){}if(c)P.hook(c)}};
P.pick=(x,y)=>{const v=window.visualViewport,s=(v?v.scale:1)*devicePixelRatio;let cx=x/s+(v?v.offsetLeft:0),cy=y/s+(v?v.offsetTop:0),e=document.elementFromPoint(cx,cy);
for(let i=0;e&&i<20;i++){if(e.shadowRoot){const q=e.shadowRoot.elementFromPoint(cx,cy);if(!q||q===e)break;e=q}else if(up(e)==='IFRAME'){let d=null;try{d=e.contentDocument}catch(x){}if(!d)break;const r=e.getBoundingClientRect();cx-=r.left+e.clientLeft;cy-=r.top+e.clientTop;e=d.elementFromPoint(cx,cy)}else break}
e=own(e);if(!e||e.disabled||e.readOnly)return JSON.stringify({none:true});P.sel=e;
if(up(e)==='SELECT')return JSON.stringify({label:label(e).slice(0,60),many:e.multiple,list:[...e.options].slice(0,500).map(o=>({t:one(o.text).slice(0,120)||'（空）',on:o.selected,off:o.disabled||!!(o.parentElement&&o.parentElement.disabled)}))});
return JSON.stringify({label:label(e).slice(0,60),when:e.type,now:e.value})};
P.put=v=>{const e=P.sel;P.sel=null;if(!e||!e.isConnected)return JSON.stringify({gone:true});
if(up(e)==='SELECT')[...e.options].forEach((o,i)=>{o.selected=v.includes(i)});
else Object.getOwnPropertyDescriptor(e.ownerDocument.defaultView.HTMLInputElement.prototype,'value').set.call(e,v);
e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return JSON.stringify({ok:true,now:one(e.value)})};
Object.defineProperty(window,'__fdsp',{value:P,configurable:true});P.hook();
})()
