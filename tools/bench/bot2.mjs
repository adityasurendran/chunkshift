import mineflayer from 'mineflayer';
const bot = mineflayer.createBot({host:'127.0.0.1',port:25565,username:'DemoJudge',auth:'offline',version:'1.21.11',hideErrors:false});
bot.on('login',()=>console.log('LOGIN'));
bot.once('spawn',()=>{console.log('SPAWNED');setTimeout(()=>{try{bot.quit()}catch{};process.exit(0)},4000)});
bot.on('end',(r)=>console.log('END',r));
bot.on('kicked',(r)=>console.log('KICKED',typeof r==='string'?r:JSON.stringify(r)));
bot.on('error',(e)=>console.log('ERROR',e.message));
setTimeout(()=>{console.log('TIMEOUT');process.exit(1)},20000);
