(()=>{const g=globalThis,A='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const put=(k,v)=>{if(g[k]===undefined)Object.defineProperty(g,k,{value:v,writable:true,configurable:true})};
put('btoa',t=>{const s=String(t);let r='';for(let i=0;i<s.length;i+=3){const a=s.charCodeAt(i),b=s.charCodeAt(i+1),c=s.charCodeAt(i+2);if(a>255||b>255||c>255)throw new Error('btoa 只能处理单字节字符');
const n=a<<16|(b||0)<<8|(c||0);r+=A[n>>18]+A[n>>12&63]+(i+1<s.length?A[n>>6&63]:'=')+(i+2<s.length?A[n&63]:'=')}return r});
put('atob',t=>{const s=String(t).replace(/[\s=]/g,'');let r='',n=0,k=0;for(const c of s){const v=A.indexOf(c);if(v<0)throw new Error('atob：不是 Base64');n=(n<<6|v)&0xffffff;k+=6;if(k>=8){k-=8;r+=String.fromCharCode(n>>k&255)}}return r});
put('TextEncoder',class{encode(t=''){return Uint8Array.from(unescape(encodeURIComponent(String(t).toWellFormed?String(t).toWellFormed():String(t))),c=>c.charCodeAt(0))}});
put('TextDecoder',class{decode(b=[]){const u=b instanceof Uint8Array?b:ArrayBuffer.isView(b)?new Uint8Array(b.buffer,b.byteOffset,b.byteLength):new Uint8Array(b);let s='';for(let i=0;i<u.length;i+=8192)s+=String.fromCharCode(...u.subarray(i,i+8192));try{return decodeURIComponent(escape(s))}catch(e){throw new Error('不是 UTF-8 文字')}}});
put('structuredClone',v=>{const m=new Map();const f=x=>{if(typeof x==='function')throw new Error('函数不能复制');if(x===null||typeof x!=='object')return x;if(m.has(x))return m.get(x);let r;
if(x instanceof Date)return new Date(x);if(x instanceof RegExp)return new RegExp(x);if(ArrayBuffer.isView(x))return x.slice();if(x instanceof ArrayBuffer)return x.slice(0);
if(x instanceof Map){r=new Map();m.set(x,r);x.forEach((b,a)=>r.set(f(a),f(b)));return r}if(x instanceof Set){r=new Set();m.set(x,r);x.forEach(a=>r.add(f(a)));return r}
r=Array.isArray(x)?new Array(x.length):{};m.set(x,r);for(const k of Object.keys(x))r[k]=f(x[k]);return r};return f(v)});
})();