const model = document.getElementById('ws-model');
const canvas = model.appendChild(document.createElement('canvas'));
const lines = document.getElementById('ws-callout').appendChild(document.createElement('canvas'));
const layer = document.createElement('canvas');
let models, project, yaw, pitch, zoom, drag;

async function loadParts() {
  const bytes = Uint8Array.from(atob(window.vehicleParts), c => c.charCodeAt(0));
  const inflated = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
  const data = await new Response(inflated).json();
  for (const obj of Object.values(data)) {
    for (const key in obj) obj[key] = new Int16Array(Uint8Array.from(atob(obj[key]), c => c.charCodeAt(0)).buffer);
  }
  models = data;
  drawModel();
}
function resetView() {
  yaw = 0; pitch = 84; zoom = 1;
  $('ws-view-hint').textContent = '俯视图 · 拖拽旋转 / 双击复位';
  drawModel();
}
const faces = [[0,1,3,2],[4,5,7,6],[0,1,5,4],[2,3,7,6],[0,2,6,4],[1,3,7,5]];
function drawModel() {
  if (!models || !model.clientWidth || !model.clientHeight) return;
  const w = canvas.width = layer.width = model.clientWidth;
  const h = canvas.height = layer.height = model.clientHeight;
  const ctx = canvas.getContext('2d');
  const mask = layer.getContext('2d');
  const a = yaw * Math.PI / 180, b = pitch * Math.PI / 180;
  const ca = Math.cos(a), sa = Math.sin(a), cb = Math.cos(b), sb = Math.sin(b);
  const rotate = (x,y,z) => [x*ca+z*sa, (z*ca-x*sa)*sb-y*cb];
  let x0=Infinity, x1=-Infinity, y0=Infinity, y1=-Infinity;
  const parts = Object.entries(scene==='gunner' ? models.gunner : models.jeep).map(([name,data]) => {
    const points = [];
    for (let i=0; i<data.length; i+=3) {
      const p = rotate(-data[i]/32,data[i+1]/32,data[i+2]/32);
      x0=Math.min(x0,p[0]); y0=Math.min(y0,p[1]);
      x1=Math.max(x1,p[0]); y1=Math.max(y1,p[1]);
      points.push(p);
    }
    return {name,points};
  });
  const f = Math.min((w-16)/(x1-x0),(h-16)/(y1-y0))*zoom;
  const ox = w/2-f*(x0+x1)/2, oy = h/2-f*(y0+y1)/2;
  project = (x,y,z) => {
    const [px,py] = rotate(x,y,z);
    return [ox+f*px,oy+f*py];
  };
  for (const {name,points} of parts) {
    mask.clearRect(0,0,w,h);
    mask.fillStyle = '#f2f4f0';
    for (let i=0;i<points.length;i+=8) {
      for (const face of faces) {
        mask.beginPath();
        for (const j of face) {
          const [x,y] = points[i+j];
          mask.lineTo(x*f+ox,y*f+oy);
        }
        mask.closePath();
        mask.fill();
      }
    }
    ctx.globalAlpha = name === 'magazine' ? .36 : name === 'internal' ? .15 : .105;
    ctx.drawImage(layer,0,0);
    const edge = document.createElement('canvas');
    edge.width=w; edge.height=h;
    const pen = edge.getContext('2d');
    for (const [dx,dy] of [[-1,0],[0,-1],[1,0],[0,1]]) pen.drawImage(layer,dx,dy);
    pen.globalCompositeOperation = 'destination-out';
    pen.drawImage(layer,0,0);
    ctx.globalAlpha = name === 'internal' ? .24 : .89;
    ctx.shadowBlur = 2; ctx.shadowColor = '#081210';
    ctx.drawImage(edge,0,0);
    ctx.shadowBlur = 0;
  }
  if (scene==='gunner') {
    for (const gun of weapons) {
      const [x,y] = project(...gun.muzzle);
      const [toX,toY] = project(gun.muzzle[0],gun.muzzle[1],22);
      ctx.fillStyle = gun.active ? '#f2f4f0' : '#242728';
      ctx.strokeStyle = ctx.fillStyle;
      ctx.lineWidth = gun.active ? 2 : 1;
      ctx.beginPath(); ctx.moveTo(x,y); ctx.lineTo(toX,toY); ctx.stroke();
      ctx.beginPath(); ctx.moveTo(x-4,y);ctx.lineTo(x,y+4);ctx.lineTo(x+4,y);ctx.lineTo(x,y-4);ctx.closePath();ctx.fill();
    }
  }
}
function outlineWeapon(row,gun) {
  lines.width = 1280;
  lines.height = viewport.clientHeight;
  if (!row || !project) return;
  const ctx = lines.getContext('2d');
  const frame = viewport.getBoundingClientRect(), area = model.getBoundingClientRect(), box = row.getBoundingClientRect();
  const [x,y] = project(...gun.muzzle);
  const tx = (area.left-frame.left)/scale+x, ty=(area.top-frame.top)/scale+y;
  const sx = (box.right-frame.left)/scale, sy = (box.top+box.height/2-frame.top)/scale;
  const top = Math.min(sy-46,ty-50,viewport.clientHeight*.18);
  ctx.beginPath();
  ctx.moveTo(sx,sy); ctx.lineTo(sx+10,sy); ctx.lineTo(sx+20,sy-10); ctx.lineTo(sx+20,top);
  ctx.lineTo(tx-72-ty+top,top); ctx.lineTo(tx-72,ty); ctx.lineTo(tx,ty);
  ctx.strokeStyle='#111412ad'; ctx.lineWidth=3; ctx.stroke();
  ctx.strokeStyle='#f2f4f0'; ctx.lineWidth=1; ctx.stroke();
  ctx.strokeRect(tx-10,ty-10,20,20);
  if (gun === weapons[0]) {
    const [mx,my] = project(1.6,45,35);
    const cx = (area.left-frame.left)/scale + mx, cy = (area.top-frame.top)/scale + my;
    const label = 'AP/HE 83/150';
    ctx.font = '11px MMField, sans-serif';
    const width = Math.ceil(ctx.measureText(label).width) + 10;
    ctx.fillStyle = '#0a0e10bf';
    ctx.fillRect(cx-width/2,cy-9,width,18); ctx.strokeRect(cx-width/2,cy-9,width,18);
    ctx.textAlign = 'center'; ctx.fillStyle = '#f2f4f0';
    ctx.fillText(label,cx,cy+4);
  }
}
model.onpointerdown = e => {
  if (e.button) return;
  drag = [e.clientX,e.clientY,yaw,pitch];
  model.setPointerCapture(e.pointerId);
};
model.onlostpointercapture = () => { drag = null; };
model.onpointermove = e => {
  if (!drag) return;
  yaw = drag[2]+(e.clientX-drag[0])*.75/scale;
  pitch = Math.min(89, Math.max(-85, drag[3]+(e.clientY-drag[1])*.65/scale));
  $('ws-view-hint').textContent = '自由视角 · 拖拽旋转 / 双击复位';
  drawModel();
};
model.onwheel = e => {
  e.preventDefault();
  zoom = Math.max(.55,Math.min(2.2,zoom*Math.exp(-Math.sign(e.deltaY)*.12)));
  drawModel();
};
model.ondblclick = resetView;
window.addEventListener('load', loadParts);
