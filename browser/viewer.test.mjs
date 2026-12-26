import vm from 'node:vm';
import fs from 'node:fs';
import assert from 'node:assert/strict';
const html=fs.readFileSync('../app/src/main/assets/viewer.html','utf8');
assert(/id="pin"[^>]*type="text"/.test(html));
assert(!html.includes('type="password"'));
const script=html.split('<script>').at(-1).split('</script>')[0];
const fields={};
for(const id of ['screenImage','pin','status','connect','disconnect','fullScreen','placeholder','stage','connectForm']){
  fields[id]={hidden:id==='screenImage',value:'',textContent:'',disabled:false,dataset:{},events:{},addEventListener(n,cb){this.events[n]=cb},removeAttribute(n){delete this[n]},focus(){}};
}
fields.pin.value='01234567';
let joins=0,frames=0,leaves=0;
const ctx={console,Date,Number,Math,Uint8Array,Blob,AbortController,setTimeout,clearTimeout,btoa,atob,URL,crypto:globalThis.crypto,
document:{getElementById:id=>fields[id],addEventListener(){}},window:{addEventListener(){}},
Image:class{set src(value){queueMicrotask(()=>this.onload?.());}},BridgeCrypto:{
generate(){return {secret:new Uint8Array(32),publicKey:new Uint8Array(65)}},derive(){return new Uint8Array(32)},decrypt(){return new Uint8Array([255,216,255,217])}},
fetch:async(path,options)=>{
 assert.equal(options.headers['X-Ekran-Request'],'1');
 if(path==='/join'){joins++;assert.equal(JSON.parse(options.body).pin,'01234567');return {ok:true,status:200,json:async()=>({id:'test-session',version:'1.3',publicKey:btoa('hello'),salt:btoa('salt')})};}
 if(path==='/frame'){frames++;if(frames===1)return {ok:true,status:204};return {ok:true,status:200,headers:{get:()=>String(frames)},arrayBuffer:async()=>new ArrayBuffer(29)};}
 if(path==='/leave'){leaves++;return {ok:true,status:200};}
 throw Error('unexpected '+path);
}};
vm.createContext(ctx);vm.runInContext(script,ctx);
assert(fields.disconnect.disabled);
fields.connectForm.events.submit({preventDefault(){}});
assert.equal(fields.connect.textContent,'Bağlanıyor…');
assert.equal(fields.disconnect.textContent,'İptal');
await new Promise(resolve=>setTimeout(resolve,300));
assert.equal(fields.status.textContent,'Canlı bağlantı');assert.equal(fields.disconnect.textContent,'Bağlantıyı Kes');assert(!fields.screenImage.hidden);
assert.equal(fields.pin.type,'text');assert.equal(fields.pin.value,'01234567');
fields.disconnect.events.click();
assert(fields.disconnect.disabled);assert(fields.screenImage.hidden);assert.equal(fields.pin.value,'01234567');
assert.equal(joins,1);assert(frames>=2);assert.equal(leaves,1);
console.log('Visible PIN (leading zero preserved), first image and disconnect tests passed.');
