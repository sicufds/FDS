(function(){
// 每个网页一开始就放进去。只在嵌着的框里留下：平时什么也不做，FDS 来问才把 page-read.js 装上
const c=window.__fdsq;try{delete window.__fdsq}catch(e){}
if(!c||window===window.top)return;
let ready=false;const boot=()=>{if(ready)return;ready=true;
/*PAGE*/
};
const above=s=>{for(let w=window;w!==w.parent;){w=w.parent;if(w===s)return true}return false};
// 外面那一层告诉这个框它叫什么；这句话不让网页自己的代码看见
window.addEventListener('message',e=>{const d=e.data;if(!d||typeof d!=='object'||!d.__fdsf||!above(e.source))return;e.stopImmediatePropagation();c.postMessage(JSON.stringify({id:String(d.__fdsf),r:d.r,url:location.href}))},true);
c.onmessage=e=>{let m,v;try{m=JSON.parse(e.data);boot();v=window.__fdsp[m.f](...m.a)}catch(x){v=JSON.stringify({error:String(x)})}c.postMessage(JSON.stringify({q:m&&m.q,v}))};
// 下拉、日期不让系统弹小窗，见 page-read.js 里的 own
for(const k of['mousedown','click'])document.addEventListener(k,e=>{const t=e.composedPath()[0];if(t&&t.closest&&t.closest('select,input[type=date],input[type=time],input[type=datetime-local],input[type=month],input[type=week],input[type=color]'))e.preventDefault()},true);
})()
