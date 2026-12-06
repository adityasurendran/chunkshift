import mineflayer from 'mineflayer';

const [, , name, portArg] = process.argv;
const port = parseInt(portArg, 10);
const bot = mineflayer.createBot({
  host: '127.0.0.1',
  port,
  username: name,
  auth: 'offline',
  version: '1.18.1',
});
bot.once('spawn', () => {
  console.log('SPAWNED', name, port, bot.entity && bot.entity.position ? bot.entity.position.toString() : '');
  setTimeout(() => process.exit(0), 2500);
});
bot.on('kicked', (r) => { console.log('KICKED', name, JSON.stringify(r)); process.exit(0); });
bot.on('error', (e) => console.log('ERROR', name, e.message));
setTimeout(() => { console.log('TIMEOUT', name, port); process.exit(1); }, 15000);
