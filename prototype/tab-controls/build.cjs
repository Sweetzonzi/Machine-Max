const fs = require('node:fs');
const path = require('node:path');
const { gzipSync } = require('node:zlib');
const root = path.resolve(__dirname, '../..');
const dest = path.join(root, 'build/tab-preview');
const load = name => fs.readFileSync(path.resolve(__dirname, name), 'utf8').replaceAll('\r\n', '\n');
const assets = '../../src/main/resources/';
const ui = assets + 'assets/apricityui/apricity/machine_max/weapon_selector/';
const geo = name => JSON.parse(load(assets + 'spark_modules/Machine-Max_' + name + '.geo.json'))['minecraft:geometry'][0].bones;
const jeep = name => geo('Civilian/machine_max/models/part/jeep/jeep_' + name);
const locators = bones => Object.assign({}, ...bones.map(b => b.locators));
const chassis = jeep('chassis');
const sockets = locators(chassis);

function transform(point, bone) {
  if (!bone.rotation) return;
  for (let i = 0; i < 3; i++) {
    const r = bone.rotation[i] * (i === 1 ? 1 : -1) * Math.PI / 180;
    if (!r) continue;
    const a = (i+1)%3, b = (i+2)%3, p = bone.pivot;
    const x = point[a] - p[a], y = point[b] - p[b];
    point[a] = p[a] + Math.cos(r)*x - Math.sin(r)*y;
    point[b] = p[b] + Math.sin(r)*x + Math.cos(r)*y;
  }
}
function collect(parts, bones, socket) {
  const anchor = locators(bones).chassis_locator;
  const offset = anchor?.offset || anchor;
  const mirror = anchor?.rotation?.[1] === 180;
  const byName = new Map(bones.map(b => [b.name,b]));
  for (const bone of bones) {
    const chain = [];
    for (let node=bone; node; node=byName.get(node.parent)) chain.push(node);
    const internal = /^(collision_engine|collision_transmission|EngineHitBox|GunnerOpticsHitBox|CommanderOpticsHitBox|TurretAxisHitBox)$/.test(bone.name);
    const magazine = bone.name === 'Ammo30mmHitBox';
    if (!internal && !magazine && chain.some(n => /collision|interact|hitbox|antenna|_dark/i.test(n.name))) continue;
    const part = internal ? 'internal' : magazine ? 'magazine' :
      socket || (chain.some(n => n.name==='AllTurret') ? 'turret' : 'base');
    for (const cube of bone.cubes || []) {
      if (cube.size.some(v => v <= .03)) continue;
      const vertices = parts[part] ??= [];
      for (let n=0; n<8; n++) {
        const point = cube.origin.map((v,i) => v + (n & 1<<i ? cube.size[i] : 0));
        transform(point, cube);
        for (const b of chain) transform(point,b);
        for (let i=0; i<3; i++) {
          const local = socket ? sockets[socket][i] + (point[i]-offset[i]) * (mirror && i!==1 ? -1 : 1) : point[i];
          if (!Number.isFinite(local)) throw Error('无效模型坐标 ' + bone.name);
          vertices.push(Math.round(local * 32));
        }
      }
    }
  }
}
const models = { jeep:{}, gunner:{} };
collect(models.jeep,chassis);
collect(models.jeep,jeep('hull'),'hull');
for (const side of ['left','right']) for (const axle of ['front','back']) {
  collect(models.jeep,jeep('wheel_'+side),side+'_'+axle+'_wheel');
}
collect(models.gunner,geo('K17/k17/models/part/k17'));
for (const model of Object.values(models)) {
  for (const key in model) model[key] = Buffer.from(Int16Array.from(model[key]).buffer).toString('base64');
}
const data = gzipSync(JSON.stringify(models)).toString('base64');
const bundle = "window.vehicleParts = '" + data + "';\n";
fs.writeFileSync(path.join(__dirname,'parts.js'), bundle);
const live = load(ui+'weapon_selector.html').split('<body>')[1].split('</body>')[0].trim();
const page = load('index.html');
if (!page.includes(live)) throw Error('原型的 ws-stage 需要与游戏页面同步');
function embed(file) {
  const type = file.endsWith('.ttf') ? 'font/ttf' : 'image/webp';
  return 'data:' + type + ';base64,' + fs.readFileSync(path.resolve(__dirname,file)).toString('base64');
}
const standalone = page.replace(/<link rel="stylesheet" href="(.+?)">/g,
    (_,file) => '<style>'+ load(file).replace(/url\('(.+?)'\)/g, (_,img) => "url('" + embed(img) + "')") + '</style>')
  .replace(/<script src="(.+?)"><\/script>/g, (_,file) => '<script>'+load(file)+'</script>');
fs.mkdirSync(dest,{recursive:true});
fs.writeFileSync(path.join(dest,'Machine-Max-Tab.html'),standalone);
