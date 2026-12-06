import mineflayer from 'mineflayer';
import { Vec3 } from 'vec3';

const bot = mineflayer.createBot({
  host: '127.0.0.1',
  port: 25565,
  username: 'CrossBot',
  auth: 'offline',
  version: '1.18.1',
});
const targets = [new Vec3(8, 100, 8), new Vec3(8, 101, 8)];
const last = {};
bot.once('spawn', () => console.log('SPAWNED CrossBot', bot.entity && bot.entity.position ? bot.entity.position.toString() : ''));
bot.on('error', (e) => console.log('ERROR', e.message));
bot.on('kicked', (r) => console.log('KICKED', JSON.stringify(r)));
setInterval(() => {
  targets.forEach((t, i) => {
    try {
      const b = bot.blockAt(t);
      const n = b ? b.name : 'null';
      if (last[i] !== n) {
        last[i] = n;
        console.log(`BOT CrossBot (${t.x},${t.y},${t.z})= ${n}`);
      }
    } catch (e) {}
  });
}, 1000);
setTimeout(() => { console.log('EXIT'); process.exit(0); }, 150000);
