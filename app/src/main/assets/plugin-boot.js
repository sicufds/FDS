(function(){'use strict';
const q=[],wait={};let wake=null,n=0,open=0,ended=null,mute=false;
const send=m=>{if(mute)return;q.push(m);if(wake){const w=wake;wake=null;w(JSON.stringify(q.splice(0)))}};
const end=()=>{if(ended&&open===0){const e=ended;ended=null;send(e)}};
const LOST='（这里少了 await）';
const str=v=>{if(v instanceof Promise)return LOST;if(typeof v==='string')return v;if(v instanceof Error)return v.message;try{const s=JSON.stringify(v);return s===undefined?String(v):s.length<100?s:JSON.stringify(v,null,2)}catch(e){return String(v)}};
const call=(kind,text)=>{const at=new Error();return new Promise((ok,no)=>{const id=++n;open++;wait[id]=[ok,no,at];send({id,kind,text:String(text)})})};
const fds=c=>call('fds',str(c));
fds.json=async c=>{const t=await call('fds',str(c)+' --json');try{return JSON.parse(t)}catch(e){throw new Error('这条命令不能用 fds.json，请改用 fds：'+c)}};
fds.tool=(id,a)=>call('tool',JSON.stringify([str(id),a||{}])).then(t=>{try{return JSON.parse(t)}catch(e){return t}});
fds.tools=w=>call('tools',w===undefined?'':str(w)).then(JSON.parse);
const box=a=>a==null?null:(Array.isArray(a)?a:[a.left,a.top,a.right,a.bottom]).map(Number);
const hue=c=>Array.isArray(c)?'#'+c.slice(0,3).map(v=>(256+Math.max(0,Math.min(255,Math.round(v)))).toString(16).slice(1)).join(''):str(c);
const ask=(op,o)=>call('live',JSON.stringify({op,...o})).then(JSON.parse);
const ref=p=>{if(p instanceof Promise)throw new Error('要找的图'+LOST);return p&&p.id};
const take=globalThis.android&&globalThis.android.consumeNamedDataAsArrayBuffer;
class Picture{constructor(o){Object.assign(this,o)}
color(x,y){return x&&typeof x==='object'?ask('color',{id:this.id,x:x.x,y:x.y}):ask('color',{id:this.id,x,y})}
find(c,o={}){return ask('find',{id:this.id,color:hue(c),near:o.near,area:box(o.area),min:o.min,limit:o.limit})}
match(p,o={}){return ask('match',{id:this.id,picture:ref(p),like:o.like,area:box(o.area),limit:o.limit})}
changed(p,o={}){return ask('changed',{id:this.id,old:ref(p),area:box(o.area)})}
cut(a){return ask('cut',{id:this.id,area:box(a)}).then(o=>new Picture(o))}
pixels(o={}){return ask('pixels',{id:this.id,area:box(o.area),width:o.width,height:o.height}).then(r=>take.call(globalThis.android,r.data).then(b=>({width:r.width,height:r.height,data:new Uint8ClampedArray(b)})))}
save(p){return ask('save',{id:this.id,path:str(p)})}
mark(n=[],o={}){return ask('mark',{id:this.id,names:Array.isArray(n)?n:[str(n)],boxes:spot(o.boxes)})}
drop(){return ask('drop',{id:this.id})}}
const TA={float32:Float32Array,float64:Float64Array,int64:BigInt64Array,int32:Int32Array,int8:Int8Array,uint8:Uint8Array,bool:Uint8Array};
const ABC='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const b64=u=>{let s='',i=0;const n=u.length;for(;i+2<n;i+=3){const v=u[i]<<16|u[i+1]<<8|u[i+2];s+=ABC[v>>18]+ABC[v>>12&63]+ABC[v>>6&63]+ABC[v&63]}if(i<n){const v=u[i]<<16|(i+1<n?u[i+1]<<8:0);s+=ABC[v>>18]+ABC[v>>12&63]+(i+1<n?ABC[v>>6&63]:'=')+'='}return s};
const whole=v=>{if(typeof v==='bigint'){if(BigInt.asIntN(64,v)!==v)throw new Error('整数 '+v+' 超出 int64 的范围');return v}const n=Math.round(Number(v));if(!Number.isSafeInteger(n))throw new Error('整数 '+str(v)+' 超出可精确表示的范围，请写成 BigInt，例如 9007199254740993n');return BigInt(n)};
const exact=a=>a.every(v=>v>=-9007199254740991n&&v<=9007199254740991n)?Float64Array.from(a,Number):a;
const pack=(d,type)=>{const K=TA[type==='float16'?'float32':type];if(!K)throw new Error('暂不支持 '+type+' 类型的输入');const a=type==='int64'?BigInt64Array.from(d,whole):type==='bool'?Uint8Array.from(d,v=>v?1:0):d instanceof K?d:K.from(d,Number);return b64(new Uint8Array(a.buffer,a.byteOffset,a.byteLength))};
const got=t=>take.call(globalThis.android,t.data).then(b=>{const a=new TA[t.type](b);return{shape:t.shape,type:t.type,data:t.type==='int64'?exact(a):a}});
class Model{constructor(o){Object.assign(this,o)}
run(x,o={}){if(x instanceof Promise)throw new Error('给模型的画面'+LOST);const names=x&&typeof x==='object'&&!(x instanceof Picture)&&!Array.isArray(x)&&!ArrayBuffer.isView(x)&&this.inputs.length>1?Object.keys(x):[];const byName=names.length>0&&names.every(k=>this.inputs.some(v=>v.name===k));const one=!byName&&(x instanceof Picture||Array.isArray(x)||ArrayBuffer.isView(x)||(x&&x.data!==undefined&&!(x.data instanceof Picture)));const all=one?{[this.inputs[0].name]:x}:x;const inputs=[];
for(const k in all){const i=this.inputs.find(v=>v.name===k);if(!i)throw new Error('模型没有叫「'+k+'」的输入。它有：'+this.inputs.map(v=>v.name).join('、'));const v=all[k];
if(v instanceof Picture)inputs.push({name:k,picture:v.id,area:box(o.area),width:o.width,height:o.height,order:o.order,range:o.range,mean:o.mean,std:o.std});
else{const d=v.data===undefined?v:v.data;const n=d.length;let s=v.shape||i.shape;if(!v.shape){const know=s.filter(e=>e>0).reduce((p,e)=>p*e,1);s=s.map(e=>e>0?e:s.filter(q=>q<1).length===1?n/know:1)}inputs.push({name:k,shape:s,data:pack(d,i.type)})}}
return ask('run',{model:this.id,inputs}).then(async l=>{const r={};for(const t of l)r[t.name]=await got(t);return r})}
detect(p,o={}){const id=ref(p);if(id===undefined)throw new Error('detect 的第一个要写画面');return eye('visionDetect',{model:this.id,id,options:{...o,area:box(o.area)}})}
close(){return ask('forget',{model:this.id})}}
const eye=(op,o)=>ask(op,o).catch(e=>{const m=/^VISION\/([A-Z_]+) /.exec(e.message);if(m)e.code=m[1];throw e});
const nums=v=>Array.isArray(v)||ArrayBuffer.isView(v)?Array.from(v,Number):v;
class Batch{constructor(o){Object.defineProperty(this,'id',{value:o.id})}
run(f,l){if(l instanceof Promise)throw new Error('要算的清单'+LOST);return eye('visionBatchRun',{batch:this.id,id:ref(f),jobs:Array.isArray(l)?l.map(j=>j&&typeof j==='object'?{...j,color:j.color==null?undefined:hue(j.color),area:box(j.area)}:j):l})}
close(){return eye('visionBatchClose',{batch:this.id}).then(()=>undefined)}}
const spot=l=>{if(l instanceof Promise)throw new Error('找到的东西'+LOST);const a=l&&l.items?l.items:l;return Array.isArray(a)?a.map(v=>v&&typeof v==='object'?{box:box(v.box||(v.left===undefined?undefined:v)),classId:v.classId,name:v.name,score:v.score}:v):a};
class Tracker{constructor(o){Object.defineProperty(this,'id',{value:o.id})}
update(f,l,o={}){const items=spot(l);return eye('visionTrackUpdate',{tracker:this.id,id:ref(f),items,frameId:l?l.frameId:undefined,shift:o.shift||(l&&l.shift),predictMs:o.predictMs===undefined&&l?l.predictMs:o.predictMs})}
reset(){return eye('visionTrackReset',{tracker:this.id}).then(()=>undefined)}
close(){return eye('visionTrackClose',{tracker:this.id}).then(()=>undefined)}}
class Dataset{constructor(o){Object.defineProperty(this,'id',{value:o.id});this.count=o.count}
add(f,l){const boxes=spot(l===undefined?[]:l);return eye('visionSetAdd',{set:this.id,id:ref(f),boxes}).then(r=>{this.count=r.count;return r})}
list(){return eye('visionSetList',{set:this.id})}
read(n){return eye('visionSetRead',{set:this.id,number:n}).then(r=>({number:n,picture:new Picture({id:r.id,width:r.width,height:r.height}),boxes:r.boxes}))}
fix(p,l){return eye('visionSetFix',{set:this.id,number:p&&p.number,id:ref(p&&p.picture),boxes:spot(l)})}
remove(n){return eye('visionSetRemove',{set:this.id,number:n}).then(r=>{this.count=r.count})}
async train(o={}){const{on,...r}=o;if(on!==undefined&&typeof on!=='function')throw new Error('on 要写成函数，比如 on: p => print(p.percent)');await eye('visionSetTrain',{set:this.id,options:{...r,quiet:!!on||!!r.quiet}});for(;;){const p=await eye('visionSetWatch',{});if(p.done){delete p.done;return p}if(on)await on(p)}}
pack(){return eye('visionSetPack',{set:this.id})}}
const loc=v=>{if(v instanceof Promise)throw new Error('文件'+LOST);return v&&typeof v==='object'&&v.path!==undefined?str(v.path):str(v)};
class Picked{constructor(o){Object.assign(this,o)}
save(to){return ask('fileKeep',{path:this.path,to:str(to)})}
text(){return ask('fileText',{path:this.path})}}
const file={
zip:(to,l)=>{if(l instanceof Promise)throw new Error('要放进去的东西'+LOST);return ask('filePack',{to:str(to),items:(Array.isArray(l)?l:[l]).map(v=>v&&typeof v==='object'&&!(v instanceof Picked)&&v.text!==undefined?{name:v.name,text:str(v.text)}:{path:loc(v),name:v&&typeof v==='object'&&!(v instanceof Promise)?v.name:undefined})})},
unzip:(p,to)=>ask('fileUnpack',{path:loc(p),to:to===undefined?undefined:str(to)}).then(r=>({...r,files:r.files.map(f=>({name:f[0],size:f[1],path:r.path+'/'+f[0]}))})),
pick:(o={})=>{const w=typeof o==='string'?{type:o}:o;return ask('filePick',{type:w.type,many:!!w.many}).then(l=>{const r=l.map(v=>new Picked(v));return w.many?r:r[0]||null})},
share:l=>ask('fileShare',{paths:(Array.isArray(l)?l:[l]).map(loc)}).then(()=>undefined),
text:p=>ask('fileText',{path:loc(p)})};
const vision={motion:(a,b,o={})=>{const old=ref(a),id=ref(b);if(old===undefined||id===undefined)throw new Error('motion 写成 vision.motion(旧画面, 新画面)');return eye('visionMotion',{old,id,area:box(o.area),skip:Array.isArray(o.skip)?o.skip.map(box):undefined})},tracker:(o={})=>eye('visionTrackOpen',{options:o}).then(r=>new Tracker(r)),dataset:(p,o={})=>eye('visionSetOpen',{path:str(p),classes:typeof o.classes==='string'?[o.classes]:o.classes}).then(r=>new Dataset(r)),info:()=>eye('visionInfo',{}),batch:(o={})=>eye('visionBatchOpen',{templates:Array.isArray(o.templates)?o.templates.map(t=>t&&typeof t==='object'?{...t,data:nums(t.data)}:t):o.templates}).then(r=>new Batch(r))};
const pt=v=>{if(v instanceof Promise)throw new Error('位置'+LOST);if(Array.isArray(v))return[v[0],v[1]].map(Number);if(v&&typeof v==='object')return[Number(v.x),Number(v.y)];throw new Error('位置写成 [横, 竖]')};
const many=v=>Array.isArray(v)&&typeof v[0]==='object';
const where=a=>{const v=a.shift();if(many(v))return v.map(pt);if(v&&typeof v==='object')return[pt(v)];return[[Number(v),Number(a.shift())]]};
class Finger{constructor(o,at){Object.defineProperty(this,'hand',{value:o.hand});Object.defineProperty(this,'q',{value:null,writable:true});this.at=at;this.timestamp=o.timestamp}
wait(p){this.q=p.catch(()=>undefined);return p.then(o=>{this.at=o.at;this.timestamp=o.timestamp;return this})}
go(to,ms){return this.wait(ask('go',{hand:this.hand,to,ms}))}
move(...a){const to=where(a);return this.go([to],a[0])}
path(l,ms){return this.go(l.map(v=>many(v)?v.map(pt):[pt(v)]),ms)}
stay(ms){return this.wait(ask('stay',{hand:this.hand,ms}))}
cancel(){return ask('cut',{hand:this.hand}).then(o=>{this.at=o.at;this.timestamp=o.timestamp;return{x:o.at[0][0],y:o.at[0][1],timestamp:o.timestamp}})}
moveBy(dx,dy,ms){return ask('nudge',{hand:this.hand,dx:Number(dx),dy:Number(dy),ms}).then(o=>{this.at=[[o.x,o.y]];this.timestamp=o.timestamp;return o})}
glide(l){if(l instanceof Promise)throw new Error('路线'+LOST);return ask('glide',{hand:this.hand,to:(Array.isArray(l)?l:[]).map(v=>Array.isArray(v)?v.map(Number):[Number(v.x),Number(v.y),Number(v.ms)])}).then(o=>{this.at=[[o.x,o.y]];this.timestamp=o.timestamp;return o})}
cost(){return ask('cost',{hand:this.hand})}
up(){return Promise.resolve(this.q).then(()=>ask('up',{hand:this.hand})).then(()=>undefined)}}
const hold=async(...a)=>{const at=where(a);return new Finger(await ask('hold',{at}),at)};
const eyes={};
class Watch{constructor(id){const h=(n,value)=>Object.defineProperty(this,n,{value,writable:true});h('id',id);h('f',{});h('past',[]);h('w',[]);h('line',Promise.resolve());h('kept',false);this.fingers=[];eyes[id]=this}
get pressed(){return this.fingers.length>0}
on(kind,f){if(kind!=='down'&&kind!=='up')throw new Error('on 的第一个写 "down"（按下）或 "up"（松开）');this.f[kind]=f;if(!this.kept){this.kept=true;open++}return this}
next(){return this.past.length?Promise.resolve(this.past.shift()):eyes[this.id]!==this?Promise.resolve(null):new Promise(r=>this.w.push(r))}
stop(){if(!eyes[this.id])return Promise.resolve();delete eyes[this.id];this.fingers=[];for(const r of this.w.splice(0))r(null);return ask('unobserve',{watch:this.id}).then(()=>{if(this.kept){this.kept=false;open--;end()}})}}
const touch={observe:a=>{if(a instanceof Promise)throw new Error('区域'+LOST);return ask('observe',{area:box(a)}).then(id=>new Watch(id))},
concurrent:()=>ask('together').then(()=>({stop:()=>ask('apart').then(()=>undefined)})),capabilities:()=>ask('touchable'),now:()=>ask('now')};
const withHold=async(at,f)=>{const h=await hold(at);try{await f(h)}finally{await h.up()}};
const turn=(x,y,r,d)=>{const a=d*Math.PI/180;return[[x+r*Math.cos(a),y+r*Math.sin(a)],[x-r*Math.cos(a),y-r*Math.sin(a)]]};
let pan=null;
const bad=e=>{ended=null;open=0;send({kind:'fail',text:e instanceof Error?(e.name==='FdsError'?'':e.name+': ')+e.message:str(e),stack:e instanceof Error?String(e.stack):''})};
const snap=(v,[a,b,s])=>Math.round(Math.min(a+Math.round((Math.max(a,Math.min(b,v))-a)/s)*s,b)*1e6)/1e6;
const fit=(p,id,x)=>{const old=p.v[id],k=p.k[id];if(k==='slider'){const n=x===null||x===''||typeof x==='boolean'?NaN:Number(x);return Number.isFinite(n)?snap(n,p.r[id]):old}if(k==='choice')return p.r[id].includes(x)?x:old;if(k==='switch')return typeof x==='boolean'?x:x==='true'?true:x==='false'?false:old;return x};
class Panel{constructor(v,k,r){const h=(n,value)=>Object.defineProperty(this,n,{value,writable:true});h('v',v);h('k',k);h('r',r);h('f',{});h('line',{});h('busy',{});h('again',{});h('past',[]);h('w',[]);h('shut',false)}
value(id){return this.v[id]}
on(id,kind,f){if(!(id in this.k))throw new Error('界面里没有 id 是「'+id+'」的东西');if(typeof kind==='function'){this.f[id]=kind;return this}
if(kind!=='down'&&kind!=='up')throw new Error('第二个写 "down"（按下）或 "up"（松开），或者直接写函数');if(this.k[id]!=='button')throw new Error('只有按钮能分开按下和松开');if(typeof f!=='function')throw new Error('第三个写函数');
this.f[id+'\n'+kind]=f;if(!this.shut)send({kind:'panel',text:JSON.stringify({op:'set',id,press:true})});return this}
set(id,x){if(this.shut)return;if(!(id in this.k))throw new Error('界面里没有 id 是「'+id+'」的东西');const o=x!==null&&typeof x==='object'&&!(x instanceof Promise)?x:typeof x==='boolean'||(typeof x==='number'&&this.k[id]==='slider')||this.k[id]==='choice'?{value:x}:{text:str(x)};if(o.value!==undefined&&id in this.v)this.v[id]=fit(this,id,o.value);send({kind:'panel',text:JSON.stringify({...o,op:'set',id})})}
next(){return this.past.length?Promise.resolve(this.past.shift()):this.shut?Promise.resolve(null):new Promise(r=>this.w.push(r))}
leave(){this.shut=true;for(const r of this.w.splice(0))r(null)}
close(){if(this.shut)return Promise.resolve();this.leave();pan=null;return call('panel',JSON.stringify({op:'close'})).then(()=>{open--;end()})}}
const fire=(p,id)=>{p.busy[id]=true;Promise.resolve().then(()=>p.f[id](p.v[id],p)).then(()=>{p.busy[id]=false;if(p.again[id]){p.again[id]=false;fire(p,id)}},bad)};
const panel=async l=>{if(l instanceof Promise)throw new Error('界面'+LOST);const k={},r={};for(const i of Array.isArray(l)?l:[]){if(!i)continue;if(i.id!==undefined){k[i.id]=i.type;if(i.type==='slider'){const n=(v,z)=>v===undefined||v===null||!Number.isFinite(Number(v))?z:Number(v),a=n(i.min,0),b=n(i.max,100);r[i.id]=[a,b,n(i.step,b-a<=2?0.01:1)]}else if(i.type==='choice')r[i.id]=(i.options||[]).map(str)}for(const j of Array.isArray(i.items)?i.items:[])if(j&&j.id!==undefined)k[j.id]=j.type}
const v=JSON.parse(await call('panel',JSON.stringify({op:'open',items:l})));if(pan)pan.leave();else open++;return pan=new Panel(v,k,r)};
const cam={next:()=>ask('next').then(o=>new Picture(o)),stop:()=>ask('close')};
const note=(...a)=>call('store',JSON.stringify(a)).then(JSON.parse);
const store={get:(k,none)=>note('get',str(k)).then(v=>v===null?none:v),set:(k,v)=>{if(v instanceof Promise)throw new Error('要存的值'+LOST);return note('set',str(k),v===undefined?null:v).then(()=>undefined)},remove:k=>note('set',str(k),null).then(()=>undefined),keys:()=>note('keys')};
const screen={size:()=>ask('size')};
const made={},menu=[];let oops=null;
const tool=(...a)=>{try{add(...a)}catch(e){oops=oops||e;throw e}};
const add=(name,o,run)=>{if(typeof o==='function'){run=o;o={}}o=o||{};run=run||o.run;name=str(name);
if(typeof run!=='function')throw new Error('tool 要写成 tool("名字", { about, args }, async a => { … })，最后一个是函数');
if(Object.prototype.hasOwnProperty.call(made,name))throw new Error('有两个工具都叫 '+name);made[name]=run;menu.push({name,about:o.about===undefined?'':str(o.about),args:o.args||{}})};
tool.called=null;
const api={fds,tool,panel,screen,store,vision,file,watch:(o={})=>ask('open',{scale:o.scale}).then(()=>cam),model:(p,o={})=>ask('model',{path:loc(p),use:o.use,threads:o.threads}).then(o=>new Model(o)),picture:p=>ask('load',{path:loc(p)}).then(o=>new Picture(o)),
tap:(x,y)=>{if(x&&typeof x==='object'){y=x.y;x=x.x}return call('fds','screen tap '+Math.round(x)+','+Math.round(y)+' --quick')},
swipe:(...a)=>{const p=[];while(p.length<4&&a.length){const v=a.shift();if(v&&typeof v==='object')p.push(v.x,v.y);else p.push(v)}const n=p.map(v=>Math.round(v));return call('fds','screen swipe '+n[0]+','+n[1]+' '+n[2]+','+n[3]+' --quick'+(a[0]===undefined?'':' --ms '+Math.round(a[0])))},
hold,touch,
press:(...a)=>{const at=where(a);return withHold(at,h=>h.stay(a[0]===undefined?600:a[0]))},
taps:(...a)=>{const at=where(a);const[times=2,gap,ms]=a;return ask('taps',{at,times,gap,ms}).then(()=>undefined)},
drag:(...a)=>{const p=where(a),q=where(a);const[ms=400,wait=600]=a;return withHold(p,async h=>{await h.stay(wait);await h.go([q],ms);await h.stay(60)})},
swipeHold:(...a)=>{const p=where(a),q=where(a);const[ms=200,stay=600]=a;return withHold(p,async h=>{await h.go([q],ms);await h.stay(stay)})},
draw:(l,ms=500)=>{const f=l.map(v=>many(v)?v.map(pt):[pt(v)]);return withHold(f[0],h=>f.length>1?h.go(f.slice(1),ms):undefined)},
pinch:(x,y,from,to,ms=400)=>withHold(turn(x,y,from/2,45),h=>h.go([turn(x,y,to/2,45)],ms)),
rotate:(x,y,r,deg,ms=500)=>{const n=Math.max(2,Math.min(120,Math.ceil(Math.abs(deg)/6)));return withHold(turn(x,y,r,0),h=>h.go(Array.from({length:n},(_,i)=>turn(x,y,r,deg*(i+1)/n)),ms))},
print:(...a)=>{send({kind:'print',text:a.map(str).join(' ')})},
input:(t,o)=>call('input',JSON.stringify([str(t===undefined?'':t),Array.isArray(o)?o.map(str):[]])),
sleep:s=>call('sleep',Number(s)||0),
quote:s=>'"'+str(s).replace(/(["\\$`])/g,'\\$1')+'"'};
for(const k in api)Object.defineProperty(globalThis,k,{value:api[k]});
const hide=(k,value)=>Object.defineProperty(globalThis,k,{value,enumerable:false});
hide('__next',()=>q.length?Promise.resolve(JSON.stringify(q.splice(0))):new Promise(r=>{wake=r}));
hide('__reply',(id,ok,text)=>{const w=wait[id];if(!w)return'';delete wait[id];open--;if(ok)w[0](text);else{const e=w[2];e.message=text;e.name='FdsError';w[1](e)}Promise.resolve().then(()=>Promise.resolve()).then(end);return''});
hide('__event',(id,value)=>{const p=pan;if(!p)return'';const press=p.k[id]==='button';if(press&&value!==true){const f=p.f[id+'\n'+value];if(f)p.line[id]=(p.line[id]||Promise.resolve()).then(()=>f(p)).catch(bad);return''}if(press&&!p.f[id]&&(p.f[id+'\ndown']||p.f[id+'\nup']))return'';if(!press)p.v[id]=value;
if(p.f[id]){if(!p.busy[id])fire(p,id);else if(!press)p.again[id]=true}
else{const e={id,value};if(p.w.length)p.w.shift()(e);else{p.past.push(e);if(p.past.length>100)p.past.shift()}}return''});
hide('__hand',m=>{const t=eyes[m.watch];if(!t)return'';const e={kind:m.kind,id:m.id,x:m.x,y:m.y,timestamp:m.timestamp};t.fingers=t.fingers.filter(v=>v.id!==e.id);if(e.kind==='down')t.fingers.push({id:e.id,x:e.x,y:e.y});
const f=t.f[e.kind];if(f)t.line=t.line.then(()=>f(e)).catch(bad);else if(t.w.length)t.w.shift()(e);else{t.past.push(e);if(t.past.length>100)t.past.shift()}return''});
hide('__call',(main,name,args)=>{tool.called=name;main().then(()=>{const f=Object.prototype.hasOwnProperty.call(made,name)?made[name]:null;if(!f)throw new Error('插件里没有叫 '+name+' 的工具');return f(args)}).then(v=>{const s=JSON.stringify(v===undefined?null:v);ended={kind:'done',text:s===undefined?'null':s};end()}).catch(bad);return''});
hide('__menu',async main=>{mute=true;let bug=null;try{main().catch(e=>{bug=e})}catch(e){bug=e}for(let i=0;i<50;i++)await null;if(oops){bug=oops;menu.length=0}return JSON.stringify({tools:menu,error:bug?(bug instanceof Error?bug.name+': '+bug.message:str(bug)):'',stack:bug instanceof Error?String(bug.stack):''})});
hide('__go',main=>{main().then(()=>{ended={kind:'done'};end()},bad);return''});
})();''
//# sourceURL=fds-boot
