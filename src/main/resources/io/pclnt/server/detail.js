// Shared modern controls. The IE template never requests this script.
'use strict';
window.pclDetail=({ask,renderLog})=>{
  const $=id=>document.getElementById(id);
  function el(tag,cls='',text=''){
    const node=document.createElement(tag);
    if(cls)node.className=cls;
    node.textContent=text;
    return node;
  }
  function icon(key){
    const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');
    const ref=document.createElementNS(svg.namespaceURI,'use');
    svg.setAttribute('class','symbol '+key);
    svg.setAttribute('aria-hidden','true');
    ref.setAttribute('href','#i-'+key);
    svg.append(ref);return svg;
  }
  const error=e=>ask('操作未完成',e.message||String(e),{warning:true});
  function run(fn){return e=>Promise.resolve().then(()=>fn(e)).catch(error);}
  function button(label,fn,key,cls=''){
    const b=el('button',cls,cls.includes('mini')?'':label);
    b.type='button';b.title=label;b.setAttribute('aria-label',label);
    if(key)b.prepend(icon(key));
    b.onclick=run(fn);return b;
  }
  function field(parent,caption,input){
    const line=el('label','dialog-field');
    line.append(el('span','',caption),input);parent.append(line);return input;
  }
  function select(name,choices,value){
    const input=el('select');input.name=name;
    for(const [v,name] of choices)input.add(new Option(name,v));
    if(value!=null)input.value=String(value);return input;
  }
  function input(name,value,type='text',min,max){
    const i=el('input');i.type=type;i.name=name;i.value=value;
    if(type==='number'){i.min=min;i.max=max;i.required=true;}
    return i;
  }
  function note(text){
    let toast=$('toast');
    if(!toast){toast=el('output');toast.id='toast';document.body.append(toast);}
    toast.textContent=text;toast.hidden=false;
    clearTimeout(toast.timer);toast.timer=setTimeout(()=>toast.hidden=true,3100);
  }

  const choices=$('background-choices').content.querySelector('select');
  const appearance=$('appearance');
  const defaultBackground=choices.value;
  let background=defaultBackground;
  // An empty string is an explicit opt-out. Missing or obsolete selections use the default.
  try{background=localStorage.getItem('pcl-background')??defaultBackground;}catch{}
  function applyBackground(value){
    choices.value=value;
    if(choices.selectedIndex<0)choices.value=defaultBackground;
    value=choices.value;
    const builtin=choices.selectedOptions[0].hasAttribute('data-builtin');
    const landscape=document.querySelector('.landscape');
    landscape.hidden=!builtin;
    landscape.dataset.wallpaper=builtin?value:'';
    const image=$('wallpaper');
    image.hidden=!value||builtin;
    if(image.hidden)image.removeAttribute('src');
    else image.src='/?background='+encodeURIComponent(value);
    document.body.classList.toggle('with-wall',!!value);
  }
  $('wallpaper').onerror=()=>{applyBackground(defaultBackground);note('背景图片不可用，已恢复默认背景');};
  applyBackground(background);
  appearance.hidden=false;
  appearance.onclick=run(async()=>{
    const box=el('div');
    const options=field(box,'网页背景',choices.cloneNode(true));options.value=choices.value;
    box.append(el('p','muted','在主机的「开服 → 设置 → 基本」选择可用图片或文件夹。主机图片仅在登录后显示。'));
    const result=await ask('网页设置','',{action:'应用',content:box});
    if(!result)return;
    applyBackground(options.value);
    try{localStorage.setItem('pcl-background',options.value);}catch{}
  });
  if(!document.querySelector('.detail-page'))return;
  const csrf=document.querySelector('.top [name=csrf]').value;
  const id=new URL(location.href).searchParams.get('server');
  const page=document.body.dataset.page;
  const icons=['layout-dashboard','boxes','user','file-archive','settings'];
  document.querySelectorAll('.tabs a').forEach((link,index)=>link.firstElementChild?.replaceWith(icon(icons[index])));

  function uploadBody(form,files){
    const utf8=new TextEncoder();
    const int=n=>{const a=new DataView(new ArrayBuffer(4));a.setUint32(0,n);return a.buffer;};
    const prefix=utf8.encode(form.toString());
    const pieces=[int(prefix.length),prefix,int(files.length)];
    for(const f of files){
      const name=utf8.encode(f.webkitRelativePath||f.name);
      pieces.push(int(name.length),name,int(Math.floor(f.size/4294967296)),int(f.size),f);
    }
    return new Blob(pieces,{type:'application/x-pcl-upload'});
  }
  async function request(action,params,files){
    const form=new URLSearchParams({csrf,action,...params});
    const response=await fetch(location.pathname+location.search,{method:'POST',headers:{'X-PCL-Panel':'1'},
      credentials:'same-origin',body:files?uploadBody(form,files):form});
    if(response.status===401){location.reload();throw new Error('请重新登录');}
    if(!response.ok)throw new Error(await response.text()||'请求失败，请刷新重试');
    return response.json();
  }
  const inspect=(op,extra={})=>request('inspect',{op,...extra});
  let saving=false;
  async function change(title,params,options={},files){
    if(saving)return false;
    const {text='',check='',content,warning=false}=options;
    const result=await ask(title,text,{action:'确定',password:true,check,warning:warning||!!check,content});
    if(!result)return false;
    saving=true;
    note(files?'正在上传，请勿关闭网页…':'正在处理…');
    try{
      const values=Object.fromEntries(result);
      const response=await request('manage',{...params,...values},files);
      note(response.message);
      return true;
    }finally{saving=false;}
  }
  async function upload(scope,files){
    const entries=Array.from(files);
    if(!entries.length)return false;
    if(entries.length>100000||entries.reduce((total,f)=>total+f.size,0)>2147483648)throw new Error('单次最多上传 2 GiB、100000 个文件。');
    const multiplayer=scope==='multiplayerIcon';
    return change(multiplayer?'修改多人游戏列表图标':scope==='icon'?'修改服务器显示图标':scope==='worlds'?'导入存档':'从文件安装',{op:'upload',scope},
      {text:entries.length>1?'已选择 '+entries.length+' 个文件':entries[0].name,
       check:multiplayer?'确认替换服务器的 server-icon.png':scope==='icon'?'确认使用此图片作为列表图标':'已确认文件来源可信，允许将文件安装到此服务器'},entries);
  }
  function pick(scope,types,callback,folder=false){
    const picker=el('input');picker.type='file';picker.multiple=scope!=='icon'&&scope!=='multiplayerIcon';
    if(folder)picker.webkitdirectory=true;else picker.accept=types;
    picker.onchange=run(async()=>{if(await upload(scope,picker.files))await callback();});
    picker.click();
  }
  async function directory(target,title='服务器文件夹'){
    const rows=await inspect('directory',{target});
    const files=el('div','file-list');
    for(const item of rows){
      const entry=el('div','',item.name);
      entry.prepend(icon(item.directory?'folder-open':'file-input'));files.append(entry);
    }
    await ask(title,rows.length?'主机目录 · '+rows.length+' 项':'目录为空或尚未生成',{content:files});
  }
  const helpers={$,el,icon,run,note,error,button,field,select,input,inspect,change,upload,pick,directory,ask};
  if(page==='manage'){window.pclLibrary(helpers);return;}
  if($('multiplayer-icon'))$('multiplayer-icon').onclick=()=>pick('multiplayerIcon','image/*,.ico,.icon',()=>{});
  if(page!=='overview')return;

  const chart=$('chart'), ctx=chart.getContext('2d');
  const keys=['cpu','heap','ram','tps','players'];
  let data=null,history=[],stride=1,clock=0,logText='',timer,loading=false,reset=false;
  const numbers=[],swatches=[];
  function display(n,i){
    if(n==null||n<0)return '—';
    return i===4?Math.round(n)+' 人':i===3?n.toFixed(2):n.toFixed(1)+'%';
  }
  const duration=(seconds)=>{
    const fmt=n=>String(Math.floor(n)).padStart(2,'0');
    return [fmt(seconds/86400),fmt(seconds/3600%24),fmt(seconds/60%60),fmt(seconds%60)].join(':');
  };
  function draw(){
    if(!data)return;
    const w=chart.clientWidth,h=chart.clientHeight-16,ratio=window.devicePixelRatio||1;
    if(w<50||h<25)return;
    chart.width=Math.round(w*ratio);chart.height=Math.round((h+16)*ratio);
    ctx.scale(ratio,ratio);
    const ink=getComputedStyle(chart).color;
    ctx.fillStyle=ctx.strokeStyle=ink;
    ctx.globalAlpha=.035;ctx.fillRect(0,0,w,h);
    ctx.globalAlpha=.19;ctx.beginPath();
    for(let i=0;i<=12;i++){let x=Math.floor((w-1)*i/12)+.5;ctx.moveTo(x,0);ctx.lineTo(x,h);}
    for(let i=0;i<=6;i++){let y=Math.floor((h-1)*i/6)+.5;ctx.moveTo(0,y);ctx.lineTo(w,y);}
    ctx.stroke();ctx.globalAlpha=1;
    const span=data.seconds*1000,edge=data.now-span;
    let first=true;
    keys.forEach((key,i)=>{
      if(!(data.mask&(1<<i)))return;
      const full=i===3?20:i===4?Math.max(data.max,1):100;
      ctx.fillStyle=ctx.strokeStyle=data.colors[i];ctx.lineWidth=1.6;
      let last=null;
      ctx.beginPath();
      for(const sample of history){
        const value=sample[key];
        if(value<0||value==null){last=null;continue;}
        const x=1+(w-2)*(sample.time-edge)/span,y=1+(h-2)*(1-Math.min(1,value/full));
        if(!last||sample.time-last.time>stride*data.interval*1500+500)ctx.moveTo(x,y);
        else ctx.lineTo(x,y);
        last={x,y,time:sample.time};
      }
      ctx.stroke();
      if(first){
        let previous=null;
        ctx.globalAlpha=.085;
        for(const point of history){
          if(point[key]==null||point[key]<0){previous=null;continue;}
          const x=1+(w-2)*(point.time-edge)/span,y=1+(h-2)*(1-Math.min(1,point[key]/full));
          if(previous&&point.time-previous.time<=stride*data.interval*1500+500){
            ctx.beginPath();ctx.moveTo(previous.x,h);ctx.lineTo(previous.x,previous.y);ctx.lineTo(x,y);ctx.lineTo(x,h);ctx.fill();
          }
          previous={x,y,time:point.time};
        }
        ctx.globalAlpha=1;
      }
      if(last){ctx.beginPath();ctx.arc(last.x,last.y,2,0,Math.PI*2);ctx.fill();}
      first=false;
    });
    ctx.fillStyle=ink;ctx.font='10px "Segoe UI","Microsoft YaHei",sans-serif';
    ctx.fillText('0%',0,h+13);ctx.textAlign='right';ctx.fillText('100%',w-4,12);ctx.fillText('现在',w,h+13);
    if(!history.length){ctx.textAlign='center';ctx.font='12px "Microsoft YaHei",sans-serif';ctx.fillText(data.active?'正在采集数据…':'启动服务器后显示实时负载',w/2,h/2);}
  }
  new ResizeObserver(draw).observe(chart);
  new MutationObserver(draw).observe(document.documentElement,{attributes:true,attributeFilter:['data-theme']});
  chart.onpointermove=e=>{
    if(!data||!history.length)return;
    const tip=$('point');
    const time=data.now-data.seconds*1000*(1-e.offsetX/chart.clientWidth);
    const nearest=history.reduce((a,b)=>Math.abs(a.time-time)<Math.abs(b.time-time)?a:b);
    if(Math.abs(nearest.time-time)>stride*data.interval*1500){tip.hidden=true;return;}
    tip.textContent=[new Date(nearest.time).toLocaleTimeString(),...keys.map((k,i)=>data.labels[i]+'  '+display(nearest[k],i))].join('\n');
    tip.hidden=false;tip.style.left=Math.max(0,Math.min(chart.clientWidth-tip.offsetWidth,e.offsetX+10))+'px';
  };
  chart.onpointerleave=()=>{$('point').hidden=true;};

  function show(current){
    if(!data){
      current.labels.forEach((heading,i)=>{
        let item=el('div'),text=el('span','',heading);
        const swatch=el('i');swatch.style.background=current.colors[i];swatches.push(swatch);
        text.append(swatch);const value=el('b');numbers.push(value);
        item.append(text,value);$('legend').append(item);
      });
    }
    data=current;clock=Date.now();
    const s=data.seconds;
    $('range').textContent='最近 '+(s===60?'60 秒':s%3600===0?s/3600+' 小时':s/60+' 分钟');
    keys.forEach((k,i)=>{
      numbers[i].textContent=display(data.load?.[k],i);
      swatches[i].style.opacity=data.mask&(1<<i)?1:.25;
    });
    draw();
    document.querySelector('.detail-name').textContent='服务器详情 - '+data.name;
    for(const key of ['name','type','state','max','address','tps','version'])$('info-'+key).textContent=data[key]??'—';
    $('info-memory').textContent=data.memory>0?data.memory+' MiB':'—';
    $('info-latency').textContent=data.latency>=0?data.latency+' ms':'—';
    $('info-tps').dataset.rank=['稳定','较为稳定','较小波动','较大波动','卡顿','十分卡顿'].indexOf(data.tps);
    updateClock();
    const extension=$('extension-folder');
    extension.disabled=!data.extensions;
    extension.replaceChildren(icon(data.extensions==='plugins'?'puzzle':'package'),data.extensions==='plugins'?'服务器插件文件夹':'服务器 Mods 文件夹');
    $('restart').disabled=!data.ready;
    const toggle=$('toggle'),starting=data.state==='正在启动',stopping=data.state==='正在关闭';
    toggle.disabled=starting||stopping;
    toggle.replaceChildren(starting?el('i','spinner'):icon('power'),starting?'开启中':stopping?'关闭中':data.ready?'关闭服务器':'开启服务器');
    document.querySelectorAll('.drop').forEach(b=>{b.disabled=!data.active;});
    if(!data.active)closeMenus();
    const text=data.log.join('\n')||'暂无输出';
    if(text!==logText){renderLog(text);logText=text;}
    $('command').querySelectorAll('button,input').forEach(item=>item.disabled=!data.ready);
    $('live-status').textContent='';
  }
  function updateClock(){
    if(data)$('uptime').textContent=data.active?duration(data.uptime+Math.floor((Date.now()-clock)/1000)):'未启动';
  }
  setInterval(updateClock,1000);
  async function refresh(all=false){
    reset=reset||all;
    if(loading)return;
    clearTimeout(timer);
    loading=true;
    try{
      const since=reset||!history.length?0:history[history.length-1].time;
      reset=false;
      const current=await inspect('live',{since});
      if(since && (current.seconds!==data.seconds||current.interval!==data.interval)){reset=true;return;}
      if(!since){history=[];stride=current.stride||1;}
      history=history.concat(current.samples).filter(s=>s.time>=current.now-current.seconds*1000);
      show(current);
    }catch(e){
      $('live-status').textContent='刷新失败，正在重试';
      if(!data)$('range').textContent=e.message;
    }finally{
      loading=false;
      if(!document.hidden)timer=setTimeout(()=>refresh(),reset?0:Math.min(data?.interval||3,2)*1000);
    }
  }
  document.addEventListener('visibilitychange',()=>{if(document.hidden)clearTimeout(timer);else refresh(true);});
  refresh();
  async function records(){
    const box=el('div'),bar=el('div','time-bar'),table=el('div','history');
    const now=new Date(),date=input('date',new Date(Date.now()-now.getTimezoneOffset()*60000).toISOString().slice(0,10),'date');
    const hour=select('hour',Array.from({length:24},(_,i)=>[i,i+' 时']),now.getHours());
    bar.append(date,hour,el('span','muted','本地时间'));box.append(bar,table);
    let seq=0;
    async function read(){
      let ticket=++seq;
      if(!date.value)return;
      const from=new Date(date.value+'T'+hour.value.padStart(2,'0')+':00:00').getTime();
      table.textContent='正在读取…';
      try{
        const samples=await inspect('history',{from});
        if(ticket!==seq)return;
        if(!samples.length){table.textContent='本时段没有记录';return;}
        const grid=el('table'),head=grid.createTHead().insertRow(),body=grid.createTBody();
        for(const name of ['时间',...data.labels])head.append(el('th','',name));
        for(const s of samples){
          const row=body.insertRow();row.insertCell().textContent=new Date(s.time).toLocaleTimeString();
          keys.forEach((key,i)=>row.insertCell().textContent=display(s[key],i));
        }
        table.replaceChildren(grid);table.scrollTop=table.scrollHeight;
      }catch(e){table.textContent=e.message;}
    }
    date.onchange=hour.onchange=read;read();
    await ask('往期负载记录','',{content:box,wide:true});
  }
  $('chart-settings').append(icon('settings'));
  $('chart-settings').onclick=run(async()=>{
    if(!data)return;
    const box=el('div'),lines=el('div','curve-choices');
    const checks=data.labels.map((label,i)=>{
      const check=input('line'+i,'1','checkbox');check.checked=!!(data.mask&(1<<i));
      const l=el('label','',label);l.prepend(check);
      l.style.borderColor=data.colors[i];lines.append(l);return check;
    });
    box.append(lines);
    const interval=field(box,'刷新间隔（秒）',input('interval',data.interval,'number',1,60));
    const range=el('div','time-bar'),amount=input('amount',1,'number',1,1440);
    const unit=select('unit',[[60,'分钟'],[3600,'小时']],data.seconds%3600?60:3600);
    amount.value=data.seconds/Number(unit.value);
    unit.onchange=()=>amount.max=86400/Number(unit.value);unit.onchange();
    range.append(amount,unit);field(box,'显示最近',range);
    const days=field(box,'历史保留（天）',input('days',data.days,'number',1,365));
    let historyRequested=false;
    box.append(button('往期记录',()=>{historyRequested=true;$('dismiss').click();},'file-archive'));
    const answer=await ask('实时负载设置','最多显示 24 小时，缩短保留时间会清理过期记录。',{content:box,action:'保存'});
    if(historyRequested)return records();
    if(!answer)return;
    const mask=checks.reduce((v,c,i)=>v|(c.checked?1<<i:0),0);
    if(!mask)throw new Error('至少选择一条曲线');
    if(await change('保存负载设置',{op:'chart',mask,seconds:amount.value*unit.value,days:days.value,interval:interval.value},
      {text:'刷新间隔和保存期限会同步到主机上的这台服务器。'}))refresh(true);
  });
  document.querySelectorAll('[data-edit]').forEach(b=>{
    const key=b.dataset.edit;
    if(key==='address')b.append(icon('settings'));
    b.onclick=run(async()=>{
      if(!data)return;
      const box=el('div'),isMax=key==='max-players';
      const entry=input('value',isMax?data.max:data[key],isMax?'number':'text',1,999999999);
      if(key==='name')entry.required=true;
      entry.maxLength=key==='name'?80:256;
      box.append(entry);
      if(isMax){
        const warning=el('p','warn','超过建议的 '+data.limit+' 人需要更多内存和更强的 CPU 单核性能，可能导致卡顿或崩溃。');
        entry.oninput=()=>warning.hidden=Number(entry.value)<=data.limit;entry.oninput();box.append(warning);
      }
      if(await change(b.title||b.textContent,{op:'profile',target:key},{content:box}))refresh();
    });
  });
  function closeMenus(){
    document.querySelectorAll('.force').forEach(b=>b.hidden=true);
    document.querySelectorAll('.drop').forEach(b=>b.setAttribute('aria-expanded','false'));
  }
  document.addEventListener('click',e=>{if(!e.target.closest('.drop'))closeMenus();});
  document.addEventListener('keydown',e=>{if(e.key==='Escape')closeMenus();});
  document.querySelectorAll('.drop').forEach(b=>{
    b.onclick=()=>{const open=b.nextElementSibling.hidden;closeMenus();b.nextElementSibling.hidden=!open;b.setAttribute('aria-expanded',String(open));};
  });
  document.querySelectorAll('.force').forEach(b=>b.onclick=run(async()=>{
    if(await change(b.textContent,{op:b.dataset.op},{text:data.name,check:'我已了解强制操作可能导致存档及玩家数据丢失或损坏'}))refresh();
  }));
  $('restart').prepend(icon('refresh-cw'));
  $('restart').onclick=run(async()=>{if(await change('重启服务器',{op:'restart'},{warning:true,text:data.name}))refresh();});
  $('toggle').onclick=run(async()=>{
    const action=data.active?'stop':'start';
    if(await ask(action==='start'?'开启服务器':'关闭服务器',data.name,{action:'确定',warning:action==='stop'})){
      $('toggle').disabled=true;
      try{await request(action,{id});}finally{refresh();}
    }
  });
  $('root-folder').prepend(icon('folder-open'));
  $('root-folder').onclick=run(()=>directory('root'));
  $('extension-folder').onclick=run(()=>directory(data.extensions,$('extension-folder').textContent));
  $('config').prepend(icon('file-input'));
  $('config').onclick=()=>location.href='?server='+id+'&tab=settings#server-config';
  $('change-icon').prepend(icon('image'));
  $('change-icon').onclick=run(async()=>{
    if(!data)return;
    const choice=select('value',[['A','默认图标 Duke-A'],['B','默认图标 Duke-B'],['server','多人游戏列表图标'],['world','当前存档图标'],['custom','自定义图片…']],data.icon);
    if(!await ask('修改服务器显示图标','仅修改启动器列表图标。',{content:choice,action:'继续'}))return;
    if(choice.value==='custom')return pick('icon','image/*',()=>refresh());
    if(await change('修改服务器显示图标',{op:'icon',value:choice.value},{text:choice.selectedOptions[0].textContent}))refresh();
  });
  $('command').onsubmit=e=>{
    e.preventDefault();
    const line=e.target.querySelector('input');
    if(!line.value.trim())return;
    change('发送命令',{op:'command',value:line.value},{text:line.value}).then(ok=>{if(ok){line.value='';refresh();}}).catch(error);
  };
};
