(function(){'use strict';
const q=[],wait={};let wake=null,n=0,open=0,ended=null;
const send=m=>{q.push(m);if(wake){const w=wake;wake=null;w(JSON.stringify(q.splice(0)))}};
const end=()=>{if(ended&&open===0){const e=ended;ended=null;send(e)}};
const LOST='（这里少了 await）';
const str=v=>{if(v instanceof Promise)return LOST;if(typeof v==='string')return v;if(v instanceof Error)return v.message;try{const s=JSON.stringify(v);return s===undefined?String(v):s.length<100?s:JSON.stringify(v,null,2)}catch(e){return String(v)}};
const call=(kind,text)=>{const at=new Error();return new Promise((ok,no)=>{const id=++n;open++;wait[id]=[ok,no,at];send({id,kind,text:String(text)})})};
const fds=c=>call('fds',str(c));
fds.json=async c=>{const t=await call('fds',str(c)+' --json');try{return JSON.parse(t)}catch(e){throw new Error('这条命令不能用 fds.json，请改用 fds：'+c)}};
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
drop(){return ask('drop',{id:this.id})}}
const TA={float32:Float32Array,float64:Float64Array,int64:BigInt64Array,int32:Int32Array,int8:Int8Array,uint8:Uint8Array,bool:Uint8Array};
const ABC='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const b64=u=>{let s='',i=0;const n=u.length;for(;i+2<n;i+=3){const v=u[i]<<16|u[i+1]<<8|u[i+2];s+=ABC[v>>18]+ABC[v>>12&63]+ABC[v>>6&63]+ABC[v&63]}if(i<n){const v=u[i]<<16|(i+1<n?u[i+1]<<8:0);s+=ABC[v>>18]+ABC[v>>12&63]+(i+1<n?ABC[v>>6&63]:'=')+'='}return s};
const pack=(d,type)=>{const K=TA[type==='float16'?'float32':type];if(!K)throw new Error('暂不支持 '+type+' 类型的输入');const a=type==='int64'?BigInt64Array.from(d,v=>BigInt(Math.round(Number(v)))):type==='bool'?Uint8Array.from(d,v=>v?1:0):d instanceof K?d:K.from(d,Number);return b64(new Uint8Array(a.buffer,a.byteOffset,a.byteLength))};
const got=t=>take.call(globalThis.android,t.data).then(b=>{const a=new TA[t.type](b);return{shape:t.shape,type:t.type,data:t.type==='int64'?Float64Array.from(a,Number):a}});
class Model{constructor(o){Object.assign(this,o)}
run(x,o={}){if(x instanceof Promise)throw new Error('给模型的画面'+LOST);const one=x instanceof Picture||Array.isArray(x)||ArrayBuffer.isView(x)||(x&&x.data!==undefined&&!(x.data instanceof Picture));const all=one?{[this.inputs[0].name]:x}:x;const inputs=[];
for(const k in all){const i=this.inputs.find(v=>v.name===k);if(!i)throw new Error('模型没有叫「'+k+'」的输入。它有：'+this.inputs.map(v=>v.name).join('、'));const v=all[k];
if(v instanceof Picture)inputs.push({name:k,picture:v.id,area:box(o.area),width:o.width,height:o.height,order:o.order,range:o.range,mean:o.mean,std:o.std});
else{const d=v.data===undefined?v:v.data;const n=d.length;let s=v.shape||i.shape;if(!v.shape){const know=s.filter(e=>e>0).reduce((p,e)=>p*e,1);s=s.map(e=>e>0?e:s.filter(q=>q<1).length===1?n/know:1)}inputs.push({name:k,shape:s,data:pack(d,i.type)})}}
return ask('run',{model:this.id,inputs}).then(async l=>{const r={};for(const t of l)r[t.name]=await got(t);return r})}
close(){return ask('forget',{model:this.id})}}
const cam={next:()=>ask('next').then(o=>new Picture(o)),stop:()=>ask('close')};
const api={fds,watch:(o={})=>ask('open',{scale:o.scale}).then(()=>cam),model:(p,o={})=>ask('model',{path:str(p),use:o.use,threads:o.threads}).then(o=>new Model(o)),picture:p=>ask('load',{path:str(p)}).then(o=>new Picture(o)),
tap:(x,y)=>{if(x&&typeof x==='object'){y=x.y;x=x.x}return call('fds','screen tap '+Math.round(x)+','+Math.round(y)+' --quick')},
swipe:(...a)=>{const p=[];while(p.length<4&&a.length){const v=a.shift();if(v&&typeof v==='object')p.push(v.x,v.y);else p.push(v)}const n=p.map(v=>Math.round(v));return call('fds','screen swipe '+n[0]+','+n[1]+' '+n[2]+','+n[3]+' --quick'+(a[0]===undefined?'':' --ms '+Math.round(a[0])))},
print:(...a)=>{send({kind:'print',text:a.map(str).join(' ')})},
input:(t,o)=>call('input',JSON.stringify([str(t===undefined?'':t),Array.isArray(o)?o.map(str):[]])),
sleep:s=>call('sleep',Number(s)||0),
quote:s=>'"'+str(s).replace(/(["\\$`])/g,'\\$1')+'"'};
for(const k in api)Object.defineProperty(globalThis,k,{value:api[k]});
const hide=(k,value)=>Object.defineProperty(globalThis,k,{value,enumerable:false});
hide('__next',()=>q.length?Promise.resolve(JSON.stringify(q.splice(0))):new Promise(r=>{wake=r}));
hide('__reply',(id,ok,text)=>{const w=wait[id];if(!w)return'';delete wait[id];open--;if(ok)w[0](text);else{const e=w[2];e.message=text;e.name='FdsError';w[1](e)}Promise.resolve().then(()=>Promise.resolve()).then(end);return''});
hide('__go',main=>{main().then(()=>{ended={kind:'done'};end()},e=>{ended=null;open=0;send({kind:'fail',text:e instanceof Error?(e.name==='FdsError'?'':e.name+': ')+e.message:str(e),stack:e instanceof Error?String(e.stack):''})});return''});
})();''
//# sourceURL=fds-boot
