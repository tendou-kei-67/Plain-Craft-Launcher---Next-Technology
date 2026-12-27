(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const paths = {
    moon:'M21 13a9 9 0 1 1-10-10 7 7 0 0 0 10 10Z',
    sun:'M17 12a5 5 0 1 1-10 0 5 5 0 0 1 10 0M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5',
    shield:'M12 2 3.5 5.5V11Q4 18 12 22q8-4 8.5-11V5.5ZM8 12l3 3 5-6',
    warning:'M10 4a2.3 2.3 0 0 1 4 0l8 14a2 2 0 0 1-2 3H4a2 2 0 0 1-2-3ZM12 9v4m0 4h.01',
    logout:'M10 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h5M9 12h13m-5-5 5 5-5 5',
    lock:'M6 10h12a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2Zm1 0V7a5 5 0 0 1 10 0v3m-5 5v2',
    eye:'M2 12q10-16 20 0-10 16-20 0ZM15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0',
    blind:'M3 3l18 18M9 5q8-2 13 7l-2 3M5 7l-3 5q6 10 15 6M9 10a3 3 0 0 0 4 5',
    arrow:'M4 12h16m-7-7 7 7-7 7',back:'M20 12H4m7-7-7 7 7 7',
    help:'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0ZM9 9a3 3 0 1 1 5 2.3c-1 .8-2 1-2 2.7m0 3h.01',
    overview:'M3 3h7v8H3zM14 3h7v4h-7zM3 15h7v6H3zm11-4h7v10h-7z',
    manage:'M12 2 3 7v10l9 5 9-5V7ZM3 7l9 5 9-5m-9 5v10M8 5l9 5',
    players:'M16 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0ZM4 21v-2a6 6 0 0 1 6-5h4a6 6 0 0 1 6 5v2',
    backup:'M3 3h18v5H3zM5 8v13h14V8m-9 5h4',
    settings:'M6 3h12l5 9-5 9H6L1 12ZM16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0',
    refresh:'M20 4v6h-6M4 20v-6h6M4 9a8.5 8.5 0 0 1 16 1M4 14a8.5 8.5 0 0 0 16 1',
    play:'M6 4l14 8-14 8Z', stop:'M5 5h14v14H5Z'
  };
  function icon(key) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg','svg');
    const path = document.createElementNS(svg.namespaceURI,'path');
    for (const [k,v] of Object.entries({class:'icon',viewBox:'0 0 24 24',fill:'none',stroke:'currentColor',
      'stroke-width':1.85,'stroke-linecap':'round','stroke-linejoin':'round','aria-hidden':true})) svg.setAttribute(k,v);
    path.setAttribute('d',paths[key]);
    svg.append(path);
    return svg;
  }
  document.querySelectorAll('[data-icon]').forEach(el=>el.append(icon(el.dataset.icon)));
  const theme = $('theme');
  function setTheme(value) {
    document.documentElement.dataset.theme = value;
    const night = value === 'dark';
    theme.replaceChildren(icon(night ? 'sun' : 'moon'));
    theme.setAttribute('aria-label',theme.title=night?'切换浅色模式':'切换深色模式');
  }
  setTheme(document.documentElement.dataset.theme || (matchMedia('(prefers-color-scheme: dark)').matches?'dark':'light'));
  theme.hidden=false;
  theme.onclick=()=>{
    const next=document.documentElement.dataset.theme==='dark'?'light':'dark';
    setTheme(next);
    try {localStorage.setItem('pcl-theme',next);} catch {}
  };
  const reveal=$('reveal');
  if(reveal){
    reveal.hidden=false;
    reveal.onclick=()=>{
      const showing=$('password').type==='password';
      $('password').type=showing?'text':'password';
      reveal.replaceChildren(icon(showing?'blind':'eye'));
      reveal.setAttribute('aria-label',reveal.title=showing?'隐藏密码':'显示密码');
      reveal.setAttribute('aria-pressed',String(showing));
      $('password').focus();
    };
  }
  document.querySelectorAll('.tabs a').forEach(a=>{
    a.prepend(icon(new URL(a.href).searchParams.get('tab')));
    if(a.classList.contains('current'))a.setAttribute('aria-current','page');
  });
  document.querySelectorAll('.card>.right').forEach(a=>a.prepend(icon('refresh')));
  document.querySelectorAll('button.go,button.stop').forEach(b=>b.prepend(icon(b.classList.contains('go')?'play':'stop')));
  const log=$('log');
  function renderLog(text){
    const follow=log.scrollHeight-log.clientHeight-log.scrollTop<16||!log.firstElementChild;
    const position=log.scrollTop;
    const fragment=document.createDocumentFragment();
    for(const line of text.split('\n')){
      const span=document.createElement('span');
      span.textContent=line+'\n';
      span.className=/\b(ERROR|FATAL)\b/i.test(line)?'error':/\bWARN(ING)?\b/i.test(line)?'warning':
        /joined the game|left the game|加入了游戏|退出了游戏/i.test(line)?'event':/<[^>]+> /.test(line)?'chat':'';
      fragment.append(span);
    }
    log.replaceChildren(fragment);
    log.scrollTop=follow?log.scrollHeight:position;
  }
  if(log)renderLog(log.textContent);
  const prompt=$('prompt');
  let submitting=false;
  if(document.body.dataset.poll){
    setInterval(()=>{
      if(!document.hidden&&!prompt.open&&!submitting&&!document.querySelector('form.edit:focus-within'))
        location.replace(location.href);
    },Number(document.body.dataset.poll)*1000);
  }
  // Early mobile WebKit lacks showModal. Keep the form accessible on that engine.
  if(typeof prompt.showModal!=='function'){
    prompt.showModal=()=>{prompt.setAttribute('open','');document.body.classList.add('modal-fallback');};
    prompt.close=()=>{prompt.removeAttribute('open');document.body.classList.remove('modal-fallback');};
    document.addEventListener('keydown',e=>{if(e.key==='Escape'&&prompt.hasAttribute('open'))prompt.oncancel(e);});
  }
  const approve=$('approve'),dismiss=$('dismiss'),fields=$('prompt-fields');
  const message=$('prompt-message');
  function ask(title,body,{action,warning=false,password=false,check='',content,wide=false}={}){
    if(prompt.open)return Promise.resolve(null);
    const prior=document.activeElement;
    $('prompt-title').textContent=title;
    message.textContent=body;
    fields.replaceChildren();
    prompt.classList.toggle('wide-dialog',wide);
    if(content)fields.append(content);
    prompt.classList.toggle('danger',warning);
    approve.className=warning?'danger':'primary';
    approve.textContent=action||'知道了';
    dismiss.hidden=!action;
    if(check){
      const label=document.createElement('label');
      const box=document.createElement('input');
      box.type='checkbox';box.required=true;box.name='confirm';box.value='true';
      label.append(box,check);fields.append(label);
    }
    if(password){
      const input=document.createElement('input');
      input.name='password';input.type='password';input.maxLength=128;input.required=true;input.autocomplete='off';
      input.placeholder='再次输入管理员密码';input.setAttribute('aria-label','管理员密码');
      fields.append(input);
    }
    prompt.showModal();
    (fields.querySelector('input:not([type=hidden]),select')|| (warning&&!dismiss.hidden ? dismiss:approve)).focus({preventScroll:true});
    return new Promise(resolve=>{
      function finish(ok){
        if(prompt.classList.contains('closing'))return;
        const values=ok?new FormData($('prompt-form')):null;
        prompt.classList.add('closing');
        setTimeout(()=>{
          prompt.close();prompt.classList.remove('closing','wide-dialog');
          fields.replaceChildren();
          if(prior?.isConnected)prior.focus({preventScroll:true});
          resolve(values);
        },matchMedia('(prefers-reduced-motion: reduce)').matches?0:165);
      }
      $('prompt-form').onsubmit=e=>{e.preventDefault();finish(true);};
      prompt.oncancel=e=>{e.preventDefault();finish(false);};
      dismiss.onclick=()=>finish(false);
    });
  }
  if($('help')){
    $('help').hidden=false;
    $('help').onclick=()=>ask('管理员密码','在服务器所在电脑打开 PCL-NT，进入「开服 → 设置 → 基本」。\n\n开启远程访问时设置管理员密码。如果忘记密码，可输入新密码后点击「应用更改」，再用新密码登录。');
    const error=document.querySelector('.login-error');
    if(error)ask('登录失败',error.textContent,{warning:true}).then(()=>$('password').focus());
  }
  const notice=document.querySelector('.notice:not([data-inline])');
  if(notice && !notice.textContent.includes('服务器正在运行，')){
    const failed=/未完成|失败|异常/.test(notice.textContent);
    notice.hidden=true;
    ask(failed?'操作未完成':'操作结果',notice.textContent,{warning:failed});
  }
  async function submit(form,values){
    const button=form.querySelector('button[type=submit]');
    submitting=true;button.disabled=true;
    try{
      // Keep the same POST endpoints. Only follow the server redirect once, preserving one-shot messages.
      const target=form.getAttribute('action');
      const result=await fetch(target,{method:'POST',body:new URLSearchParams(values),redirect:'manual',credentials:'same-origin'});
      if(result.type==='opaqueredirect'||result.headers.get('content-type')?.startsWith('text/html')){
        location.replace(target);return;
      }
      const error=await result.text();
      await ask('操作未完成',error||'请刷新页面后重试。',{warning:true});
    }catch{
      await ask('连接中断','无法确认操作结果。请检查网络并刷新状态，避免重复提交。',{warning:true});
    }finally{button.disabled=false;submitting=false;}
  }
  for(const form of document.querySelectorAll('form[method=post]')){
    const action=form.querySelector('[name=action]')?.value;
    if(action==='login')continue;
    const button=form.querySelector('button[type=submit]');
    const op=form.querySelector('[name=op]')?.value;
    const verify=form.querySelector('.verify input[name=password]');
    const warning=form.querySelector('label.warn');
    const check=warning?.textContent.trim()||'';
    if(verify)verify.remove();
    warning?.remove();
    const dangerous=!!check || action==='stop' || ['allowRemove','restart'].includes(op);
    if(dangerous&&op)button.classList.add('danger');
    if(op==='command'){
      form.classList.add('command');
      const input=form.querySelector('[name=value]');
      input.placeholder='输入命令、Enter 发送';input.setAttribute('aria-label','服务器命令');input.required=true;
    }
    form.addEventListener('submit',async e=>{
      e.preventDefault();
      if(submitting||prompt.open)return;
      const data=new FormData(form);
      const name=form.closest('.row')?.querySelector('h2')?.textContent || document.querySelector('main')?.dataset.name || '';
      let caption=button.textContent.trim();
      let description=action==='logout'?'确定退出当前控制台？':name;
      if(action==='start'||action==='stop'){
        caption+='服务器';
        description='确定'+button.textContent.trim()+'「'+name+'」？';
      }else if(['restart','forceRestart','forceStop'].includes(op)){
        description='确定对「'+name+'」执行'+caption+'？';
      }else if(op==='player'){
        caption=$('kind').selectedOptions[0].textContent;
        description='玩家  '+$('who').value;
      }else if(op==='command'){
        description='发送命令  '+data.get('value');
      }else if(form.closest('details')){
        description=form.closest('details').querySelector('summary').textContent.trim();
      }
      const result=await ask(caption,description,{action:'确定',warning:dangerous||op==='player',password:!!verify,check});
      if(!result)return;
      result.forEach((value,key)=>data.set(key,value));
      await submit(form,data);
    });
  }
  window.pclDetail?.({ask,renderLog});
})();
