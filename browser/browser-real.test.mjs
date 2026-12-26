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
const jpeg=Buffer.from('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','base64');
const sessions=new Map();
const csp="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; media-src blob:; img-src blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";
const send=(res,status,data,headers={})=>{res.writeHead(status,{...headers,'Cache-Control':'no-store','Content-Security-Policy':csp});res.end(data);};
const server=http.createServer(async(req,res)=>{
 try{
  if(req.method==='GET'&&req.url==='/'){send(res,200,html,{'Content-Type':'text/html; charset=utf-8'});return;}
  const chunks=[];for await(const chunk of req)chunks.push(chunk);
  const body=JSON.parse(Buffer.concat(chunks).toString());
  assert.equal(req.headers['x-ekran-request'],'1');
  if(req.url==='/join'){
   if(body.pin!=='01234567'){send(res,401,JSON.stringify({error:'PIN yanlış.'}),{'Content-Type':'application/json'});return;}
   const ecdh=crypto.createECDH('prime256v1');
   const publicKey=ecdh.generateKeys();
   const shared=ecdh.computeSecret(Buffer.from(body.publicKey,'base64'));
   const salt=crypto.randomBytes(32),id=crypto.randomUUID();
   const key=Buffer.from(crypto.hkdfSync('sha256',shared,salt,'EkranKoprusu/frame/v1',32));
   sessions.set(id,key);
   send(res,200,JSON.stringify({id,version:'1.2',publicKey:publicKey.toString('base64'),salt:salt.toString('base64')}),{'Content-Type':'application/json'});
  }else if(req.url==='/frame'){
   const key=sessions.get(body.id);
   if(!key){send(res,401,JSON.stringify({error:'Oturum sona erdi.'}),{'Content-Type':'application/json'});return;}
   if(body.after>=1){send(res,204);return;}
   const nonce=crypto.randomBytes(12),cipher=crypto.createCipheriv('aes-256-gcm',key,nonce);
   const packet=Buffer.concat([nonce,cipher.update(jpeg),cipher.final(),cipher.getAuthTag()]);
   send(res,200,packet,{'Content-Type':'application/octet-stream','X-Frame-Sequence':'1'});
  }else if(req.url==='/leave'){sessions.delete(body.id);send(res,200,'{"ok":true}',{'Content-Type':'application/json'});}
  else send(res,404,'');
 }catch(error){console.error('Mock backend error',error);send(res,500,'{"error":"Backend test failed"}',{'Content-Type':'application/json'});}
});
server.listen(0,'0.0.0.0');await once(server,'listening');
const ip=Object.values(os.networkInterfaces()).flat().find(x=>x.family==='IPv4'&&!x.internal)?.address||'127.0.0.1';
const url='http://'+ip+':'+server.address().port+'/';
const dir=fs.mkdtempSync('/tmp/ekran-chrome-');
const chromeBin=process.env.CHROME_BIN || ['google-chrome','google-chrome-stable','chromium','chromium-browser'].map(name=>spawnSync('which',[name],{encoding:'utf8'}).stdout?.trim()).find(Boolean);
assert(chromeBin,'Chrome binary is required for browser integration tests.');
const chrome=spawn(chromeBin,['--headless=new','--no-sandbox','--disable-dev-shm-usage','--no-proxy-server','--disable-gpu','--remote-debugging-port=0','--user-data-dir='+dir,'about:blank'],{stdio:['ignore','ignore','pipe']});
let buffer='';
const debug=await new Promise((resolve,reject)=>{
 const timer=setTimeout(()=>reject(Error('Chrome startup timeout')),15000);
 chrome.stderr.on('data',chunk=>{
   buffer+=chunk.toString();
   const found=buffer.match(/DevTools listening on ws:\/\/127\.0\.0\.1:(\d+)\//);
   if(found){clearTimeout(timer);resolve('http://127.0.0.1:'+found[1]);}
 });
 chrome.on('exit',code=>{clearTimeout(timer);reject(Error('Chrome exit '+code+' '+buffer.slice(-800)));});
});
let socket;
try{
 const page=await (await fetch(debug+'/json/new?'+encodeURIComponent(url),{method:'PUT'})).json();
 socket=new WebSocket(page.webSocketDebuggerUrl);
 await once(socket,'open');
 let seq=0;
 const pending=new Map(),exceptions=[];
 socket.addEventListener('message',event=>{
   const msg=JSON.parse(event.data);
   if(msg.method==='Runtime.exceptionThrown') exceptions.push(msg.params.exceptionDetails.text);
   if(msg.id&&pending.has(msg.id)){const p=pending.get(msg.id);pending.delete(msg.id);if(msg.error)p.reject(Error(JSON.stringify(msg.error)));else p.resolve(msg.result);}
 });
 const cdp=(method,params={})=>new Promise((resolve,reject)=>{const id=++seq;pending.set(id,{resolve,reject});socket.send(JSON.stringify({id,method,params}));});
 await cdp('Runtime.enable');
 const evaluate=async expression=>{const r=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});if(r.exceptionDetails)throw Error(JSON.stringify(r.exceptionDetails));return r.result.value;};
 const wait=async(expression,timeout=12000)=>{const start=Date.now();while(Date.now()-start<timeout){if(await evaluate(expression))return;await new Promise(r=>setTimeout(r,100));}throw Error('Wait timed out: '+expression+' status: '+await evaluate('document.getElementById("status")?.textContent'));};
 await wait('document.readyState==="complete" && typeof BridgeCrypto!=="undefined"');
 const style=await evaluate('({type:document.getElementById("pin").type,mask:getComputedStyle(document.getElementById("pin")).webkitTextSecurity,secure:isSecureContext})');
 console.log('Chrome browser:',style);
 assert.equal(style.type,'text');assert.equal(style.mask,'none');
 if(ip!=='127.0.0.1')assert.equal(style.secure,false);
 const submit=async code=>evaluate(`document.getElementById('pin').value='${code}';document.getElementById('pin').dispatchEvent(new Event('input'));document.getElementById('connect').click();true`);
 await submit('01234568');
 await wait('document.getElementById("status").textContent.includes("PIN yanlış")');
 assert.equal(await evaluate('document.getElementById("pin").value'),'01234568');
 await submit('01234567');
 await wait('document.getElementById("status").textContent==="Canlı bağlantı" && document.getElementById("screenImage").naturalWidth>0');
 assert.equal(await evaluate('document.getElementById("pin").value'),'01234567');
 assert.equal(await evaluate('document.getElementById("disconnect").textContent'),'Bağlantıyı Kes');
 await evaluate('document.getElementById("disconnect").click();true');
 await wait('document.getElementById("status").textContent==="Bağlantı kesildi."');
 assert.equal(await evaluate('document.getElementById("pin").value'),'01234567');
 assert(exceptions.length===0,exceptions.join(';'));
 console.log('Real Chromium: wrong PIN rejected; visible correct PIN; encrypted JPEG received and decoded; connection closed.');
}finally{socket?.close();chrome.kill();server.closeAllConnections();await new Promise(resolve=>server.close(resolve));}
