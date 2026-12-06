import mineflayer from 'mineflayer';

const bot = mineflayer.createBot({
  host: '127.0.0.1',
  port: 25565,
  username: process.argv[2] || 'DemoJudge',
  auth: 'offline',
  version: '1.21.11',
});

bot.once('spawn', () => {
  console.log('SPAWNED', bot.entity && bot.entity.position ? bot.entity.position.toString() : '');
  setTimeout(() => { try { bot.quit(); } catch {} process.exit(0); }, 6000);
});
bot.on('kicked', (reason) => console.log('KICKED', JSON.stringify(reason)));
bot.on('error', (err) => console.log('ERROR', err.message));
setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 25000);
