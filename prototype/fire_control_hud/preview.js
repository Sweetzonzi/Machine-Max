const get=id=>document.getElementById(id);
const modes=document.querySelectorAll('[data-mode]');
const zooms=document.querySelectorAll('[data-zoom]');
const speed=get('speed');
const align=get('align');
const trim=get('trim');
const states={
  free:['普通瞄准','小圈追赶大圈。绿色实心点随实际弹道移动。'],
  follow:['跟踪微调','大圈与菱形同心时微调为零。虚线始终指向菱形。'],
  look:['保锁观察','大圈随观察方向移动。炮塔追上后，小圈与菱形的偏差反映保留的微调。']
};
let mode='follow', zoom=innerWidth<600?1:2;
function drawGuide(dx,dy){
  const el=get('link'),length=Math.hypot(dx,dy);
  const start=length/Math.max(Math.abs(dx)/24,Math.abs(dy)/8);
  const width=length-start-10;
  el.style.display=width>=6?'block':'none';
  if(width<6)return;
  const center=(start+width/2)/length;
  el.style.width=width+'px';
  el.style.left=(772+dx*center-width/2)+'px';
  el.style.top=(364+dy*center)+'px';
  el.style.transform='rotate('+Math.atan2(dy,dx)+'rad)';
}
function update(){
  const amt=1-Number(align.value)/100;
  const point=(id,x,y,show)=>{
    let el=get(id);
    el.style.display=show?'block':'none';
    el.style.left=(752+x)+'px';el.style.top=(345+y)+'px';
  };
  const locked=mode!=='free';
  const sx=-Number(speed.value),sy=-26;
  const offset=Number(trim.value)*.45;
  const ax=locked?sx+offset:-34,ay=locked?sy-offset*.4:-12;
  const bx=ax+amt*79,by=ay+amt*48;
  const hy=by+26;
  const dot=locked&&(Math.hypot(bx,hy)<18||Math.hypot(bx-sx,hy-sy)<18);
  get('world').style.transform='scale('+zoom+')';
  get('lock').style.display=locked?'block':'none';
  point('intent',mode==='look'?65:ax,mode==='look'?-43:ay,true);
  point('bore',bx,by,true);
  get('bore').classList.toggle('aligned',amt<.1);
  point('solution',sx,sy,locked);
  point('pinpoint',bx,hy,dot);
  point('impact',bx,hy,!dot);
  get('motion').hidden=!locked;
  get('adjustment').hidden=mode!=='follow';
  if(locked)drawGuide(sx,sy);
  else get('link').style.display='none';
  const [view,caption]=states[mode];
  get('view').textContent=view;
  get('caption').textContent=caption;
  get('meaning').textContent=mode==='look'?'观察方向':'瞄准意图';
  document.querySelector('output[for=trim]').textContent=trim.value+'%';
  document.querySelector('output[for=align]').textContent=align.value+'%';
  document.querySelector('output[for=speed]').textContent=speed.value+'%';
  for(const b of modes)b.setAttribute('aria-pressed',String(b.dataset.mode===mode));
  for(const b of zooms)b.setAttribute('aria-pressed',String(Number(b.dataset.zoom)===zoom));
  for(const row of document.querySelectorAll('[data-icon]')) row.dataset.live=String(get(row.dataset.icon).style.display==='block'||(dot&&row.dataset.icon==='impact'));
}
for(const b of modes)b.onclick=()=>{mode=b.dataset.mode;update()};
for(const b of zooms)b.onclick=()=>{zoom=Number(b.dataset.zoom);update()};
align.oninput=speed.oninput=trim.oninput=update;
update();
