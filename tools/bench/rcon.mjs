import net from 'net';

// Minimal RCON client: node rcon.mjs <port> <password> <command...>
const [, , portArg, pw, ...rest] = process.argv;
const cmd = rest.join(' ');
const port = parseInt(portArg, 10);

function pkt(id, type, body) {
  const b = Buffer.from(body, 'utf8');
  const len = b.length + 10;
  const buf = Buffer.alloc(len + 4);
  buf.writeInt32LE(len, 0);
  buf.writeInt32LE(id, 4);
  buf.writeInt32LE(type, 8);
  b.copy(buf, 12);
  buf.writeInt16LE(0, 12 + b.length);
  return buf;
}

const s = net.createConnection(port, '127.0.0.1');
let authed = false;
s.on('connect', () => s.write(pkt(1, 3, pw)));
s.on('data', (d) => {
  try {
    const len = d.readInt32LE(0);
    const id = d.readInt32LE(4);
    const type = d.readInt32LE(8);
    const body = d.slice(12, 4 + len - 2).toString('utf8');
    if (!authed) {
      authed = true;
      if (id === -1) {
        console.log('AUTH_FAIL');
        s.end();
      } else {
        s.write(pkt(2, 2, cmd));
      }
    } else {
      console.log(body);
      s.end();
    }
  } catch (e) {
    console.log('PARSE_ERR', e.message);
    s.end();
  }
});
s.on('error', (e) => {
  console.log('RCON_ERR', e.message);
  process.exit(1);
});
setTimeout(() => process.exit(0), 6000);
