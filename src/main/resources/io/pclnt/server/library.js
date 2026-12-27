'use strict';
window.pclLibrary=({$,el,icon,run,note,error,button,field,select,input,inspect,change,upload,pick,directory,ask})=>{
  const root=$('resources'),bulk=$('bulk'),query=$('resource-search');
  const order=new Map(),filters=new Map(),selected=new Set();
  let view,scope='',otherWorld='',timer,generation=0;
  const date=n=>new Date(n).toLocaleDateString();
  const mini=(title,key,fn)=>button(title,fn,key,'mini');
  const size=n=>n>=1048576?(n/1048576).toFixed(2)+' MiB':(n/1024).toFixed(1)+' KiB';
  const text=(term,...values)=>!term||values.join(' ').toLocaleLowerCase().includes(term);
  const term=()=>query.value.trim().toLocaleLowerCase();
  const targetList=rows=>rows.map(r=>r.id).join('\n');
  function clear(){selected.clear();scope='';}
  function refresh(){clear();return load(true);}
  async function load(force=false){
    clearTimeout(timer);
    const ticket=++generation;
    try{
      const result=await inspect('resources',{refresh:force?'1':'0',scope:otherWorld});
      if(ticket!==generation)return;
      view=result;
      $('restart-notice').hidden=!view.active;
      if(view.cards.some(card=>card.pending))timer=setTimeout(()=>{if(!document.hidden)load();},2500);
      render();
    }catch(e){
      if(ticket!==generation)return;
      if(!view)root.replaceChildren(el('div','card',e.message),button('重新加载',refresh,'refresh-cw'));
      else note(e.message);
    }
  }
  document.addEventListener('visibilitychange',()=>{if(!document.hidden)load();});
  query.oninput=()=>{clear();render();};
  function render(){
    if(!view)return;
    const scroll=window.scrollY;
    const nodes=[];
    if(!otherWorld)nodes.push(worlds());
    else nodes.push(button('返回全部资源',()=>{otherWorld='';query.value='';return refresh();},'folder-open'));
    for(const card of view.cards)nodes.push(resources(card));
    if(!view.bedrock&&!view.cards.some(c=>c.scope.startsWith('world:'))&&!otherWorld){
      const empty=el('div','card');empty.append(el('h1','','数据包'),el('span','muted','请先启动服务器生成存档，或导入并切换到已有存档。'));nodes.push(empty);
    }
    root.replaceChildren(...nodes);
    updateBulk();
    window.scrollTo(0,scroll);
    requestAnimationFrame(()=>root.classList.add('loaded'));
  }
  function header(title,pending=false){
    const head=el('div','card-head');head.append(el('h1','',title));
    if(pending)head.append(el('span','muted','正在检测更新…'));
    head.append(mini('刷新'+title,'refresh-cw',refresh));
    return head;
  }
  function picture(row,key){
    if(!row.icon)return icon(key);
    const img=el('img');img.alt='';img.src=row.icon;img.loading='lazy';
    img.onerror=()=>img.replaceWith(icon(key));return img;
  }
  function line(image,name,subtitle,version,actions){
    const row=el('div','resource-row'),art=el('div','art'),body=el('div','row-copy');
    const title=el('div','row-title',name);
    if(version)title.append(el('small','',version));
    art.append(image);
    body.append(title,el('div','row-subtitle',subtitle));body.title=[name,version,subtitle].filter(Boolean).join('\n');
    row.append(art,body,actions);row.tabIndex=0;
    row.onkeydown=e=>{if(e.target===row&&['Enter',' '].includes(e.key)){e.preventDefault();row.click();}};
    actions.onclick=e=>e.stopPropagation();
    return row;
  }
  function sorter(key,options){
    const name=order.get(key)||options[0];
    const menu=select('sort',options.map(label=>[label,'排序：'+label]),name);
    menu.setAttribute('aria-label','排序');
    menu.onchange=()=>{order.set(key,menu.value);render();};
    const label=el('label','sorter');label.append(icon('arrow-up-down'),menu);return label;
  }
  function sortRows(rows,key){
    const mode=order.get(key);
    const prop=({'创建时间':'created','修改时间':'modified','文件大小':'size','标签数量':'tags'})[mode];
    const count=r=>prop==='tags'?r.tags?.length||0:r[prop]||0;
    rows.sort((a,b)=>prop?count(b)-count(a):String(mode==='文件名'?a.file||a.name:a.name)
      .localeCompare(mode==='文件名'?b.file||b.name:b.name,'zh',{numeric:true}));
    return rows;
  }
  async function act(title,args,options){
    if(await change(title,args,options))await refresh();
  }
  async function rename(row){
    const entry=input('value',row.file||row.name);entry.required=true;entry.maxLength=80;
    await act('重命名',{op:'rename',target:row.id},{text:'请输入新名称，文件需保留原扩展名。',content:entry});
  }
  function remove(row){
    return act('移到回收站？',{op:'trash',target:row.id},{text:row.file||row.name,check:'确认移除此条目'});
  }
  function enableDrop(card,key){
    card.addEventListener('dragover',e=>{e.preventDefault();card.classList.add('dragging');});
    card.addEventListener('dragleave',()=>card.classList.remove('dragging'));
    card.ondrop=e=>{
      e.preventDefault();card.classList.remove('dragging');
      upload(key,e.dataTransfer.files).then(ok=>ok&&refresh()).catch(error);
    };
  }
  function worlds(){
    const card=el('div','card library'),tools=el('div','tools');
    const rows=sortRows(view.worlds.filter(w=>text(term(),w.name)),'worlds');
    const head=header('存档 ('+rows.length+')');
    head.insertBefore(sorter('worlds',['文件名','创建时间','修改时间']),head.lastChild);
    const chooseFiles=()=>pick('worlds',view.bedrock?'.zip,.mcworld':'.zip',refresh);
    const chooseFolder=()=>pick('worlds','',refresh,true);
    tools.append(button('导入存档',async()=>{
      const method=select('format',[['archive','压缩包'],['folder','存档文件夹']]);
      if(await ask('导入存档','已有同名存档会保留。文件夹内应包含 level.dat。',{action:'选择',content:method}))
        method.value==='archive'?chooseFiles():chooseFolder();
    },null,'accent'),button('粘贴剪贴板文件',async()=>{
      const zone=el('textarea','paste-box');zone.placeholder='在此按 Ctrl + V 粘贴存档压缩包';
      let files=[];
      zone.onpaste=e=>{
        e.preventDefault();files=Array.from(e.clipboardData.files);
        if(files.length){zone.value=files.map(f=>f.name).join('\n');$('approve').click();}
        else zone.placeholder='浏览器未提供文件，请点击下方按钮选择压缩包。';
      };
      const answer=ask('粘贴剪贴板文件','也可以把存档压缩包拖放到存档卡片。',{content:zone,action:'选择压缩包'});
      zone.focus();
      if(await answer){if(!files.length)chooseFiles();else if(await upload('worlds',files))await refresh();}
    }),button('打开存档文件夹',()=>directory('worlds','存档文件夹')));
    if(!view.bedrock)tools.append(button('下载新资源',()=>browse('worlds')));
    card.append(head,tools);enableDrop(card,'worlds');
    for(const w of rows){
      const actions=el('div','row-actions');
      const activate=mini('切换存档','play',()=>act('切换服务器存档',{op:'activate',target:w.id},
        {text:'切换到「'+w.name+'」，下次启动服务器时生效。'}));
      activate.disabled=w.current;
      const trash=mini('删除','trash-2',()=>remove(w));trash.disabled=w.current||view.active;
      const copy=mini('复制存档','copy',()=>act('复制存档',{op:'worldCopy',target:w.id},{text:w.name+' · 在主机保留副本'}));
      copy.disabled=view.active;
      const edit=mini('重命名','pencil',()=>rename(w));edit.disabled=view.active;
      actions.append(mini('打开文件位置','folder-open',()=>directory('save:'+w.id,w.name)),trash,copy,
        mini('详情','info',()=>worldInfo(w)),edit,activate);
      const row=line(picture(w,'server'),w.name,(w.current?'当前存档  ·  ':'')+'创建时间：'+date(w.created)+'，最后修改时间：'+date(w.modified),'',actions);
      row.onclick=run(()=>worldInfo(w));card.append(row);
    }
    if(!rows.length)card.append(el('div','muted',view.worlds.length?'没有匹配的存档':'暂无存档文件'));
    return card;
  }
  function table(box,pairs){
    const dl=el('dl','properties');
    for(const [key,value] of pairs)dl.append(el('dt','',key),el('dd','',value??'—'));
    box.append(dl);
  }
  async function worldInfo(w){
    const info=await inspect('world',{target:w.id});
    const box=el('div'),coordinates=info.spawn;
    const pairs=[['存档名称',info.name],['创建时间',date(info.created)],['最后修改',date(info.modified)]];
    if(!info.bedrock)pairs.push(['存档版本',(info.version||'—')+(info.dataVersion?' ('+info.dataVersion+')':'')],
     ['种子',info.seed],['最后一次游玩',info.lastPlayed?new Date(info.lastPlayed).toLocaleString():'—'],
     ['出生点',coordinates?[coordinates.x,coordinates.y,coordinates.z].join(' / '):'—'],['游戏模式',info.mode],
     ['游戏时长',info.playSeconds>=0?Math.floor(info.playSeconds/3600)+' 小时 '+Math.floor(info.playSeconds/60%60)+' 分钟':'—']);
    table(box,pairs);
    if(info.seed!=null){
      const tools=el('div','time-bar');
      tools.append(button('复制种子',async()=>{
        try{await navigator.clipboard.writeText(info.seed);tools.firstChild.textContent='已复制';}
        catch{const value=input('seed',info.seed);value.readOnly=true;tools.replaceChildren(value);value.select();}
      },'copy'));
      if(/^\d+(?:\.\d+){1,2}$/.test(info.version)){
        const platform=info.version.split('.').slice(0,info.version.startsWith('1.21')?3:2).join('_');
        const link=el('a','','在 Chunkbase 中查看 ↗');
        link.href='https://www.chunkbase.com/apps/seed-map#seed='+encodeURIComponent(info.seed)+'&platform=java_'+platform+'&dimension=overworld';
        link.target='_blank';link.rel='noopener noreferrer';tools.append(link);
      }
      box.append(tools);
    }
    const bool=[['false','否'],['true','是']];
    let packs=false;
    if(!info.bedrock){
      if(info.commands!=null)field(box,'允许作弊',select('commands',bool,info.commands));
      if(info.difficulty!=null)field(box,'游戏难度',select('difficulty',['和平','简单','普通','困难'].map((d,i)=>[i,d]),info.difficulty));
      if(info.locked!=null)field(box,'锁定难度',select('locked',bool,info.locked));
      if(view.active)box.querySelectorAll('select').forEach(s=>s.disabled=true);
      box.append(button('管理数据包',()=>{packs=true;$('approve').click();},'layers'));
    }
    const editable=!view.active&&box.querySelector('select');
    const result=await ask('存档详细信息',info.backup?'已从 level.dat_old 读取备份。':'',{content:box,action:editable?'保存':null});
    if(packs){otherWorld='world:'+w.id;query.value='';await refresh();}
    else if(result&&editable)await act('保存存档设置',{op:'worldSettings',target:w.id,...Object.fromEntries(result)},{text:w.name});
  }
  function searchable(r){return [r.name,r.english,r.file,r.description,...(r.tags||[]),...(r.ids||[])];}
  function resources(card){
    const box=el('div','card library'),tools=el('div','tools'),bar=el('div','filters');
    const key=card.scope;
    const mods=key==='mods',plugin=key==='plugins';
    const rows=card.rows.filter(r=>text(term(),...searchable(r)));
    const counts=new Map();
    for(const r of card.rows)for(const id of r.ids||[])counts.set(id,(counts.get(id)||0)+1);
    for(const r of rows)r.duplicate=r.ids?.some(id=>counts.get(id)>1);
    const groups=[['全部',rows],['启用',rows.filter(r=>r.enabled&&!r.error)],['禁用',rows.filter(r=>!r.enabled&&!r.error)],
      ['错误',rows.filter(r=>r.error)],['可更新',rows.filter(r=>r.update)],['重复',rows.filter(r=>r.duplicate)]];
    const visible=groups.find(([label,group])=>group.length&&filters.get(key)===label)||groups[0];
    const shown=sortRows([...visible[1]],key);
    for(const group of groups){
      if(group!==groups[0]&&(!group[1].length||group[0]==='启用'&&group[1].length===rows.length))continue;
      bar.append(button(group[0]+' ('+group[1].length+')',()=>{filters.set(key,group[0]);clear();render();},null,group===visible?'chosen':''));
    }
    bar.append(sorter(key,['资源名称','文件名','文件大小','创建时间','修改时间','标签数量']));
    const types=mods?'.jar,.litemod,.zip':plugin?'.jar,.phar':view.bedrock?'.mcpack,.zip':'.zip';
    tools.append(button('打开文件夹',()=>directory(key,card.title),null,'accent'),
      button('从文件安装',()=>pick(key,types,refresh)));
    if(card.online)tools.append(button('下载新资源',()=>browse(key)));
    const all=button('全选',()=>{
      clear();scope=key;shown.forEach(r=>selected.add(r.id));updateBulk();
    });
    all.disabled=!shown.length;
    tools.append(all,button('导出信息',()=>exportInfo(card)));
    if(mods)tools.append(button('模组关系',async()=>{
      const list=await inspect('relations');
      const panel=el('div','file-list');list.forEach(item=>panel.append(el('div','',item)));
      await ask('模组关系',list.length?'':'未检测到依赖及冲突。',{wide:true,content:panel});
    }));
    box.append(header(card.title,card.pending),tools,bar);
    if(card.warning)box.append(el('div','muted',card.warning));
    enableDrop(box,key);
    for(const r of shown){
      const actions=el('div','row-actions');
      if(r.update)actions.append(mini('更新到 '+r.update,'upload',()=>batch(card,[r],'applyUpdates')));
      actions.append(mini('详细信息','info',()=>info(card,r)),mini('打开文件位置','folder-open',()=>directory(key,card.title)),
        mini('重命名','pencil',()=>rename(r)),mini(r.enabled?'禁用':'启用',r.enabled?'circle-minus':'circle-check',()=>batch(card,[r],r.enabled?'disableSelected':'enableSelected')),
        mini('删除','trash-2',()=>batch(card,[r],'trashSelected')));
      if(/^https:\/\//.test(r.url))actions.prepend(mini('打开项目','globe',()=>window.open(r.url,'_blank','noopener,noreferrer')));
      const desc=[r.error?r.problem:!r.enabled?'已禁用':'',r.description||r.file,r.duplicate?'Mod ID 重复':'',r.update?'可更新到 '+r.update:''].filter(Boolean);
      const row=line(picture(r,mods||plugin?'puzzle':'layers'),r.name,desc.join(' · '),r.version,actions);
      row.dataset.id=r.id;row.dataset.scope=key;row.setAttribute('role','group');
      if(!r.enabled)row.classList.add('disabled-file');
      if(r.update)row.classList.add('can-update');
      row.onclick=()=>{
        if(scope!==key){clear();scope=key;}
        if(selected.has(r.id))selected.delete(r.id);else selected.add(r.id);
        updateBulk();
      };
      box.append(row);
    }
    if(!shown.length)box.append(el('div','muted',card.rows.length?'没有匹配的资源':'暂无'+card.title));
    return box;
  }

  function info(card,r){
    const box=el('div');
    table(box,[['资源名称',r.name],['原名',r.english],['文件名',r.file],['版本',r.version],['Mod ID',r.ids?.join(' / ')],
      ['文件大小',size(r.size)],['修改时间',new Date(r.modified).toLocaleString()],['标签',r.tags?.join('、')],['可用更新',r.update]]);
    if(/^https:\/\//.test(r.url)){
      const link=el('a','','项目主页 ↗');link.href=r.url;link.rel='noopener noreferrer';link.target='_blank';box.append(link);
    }
    return ask(card.title+' · 详细信息',r.description||r.problem||'',{content:box,wide:true});
  }
  async function exportInfo(card){
    const format=select('format',[['csv','CSV 表格'],['txt','纯文本']]);
    if(!await ask('导出信息',card.title+' · 共 '+card.rows.length+' 项',{content:format,action:'导出'}))return;
    const csv=format.value==='csv';
    let body;
    if(card.online||['mods','resourcepacks','datapacks'].includes(card.scope)||card.scope.startsWith('world:')){
      body=await inspect('export',{scope:card.scope,value:format.value});
    }else{
      const lines=[['文件名','状态','大小（字节）'],...card.rows.map(r=>[r.file,r.enabled?'已启用':'已禁用',String(r.size)])];
      body='\ufeff'+lines.map(row=>csv?row.map(v=>'"'+v.replace(/^\s*[+=@-]/,"'$&").replaceAll('"','""')+'"').join(','):row.join(' | ')).join('\r\n');
    }
    const a=el('a');a.href=URL.createObjectURL(new Blob([body],{type:'text/plain;charset=utf-8'}));
    a.download=card.title+'.'+format.value;a.click();setTimeout(()=>URL.revokeObjectURL(a.href),5000);
  }
  async function batch(card,rows,op){
    const title={applyUpdates:'更新',favorite:'收藏',enableSelected:'启用',disableSelected:'禁用',trashSelected:'删除'}[op];
    if(op==='applyUpdates')rows=rows.filter(r=>r.update);
    const content=el('div');
    if(op==='favorite')field(content,'收藏夹',select('value',card.folders.map(f=>[f.id,f.name])));
    if(card.scope==='mods'&&['disableSelected','trashSelected'].includes(op)&&rows.some(r=>r.enabled)){
      const {affected,warnings}=await inspect('affected',{target:targetList(rows)});
      if(warnings.length)content.append(el('p','warn',warnings.slice(0,4).join('\n')));
      if(affected.length){
        content.append(el('p','warn','依赖所选模组的文件：'+affected.join('、')));
        const choices=[['none','只处理所选模组'],['disable','同时禁用依赖它们的模组']];
        if(op==='trashSelected')choices.push(['trash','同时移入回收站']);
        field(content,'关联处理',select('cascade',choices));
        content.append(input('affected',affected.sort().join('\n'),'hidden'));
      }
    }
    const check=op==='trashSelected'?'确认将所选文件移到主机回收站':op==='applyUpdates'?'确认使用检测到的版本替换所选文件':'';
    const list=rows.map(r=>r.name+(op==='applyUpdates'?' → '+r.update:''));
    const summary=list.slice(0,10).join('\n')+(list.length>10?'\n…':'');
    await act(title+' '+rows.length+' 个文件',{op,scope:card.scope,target:targetList(rows)},{text:summary,content,check});
  }
  function updateBulk(){
    const card=view.cards.find(c=>c.scope===scope);
    const rows=card?.rows.filter(row=>selected.has(row.id))||[];
    root.querySelectorAll('.resource-row[data-id]').forEach(r=>{
      const active=r.dataset.scope===scope&&selected.has(r.dataset.id);
      r.classList.toggle('selected',active);
      r.setAttribute('aria-label',r.querySelector('.row-title').textContent+(active?' · 已选中':''));
    });
    bulk.hidden=!rows.length;
    document.body.classList.toggle('selecting',!bulk.hidden);
    if(bulk.hidden)return;
    const ops=el('div','bulk-actions');
    const add=(label,key,fn,disabled)=>{const b=button(label,fn,key);b.disabled=!!disabled;ops.append(b);};
    add('更新','upload',()=>batch(card,rows,'applyUpdates'),!rows.some(r=>r.update));
    add('启用','circle-check',()=>batch(card,rows,'enableSelected'),!rows.some(r=>!r.enabled&&!r.error));
    add('禁用','circle-minus',()=>batch(card,rows,'disableSelected'),!rows.some(r=>r.enabled));
    const unknown=rows.some(r=>!r.url);
    add('收藏','heart-filled',()=>batch(card,rows,'favorite'),unknown||!card.folders?.length);
    add('分享所选','share-2',async()=>{
      const text=[...new Set(rows.map(r=>r.url))].join('\n');
      try{await navigator.clipboard.writeText(text);note('已复制资源链接');}
      catch{const area=el('textarea','paste-box');area.value=text;area.readOnly=true;await ask('分享所选','复制下方资源链接',{content:area});}
    },unknown);
    add('删除','trash-2',()=>batch(card,rows,'trashSelected'));
    add('取消选择','x',()=>{clear();updateBulk();});
    bulk.replaceChildren(el('div','','已选择 '+rows.length+' 个文件'),ops);
  }
  document.addEventListener('keydown',e=>{
    if($('prompt').hasAttribute('open'))return;
    if(e.key==='Escape'){clear();updateBulk();}
    if((e.ctrlKey||e.metaKey)&&e.key==='a'&&document.activeElement.tagName!=='INPUT'){
      const card=root.querySelector('.library:hover')||document.activeElement.closest('.library');
      const all=card?.querySelector('button[title="全选"]');
      if(all){e.preventDefault();all.click();}
    }
  });
  async function browse(scope){
    const box=el('div'),controls=el('div','time-bar'),results=el('div','file-list');
    const search=input('q','');search.placeholder='搜索社区资源';
    const filter=select('filter',[[1,'当前游戏版本'],[0,'全部版本']]);
    let project,chosen,seq=0;
    async function list(offset=0){
      const req=++seq;
      results.textContent='正在加载…';
      try{
        const response=await inspect(project?'files':'projects',{scope,target:project?.id||'',value:project?'':search.value,offset,
          ...(filter.value==='0'?{version:''}:{})});
        if(seq!==req)return;
        results.replaceChildren();
        if(project)results.append(button('返回项目列表',()=>{project=null;list();},'refresh-cw'));
        if(!response.rows.length)results.append(el('p','muted',project?'无可用版本':'没有匹配的资源'));
        for(const entry of response.rows){
          const b=button(entry.name,()=>{
            if(!project){project=entry;list();}
            else{chosen=entry;$('approve').click();}
          });
          b.append(el('span','muted',entry.description));results.append(b);
        }
        if(offset)results.append(button('上一页',()=>list(Math.max(0,offset-20))));
        if(response.more)results.append(button('下一页',()=>list(offset+20)));
      }catch(e){results.textContent=e.message;}
    }
    const go=()=>{project=null;list();};
    controls.append(search,filter,button('搜索',go));
    filter.onchange=go;
    search.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();go();}};
    box.append(controls,results);
    const result=ask('下载新资源','选择项目后再选择文件版本。',{action:'关闭',wide:true,content:box});
    list();
    if(await result && chosen)await act('安装资源',{op:'installProject',scope,target:chosen.id},
        {text:chosen.name,check:'确认从社区下载并安装此文件'});
  }
  load(true);
};
