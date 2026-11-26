import {chromium} from '../../web/node_modules/@playwright/test/index.mjs';
import {writeFileSync} from 'node:fs';
import {login,get,origin} from '../e2e/support.mjs';
const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH||undefined,args:['--no-sandbox']});
try{
 const senders=[];
 for(const user of ['johnny','sari']){
   const p=await login(browser,user),w=await get(p,'/me/wallet'),s=await get(p,'/session');
   if(BigInt(w.available)<5000n)throw Error('Fund both benchmark wallets with at least Rp5.000 first.');
   const cookies=await p.context().cookies(origin+'/api/v1/me/wallet');
   senders.push({cookie:cookies.map(c=>c.name+'='+c.value).join('; '),csrf:s.csrf,number:w.number});await p.context().close();
 }
 const out=senders.map((s,i)=>({cookie:s.cookie,csrf:s.csrf,recipient:senders[1-i].number}));
 writeFileSync(new URL('../../.runtime/load-sessions.json',import.meta.url),JSON.stringify(out),{mode:0o600});
 console.log('Ready: .runtime/load-sessions.json. Remove it after the local benchmark.');
}finally{await browser.close();}
