import mineflayer from 'mineflayer';
import { Vec3 } from 'vec3';

const host = process.env.MP_HOST || '127.0.0.1';
const port = parseInt(process.env.MP_PORT || '25565', 10);
const TARGET = new Vec3(8, 100, 8);

function make(name, delayMs) {
  setTimeout(() => {
    const bot = mineflayer.createBot({
      host,
      port,
      username: name,
      auth: 'offline',
      version: '1.18.1',
    });
    let last = null;
    bot.once('spawn', () => {
      console.log('SPAWNED', name, bot.entity && bot.entity.position ? bot.entity.position.toString() : '');
    });
    bot.on('error', (e) => console.log('ERROR', name, e.message));
    bot.on('kicked', (r) => console.log('KICKED', name, JSON.stringify(r)));
    setInterval(() => {
      try {
        const b = bot.blockAt(TARGET);
        const bn = b ? b.name : 'null';
        if (bn !== last) {
          console.log('BOT', name, 'block(8,100,8)=', bn, 'pos=', bot.entity ? bot.entity.position.toString() : '?');
          last = bn;
        }
      } catch (e) {
        // chunk not loaded yet
      }
    }, 1000);
  }, delayMs);
}

make('BotA', 0);
make('BotB', 5000);

setTimeout(() => {
  console.log('BOTS_EXIT');
  process.exit(0);
}, 180000);
