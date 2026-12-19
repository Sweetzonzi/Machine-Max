const get=id=>document.getElementById(id);
const modes=document.querySelectorAll('[data-mode]');
const zooms=document.querySelectorAll('[data-zoom]');
const speed=get('speed');
const align=get('align');
const states={
  impact:['未锁定','绿点落在弹道首次接触的位置。下方的尖角让它在亮背景上也容易辨认。','高低'],
  pair:['第三人称','虚线从红色锁定点指向绿色提前点。微调炮口，让冷白十字落入绿尖角之间。','微调'],
  scope:['炮镜','四个绿尖角组成活动准星。将白色中心点移到红色锁定标记中央。','微调'],
  auto:['自动补偿','空心菱形是补偿方向。炮管转动时，实心落点与冷白十字随实际指向移动。','随动']
};
let mode='pair', zoom=innerWidth<600?1:2;
function drawGuide(ax,ay,bx,by,gap){
  const el=get('link'),dx=bx-ax,dy=by-ay;
  const width=Math.hypot(dx,dy)-gap*2;
  el.style.display=width>=12?'block':'none';
  el.style.width=Math.max(0,width)+'px';
  el.style.left=(772+(ax+bx-width)/2)+'px';
  el.style.top=(364+(ay+by)/2)+'px';
  el.style.transform='rotate('+Math.atan2(dy,dx)+'rad)';
}
function update(){
  const amt=1-Number(align.value)/100;
  const point=(id,x,y,show)=>{
    let el=get(id);
    el.style.display=show?'block':'none';
    el.style.left=(752+x)+'px';el.style.top=(345+y)+'px';
  };
  const dual=mode==='pair'||mode==='auto';
  const dx=77*amt,dy=42*amt;
  const sx=-1.24*Number(speed.value),sy=sx*10/93;
  const compact=Math.hypot(dx,dy)<30;
  const dot=mode==='auto'&&dy*.95<18;
  get('world').style.transform='scale('+zoom+')';
  get('lock').style.display=mode==='impact'?'none':'block';
  point('target',sx,sy,dual);
  point('shot',sx+dx,sy+dy,dual);
  point('solution',sx,sy-31,mode==='auto');
  point('pipper',dx,dy,mode==='scope');
  get('pipper').classList.toggle('fc-near',compact);
  point('pinpoint',sx+dx,sy+dy*1.95,dot);
  point('impact',mode==='impact'?-43:sx+dx,mode==='impact'?amt*80-35:sy+dy*1.95,mode==='impact'||(mode==='auto'&&!dot));
  get('motion').hidden=!dual;
  if(dual)drawGuide(0,0,sx,sy,24);
  else get('link').style.display='none';
  const [view,caption,control]=states[mode];
  get('view').textContent=view;
  get('caption').textContent=caption;
  get('control').textContent=control;
  document.querySelector('output[for=align]').textContent=align.value+'%';
  document.querySelector('output[for=speed]').textContent=speed.value+'%';
  for(const b of modes)b.setAttribute('aria-pressed',String(b.dataset.mode===mode));
  for(const b of zooms)b.setAttribute('aria-pressed',String(Number(b.dataset.zoom)===zoom));
  for(const row of document.querySelectorAll('[data-icon]')) row.dataset.live=String(get(row.dataset.icon).style.display==='block'||(dot&&row.dataset.icon==='impact'));
}
for(const b of modes)b.onclick=()=>{mode=b.dataset.mode;update()};
for(const b of zooms)b.onclick=()=>{zoom=Number(b.dataset.zoom);update()};
align.oninput=speed.oninput=update;
update();
