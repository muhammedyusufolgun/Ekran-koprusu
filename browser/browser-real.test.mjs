import fs from 'node:fs';
import os from 'node:os';
import http from 'node:http';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
import {spawn,spawnSync} from 'node:child_process';
import {once} from 'node:events';

const template=fs.readFileSync('../app/src/main/assets/viewer.html','utf8');
const library=fs.readFileSync('../app/src/main/assets/bridge-crypto.js','utf8');
const html=template.replace('/*__BRIDGE_CRYPTO__*/',library.replace(/<\/script/gi,'<\\/script'));
const dir=fs.mkdtempSync('/tmp/ekran-chrome-');
// Original synthetic video pattern and 440 Hz test tone generated once with FFmpeg.
const fixtures=JSON.parse(fs.readFileSync('media-fixture.json','utf8'));
function fixture(name){
 const b=Buffer.from(fixtures[name],'base64');let init=[],parts=[],pending=[];
 for(let off=0;off+8<=b.length;){
  const n=b.readUInt32BE(off),type=b.toString('ascii',off+4,off+8);assert(n>=8&&off+n<=b.length);
  const box=b.subarray(off,off+n);off+=n;
  if(type==='ftyp'||type==='moov')init.push(box);
  if(type==='moof')pending=[box];
  if(type==='mdat'&&pending.length){parts.push(Buffer.concat([...pending,box]));pending=[];}
 }
 assert(parts.length>=3);
 return {init:Buffer.concat(init),parts};
}
const v=fixture('video'),a=fixture('audio');
v.codec='avc1.'+v.init.subarray(v.init.indexOf('avcC')+5,v.init.indexOf('avcC')+8).toString('hex');
a.codec='mp4a.40.2';
const sessions=new Map();let retryConflicts=0,mixedBatches=0,mediaInitRequests=0,forceRestart=false;
const csp="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; media-src blob:; img-src blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";
const send=(res,status,data,headers={})=>{res.writeHead(status,{...headers,'Cache-Control':'no-store','Content-Security-Policy':csp});res.end(data)};
const json=(r,status,data)=>send(r,status,JSON.stringify(data),{'Content-Type':'application/json'});
const seal=(key,data)=>{const nonce=crypto.randomBytes(12);nonce[0]&=127;const c=crypto.createCipheriv('aes-256-gcm',key,nonce);return Buffer.concat([nonce,c.update(data),c.final(),c.getAuthTag()])};
const server=http.createServer(async(req,res)=>{
 try{
  if(req.method==='GET'&&req.url==='/'){send(res,200,html,{'Content-Type':'text/html; charset=utf-8'});return;}
  const chunks=[];for await(const chunk of req)chunks.push(chunk);const body=JSON.parse(Buffer.concat(chunks).toString());
  assert.equal(req.headers['x-ekran-request'],'1');
  if(req.url==='/challenge'){
   if(retryConflicts>0){retryConflicts--;json(res,409,{error:'Bir bilgisayar zaten bağlı.'});return}
   const ecdh=crypto.createECDH('prime256v1'),publicKey=ecdh.generateKeys(),salt=crypto.randomBytes(32),id=crypto.randomUUID();
   const key=Buffer.from(crypto.hkdfSync('sha256',ecdh.computeSecret(Buffer.from(body.publicKey,'base64')),salt,'EkranKoprusu/frame/v1',32));
   sessions.set(id,{key,counter:0n,authenticated:false});
   json(res,200,{id,protocol:2,publicKey:publicKey.toString('base64'),salt:salt.toString('base64')});return;
  }
  const s=sessions.get(body.id);if(!s){json(res,401,{error:'Oturum sona erdi.'});return}
  const packet=Buffer.from(body.packet,'base64'),counter=packet.readBigUInt64BE(4);
  assert(packet[0]&128);assert(counter>s.counter);s.counter=counter;
  const decipher=crypto.createDecipheriv('aes-256-gcm',s.key,packet.subarray(0,12));decipher.setAuthTag(packet.subarray(-16));
  const request=JSON.parse(Buffer.concat([decipher.update(packet.subarray(12,-16)),decipher.final()]));
  assert.equal(request.id,body.id);assert.equal('/'+request.action,req.url);
  if(req.url==='/join'){
   if(request.pin!=='01234567'){sessions.delete(body.id);json(res,401,{error:'PIN yanlış.'});return}
   s.authenticated=true;json(res,200,{authenticated:true});return;
  }
  if(req.url==='/status'){if(!s.authenticated){json(res,401,{error:'PIN gerekli.'});return}send(res,200,seal(s.key,Buffer.from(JSON.stringify({authenticated:true,audio:true,ready:true,generation:1}))));return}
  if(req.url==='/media'){
   if(!s.authenticated){json(res,403,{error:'PIN gerekli.'});return}
   const tr=request.track==='video'?v:a;
   assert.equal(request.after,-1,'Only initialization uses individual requests');mediaInitRequests++;const seq=0;
   const data=seq===0?tr.init:tr.parts[seq-1];
   if(!data){send(res,204);return}
   const codec=Buffer.from(tr.codec),header=Buffer.alloc(18);
   header.writeBigUInt64BE(1n);header.writeBigUInt64BE(BigInt(seq),8);header.writeUInt16BE(codec.length,16);
   send(res,200,seal(s.key,Buffer.concat([header,codec,data])));return;
  }
  if(req.url==='/batch'){
   if(!s.authenticated){json(res,403,{error:'PIN gerekli.'});return}
   const header=Buffer.alloc(10);header.writeBigUInt64BE(1n);header[8]=2;
   if(forceRestart){forceRestart=false;header[8]=3;send(res,200,seal(s.key,header));return}
   const data=[];
   for(const [track,tr,after,limit] of [[0,v,request.videoAfter,2],[1,a,request.audioAfter,8]]){
    for(let i=after;i<Math.min(tr.parts.length,after+limit);i++){
     const part=tr.parts[i],h=Buffer.alloc(13);h[0]=track;h.writeBigUInt64BE(BigInt(i+1),1);h.writeUInt32BE(part.length,9);data.push({track,h,part});
    }
   }
   if(!data.length){send(res,204);return}
   if(data.some(p=>p.track===0)&&data.some(p=>p.track===1))mixedBatches++;
   header[9]=data.length;
   await new Promise(r=>setTimeout(r,35));
   send(res,200,seal(s.key,Buffer.concat([header,...data.flatMap(p=>[p.h,p.part])])));return;
  }
  if(req.url==='/leave'){sessions.delete(body.id);json(res,200,{ok:true});return}
  send(res,404,'');
 }catch(e){console.error('Mock backend',e);json(res,500,{error:'Backend test failed'});}
});
server.listen(0,'0.0.0.0');await once(server,'listening');
let ip='127.0.0.1';try{ip=Object.values(os.networkInterfaces()).flat().find(x=>x.family==='IPv4'&&!x.internal)?.address||ip}catch(_){}
const url='http://'+ip+':'+server.address().port+'/';
const chromeBin=process.env.CHROME_BIN||['google-chrome','google-chrome-stable','chromium','chromium-browser'].map(name=>spawnSync('which',[name],{encoding:'utf8'}).stdout?.trim()).find(Boolean);
assert(chromeBin,'Chrome binary is required');
const chrome=spawn(chromeBin,['--headless=new','--no-sandbox','--disable-dev-shm-usage','--no-proxy-server','--disable-gpu','--autoplay-policy=no-user-gesture-required','--remote-debugging-port=0','--user-data-dir='+dir+'/profile','about:blank'],{stdio:['ignore','ignore','pipe']});
let buffer='';
const debug=await new Promise((resolve,reject)=>{
 const timer=setTimeout(()=>reject(Error('Chrome startup timeout')),15000);
 chrome.stderr.on('data',chunk=>{buffer+=chunk.toString();const found=buffer.match(/DevTools listening on ws:\/\/127\.0\.0\.1:(\d+)\//);if(found){clearTimeout(timer);resolve('http://127.0.0.1:'+found[1]);}});
 chrome.on('exit',code=>{clearTimeout(timer);reject(Error('Chrome exit '+code+' '+buffer.slice(-800)))});
});
let socket;
try{
 const page=await(await fetch(debug+'/json/new?'+encodeURIComponent(url),{method:'PUT'})).json();socket=new WebSocket(page.webSocketDebuggerUrl);await once(socket,'open');
 let seq=0;const pending=new Map(),exceptions=[];
 socket.addEventListener('message',event=>{const m=JSON.parse(event.data);if(m.method==='Runtime.exceptionThrown')exceptions.push(m.params.exceptionDetails.text);if(m.id&&pending.has(m.id)){const p=pending.get(m.id);pending.delete(m.id);m.error?p.reject(Error(JSON.stringify(m.error))):p.resolve(m.result)}});
 const cdp=(method,params={})=>new Promise((resolve,reject)=>{const id=++seq;pending.set(id,{resolve,reject});socket.send(JSON.stringify({id,method,params}))});
 await cdp('Runtime.enable');
 const evaluate=async expression=>{const r=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});if(r.exceptionDetails)throw Error(JSON.stringify(r.exceptionDetails));return r.result.value};
 const wait=async(expression,timeout=15000)=>{const start=Date.now();while(Date.now()-start<timeout){if(await evaluate(expression))return;await new Promise(r=>setTimeout(r,100))}throw Error('Timed out: '+expression+' status: '+await evaluate('document.getElementById("status")?.textContent'))};
 await wait('document.readyState==="complete" && typeof BridgeCrypto!=="undefined"');
 assert.equal(await evaluate('document.title'), 'Ekran Köprüsü');
 assert.equal(await evaluate('document.querySelector("header h1").textContent'),'Ekran Köprüsü');
 const submit=code=>evaluate(`document.getElementById('pin').value='${code}';document.getElementById('pin').dispatchEvent(new Event('input'));document.getElementById('connect').click();true`);
 await submit('01234568');await wait('document.getElementById("status").textContent.includes("PIN yanlış")');
 await submit('01234567');
 assert.equal(await evaluate('document.getElementById("pin").value'),'01234567');
 await wait('document.getElementById("status").textContent.includes("Canlı görüntü ve dahili ses") && document.getElementById("screenVideo").videoWidth>0');
 await wait('document.getElementById("screenVideo").currentTime>0.3');
 assert.equal(await evaluate('player.tracks.length'),2);
 assert.equal(await evaluate('document.getElementById("screenVideo").error'),null);
 assert(mixedBatches>0);assert.equal(mediaInitRequests,2);
 const originalPlayer=await evaluate('player.url');
 forceRestart=true;
 await wait('player!==null && player.url!=='+JSON.stringify(originalPlayer)+' && connected && video.videoWidth>0');
 await wait('document.getElementById("screenVideo").currentTime>0.3');
 await evaluate('document.getElementById("disconnect").click();true');
 await wait('document.getElementById("status").textContent.startsWith("Bağlantı kesildi.")');
 assert.equal(await evaluate('document.getElementById("pin").value'),'');
 retryConflicts=2;
 await submit('01234567');
 await wait('document.getElementById("status").textContent.includes("Önceki bağlantının kapanması")');
 await wait('document.getElementById("status").textContent.includes("Canlı görüntü ve dahili ses") && document.getElementById("screenVideo").videoWidth>0');
 await wait('document.getElementById("screenVideo").currentTime>0.3');
 await evaluate('document.getElementById("disconnect").click();true');
 await wait('document.getElementById("status").textContent.startsWith("Bağlantı kesildi.")');
 assert.equal(exceptions.length,0,exceptions.join(';'));
 console.log('Real Chromium: encrypted batched H.264/AAC playback, live-edge reset, disconnect and same-page reconnection passed.');
}finally{socket?.close();chrome.kill();server.closeAllConnections();await new Promise(r=>server.close(r));}
