<?php
declare(strict_types=1);
$model = json_decode(stream_get_contents(STDIN), true, 512, JSON_THROW_ON_ERROR);
$legacy = preg_match('/MSIE\s+[5-8]\./i', $model['agent']);
$phone = preg_match('/Mobile|Android|iPhone|Windows Phone/i', $model['agent']);
$mode = $legacy ? 'legacy' : ($phone ? 'phone' : 'desktop');
// Unknown clients and IE (including IE 11's Trident UA) get the original forms.
function modernBrowser(string $agent): bool {
    if (preg_match('~MSIE|Trident/|Edge/|IEMobile|Opera Mini~i', $agent)) return false;
    if (preg_match('~(?:Chrome|Chromium|CriOS)/(\d+)~i', $agent, $v)) return (int)$v[1] >= 90;
    if (preg_match('~(?:Firefox|FxiOS)/(\d+)~i', $agent, $v)) return (int)$v[1] >= 98;
    return preg_match('~Version/(\d+).*Safari/~i', $agent, $v) && (int)$v[1] >= 15;
}
$modern = modernBrowser($model['agent']);
$secure = $model['https'] ?? true;
$nonce = h($model['nonce'] ?? '');
function h(string $value): string { return htmlspecialchars($value, ENT_QUOTES | ENT_SUBSTITUTE, 'UTF-8'); }
function fact(string $label, string $value): void {
    echo '<span>'.h($label).' <b>'.h($value).'</b></span>';
}
$csrf = $model['csrf'];
$selected = null;
$running = 0;
$starting = false;
foreach ($model['servers'] as $s) {
    if ($s['id'] === $model['selected']) $selected = $s;
    if ($s['state'] === '运行中') $running++;
    if ($s['state'] === '启动中') $starting = true;
}
if ($selected) $starting = $selected['state'] === '启动中';
$v=$model['view']??[];
$tab=$model['tab']??'overview';
function beginOp(string $op,string $target=''): void {
    global $csrf,$model;
    echo '<form class="edit" method="post" action="'.h($model['path']).'"><input type="hidden" name="action" value="manage">';
    foreach(['csrf'=>$csrf,'op'=>$op,'target'=>$target] as $key=>$value)
        echo '<input type="hidden" name="'.$key.'" value="'.h($value).'">';
}
function finishOp(string $label,string $warning=''):void{
    if($warning!=='') echo '<label class="warn"><input type="checkbox" name="confirm" value="true" required> '.h($warning).'</label>';
    echo '<div class="verify"><input type="password" name="password" placeholder="再次输入管理员密码" aria-label="管理员密码" autocomplete="off" required maxlength="128"> <button type="submit">'.h($label).'</button></div></form>';
}
function opt(string $name,string $title,bool $on):void{
    echo '<input type="hidden" name="'.h($name).'" value="false"><label><input type="checkbox" name="'.h($name).'" value="true"'.($on?' checked':'').'> '.h($title).'</label>';
}
function inputRow(string $name,string $label,string $value,string $type='text'):void{
    echo '<label class="line"><span>'.h($label).'</span><input name="'.h($name).'" type="'.$type.'" value="'.h($value).'"></label>';
}
function actionButton(array $s, string $csrf, string $path = '/'): void {
    if ($s['state'] === '启动中') {
        echo '<button class="starting" type="button" disabled><span class="orbit" aria-hidden="true"><i></i><i></i><i></i><i></i><i></i></span>开启中</button>';
        return;
    }
    if (!in_array($s['state'], ['运行中', '未开启'], true)) return;
    $stop = $s['state'] === '运行中';
?>
<form method="post" action="<?=h($path)?>">
<input type="hidden" name="csrf" value="<?=h($csrf)?>">
<input type="hidden" name="id" value="<?=h($s['id'])?>">
<input type="hidden" name="action" value="<?=$stop ? 'stop' : 'start'?>">
<button class="<?=$stop ? 'stop' : 'go'?>" type="submit"><?=$stop ? '停止' : '启动'?></button>
</form>
<?php } ?>
<!DOCTYPE html>
<html lang="zh-CN" data-ui="<?=$modern?'modern':'classic'?>">
<head>
<meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
<meta http-equiv="X-UA-Compatible" content="IE=edge">
<meta name="viewport" content="width=device-width, initial-scale=1">
<?php $poll=$csrf!=='' && $starting && (!$selected || $tab==='overview'); ?>
<?php if ($poll && !$modern): ?><meta http-equiv="refresh" content="4"><?php endif; ?>
<title>PCL-NT远程服务端控制台</title>
<?php if($modern): ?>
<link rel="icon" type="image/png" sizes="48x48" href="/pcl-icon-48.png">
<script nonce="<?=$nonce?>">try{var t=localStorage.getItem('pcl-theme');if(t==='dark'||t==='light')document.documentElement.dataset.theme=t;}catch(e){}</script>
<?php if($selected && $tab==='manage'): ?><script nonce="<?=$nonce?>" src="/library.js" defer></script><?php endif; ?>
<script nonce="<?=$nonce?>" src="/detail.js" defer></script>
<script nonce="<?=$nonce?>" src="/panel.js" defer></script>
<?php else: ?>
<link rel="icon" type="image/png" href="/Duke-A.png">
<link rel="shortcut icon" type="image/x-icon" href="/Duke-A.ico">
<?php endif; ?>
<style>
*{box-sizing:border-box}body{margin:0;background:#f3f6fa;color:#273444;font:14px/1.6 "Microsoft YaHei UI","Microsoft YaHei",sans-serif}
a{color:#0663cf;text-decoration:none}a:hover{text-decoration:underline}
.top{background:#1476db;color:#fff;line-height:48px;padding:0 22px}.brand{font-size:17px;font-weight:bold;color:white;margin-right:22px}
.top form,.right{float:right}button,input{font:inherit;border-radius:3px}
button{cursor:pointer;color:#0663cf;border:1px solid #1476db;background:white;height:34px;padding:0 18px}
button:hover{background:#e8f3ff}.stop{color:#be2719;border-color:#ce3528}.stop:hover{background:#ffe8e4}
.top button{border:0;color:white;background:transparent;padding:0 4px}
.wrap{max-width:960px;margin:24px auto;padding:0 18px}.card{background:#fdfdfe;border:1px solid #dae4f0;border-radius:5px;padding:15px 20px;margin-bottom:15px;box-shadow:0 1px 4px #dee6ef}
h1{font-size:15px;margin:0 0 12px}h2{font-size:14px;margin:0 0 4px}.muted{color:#67798d;font-size:13px}.tag{background:#e3f1ff;color:#0663cf;padding:2px 6px;border-radius:3px}
.row{padding:13px 6px;border-top:1px solid #e6ebf2;overflow:hidden;word-wrap:break-word}.row:hover{background:#f0f6ff}
.row form{float:right;margin:7px 0 5px 12px}.live{font-weight:bold;color:#0676d5}.login{max-width:398px;margin:10% auto 0;padding:24px}
.server-line{display:table;table-layout:fixed;width:100%}
.server-picture,.server-text,.server-actions{display:table-cell;vertical-align:middle}
.server-picture{width:56px}.server-picture img{display:block;width:44px;height:44px;border:0;border-radius:6px}
.endpoint{display:inline-block;max-width:100%;vertical-align:top}.endpoint:before{content:" · "}
.server-text{overflow-wrap:anywhere}.server-actions{width:122px;text-align:right;white-space:nowrap}
.server-actions form,.manage{float:none;display:inline-block;vertical-align:middle;margin:0}
.row .starting{cursor:default;color:#536d87;border-color:#a4b7cc;background:#f1f5fa;padding:0 6px;vertical-align:middle}
.row>.starting{float:right}
.orbit{position:relative;display:inline-block;width:16px;height:16px;margin-right:5px;vertical-align:-3px}
.orbit i{position:absolute;top:0;left:7px;width:2px;height:2px;border-radius:50%;background:currentColor;transform-origin:1px 8px;animation:orbit 1.45s cubic-bezier(.4,.25,.6,.75) infinite}
.orbit i:nth-child(2){animation-delay:-.13s}.orbit i:nth-child(3){animation-delay:-.26s}
.orbit i:nth-child(4){animation-delay:-.39s}.orbit i:nth-child(5){animation-delay:-.52s}
@keyframes orbit{to{transform:rotate(360deg)}}
.legacy .orbit{display:none}
.manage{width:34px;height:34px;line-height:32px;text-align:center;border-radius:3px;margin-right:8px;font:20px/34px "Segoe UI Symbol",sans-serif}
.manage:hover,.manage:focus{background:#e8f3ff;text-decoration:none}
.manage svg{display:block;width:18px;height:18px;margin:8px auto}
.phone .manage{height:40px;line-height:40px}.phone .manage svg{margin:11px auto}
@media(max-width:580px){
 .server-line,.server-text,.server-actions{display:block;width:auto}
 .server-picture{float:left;width:48px}.server-picture img{width:38px;height:38px}
 .server-text{margin-left:48px;min-height:40px}.server-actions{margin-top:8px}
 .endpoint{display:block;margin-top:2px}.endpoint:before{content:""}
 .manage{height:40px;width:40px;line-height:40px}.manage svg{margin:11px auto}
}
.login input{width:100%;height:36px;border:1px solid #81b3ee;padding:0 7px;margin:7px 0 16px}.login button{width:100%}.warn{color:#b2271d}
pre{white-space:pre-wrap;word-wrap:break-word;overflow:auto;font:13px/1.65 Consolas,monospace;background:#172335;color:#edf5ff;padding:14px;border-radius:4px}
.legacy .wrap{width:90%;max-width:900px}.legacy .card{border-color:#bad3ed}.legacy .login{width:320px}
.phone .wrap{padding:0 10px;margin:14px auto}.phone .card{padding:13px}.phone button{height:40px}.phone .top{padding:0 12px}
@media(max-width:580px){.wrap{padding:0 10px;margin:14px auto}.card{padding:13px}.brand{margin-right:10px}.top{padding:0 12px}button{height:40px;padding:0 12px}}
.tabs{text-align:center;margin:0 auto 16px;background:white;padding:6px;border-radius:26px;width:fit-content}
.tabs a{display:inline-block;color:#344565;padding:5px 14px;border-radius:19px;text-decoration:none}.tabs a.current{background:#1476db;color:white;font-weight:bold}
.tabs a:hover{background:#dfeeff;color:#1263c8}.notice{padding:9px 12px;background:#dceeff;border-left:3px solid #1675dc;margin-bottom:14px}
.edit{padding:8px 0;overflow:hidden}.edit label{display:inline-block;margin:4px 13px 4px 0}.edit label.line{display:block;margin-right:0}
.edit input,.edit select,#find{border:1px solid #a3c2dd;border-radius:4px;max-width:100%;padding:5px 8px;color:#20334e;background:white}
.edit input[type=checkbox]{vertical-align:middle}.line span{display:inline-block;width:35%;word-break:break-word}.line input{width:64%}
.verify{padding-top:8px}.verify input{width:200px}.verify button,.edit button{margin:3px 4px 3px 0;padding:0 11px}
.wide{overflow:auto}table{width:100%;border-collapse:collapse;white-space:nowrap;text-align:left;font-size:13px}td,th{padding:8px 9px}tr:hover{background:#e7f2ff}
.facts b{display:inline-block;margin:4px 18px 5px 0;color:#1474da}
#log{height:340px;max-height:65vh}.unknown{text-align:center}
.search{display:block;position:relative;margin:0 0 14px}
.search i{position:absolute;left:16px;top:15px;width:14px;height:14px;border:2px solid #535963;border-radius:50%}
.search i:after{content:"";position:absolute;width:7px;height:2px;background:#535963;top:11px;left:9px;transform:rotate(45deg)}
.search input#find{width:100%;height:46px;padding:0 20px 0 48px;border-radius:24px;border-color:transparent;box-shadow:0 2px 5px rgba(0,0,0,.16);font-size:14px}
.search input#find:focus{outline:none;border-color:#1474da}
.legacy .search i{display:none}.legacy .search input#find{padding:0 12px;line-height:44px}
.thumb{vertical-align:middle;margin-right:10px}.detail{border-top:1px solid #e1eaf2;padding:9px 0}.detail summary{cursor:pointer;color:#1462b3}
.phone .tabs a{padding:5px 8px}.phone .line span,.phone .line input{width:100%}
@media(max-width:620px){.tabs a{padding:4px 7px;font-size:12px}.line span,.line input{width:100%}.edit button{height:37px}}
</style>
<?php if($modern): ?><link rel="stylesheet" href="/panel.css"><link rel="stylesheet" href="/detail.css"><?php endif; ?>
</head>
<body class="<?=$mode?>" data-page="<?=$csrf===''?'login':($selected?$tab:'list')?>"<?=$poll&&!$selected?' data-poll="4"':''?>>
<?php if($modern): ?>
<div class="landscape" aria-hidden="true" hidden></div>
<img id="wallpaper" alt="" hidden>
<template id="background-choices"><select name="background" aria-label="网页背景">
<option value="snow-cabin" data-builtin selected>默认 · 雪中小屋</option>
<option value="pineapple" data-builtin>内置 · 夏日菠萝</option>
<option value="snow-tree" data-builtin>内置 · 雪地孤树</option>
<option value="">不显示背景</option>
<?php foreach($model['backgrounds']??[] as $key=>$filename): ?><option value="<?=h($key)?>"><?=h($filename)?></option><?php endforeach; ?>
</select></template>
<header class="top">
<?php if($selected): ?>
<a class="back-link" href="/" aria-label="返回列表"><span data-icon="back"></span></a>
<strong class="detail-name">服务器详情 - <?=h($selected['name'])?></strong>
<?php else: ?>
<a class="brand" href="/"><img width="28" height="28" src="/pcl-icon-48.png" alt="">PCL-NT</a>
<span class="section-title">远程控制台</span>
<?php endif;?>
<div class="top-tools">
<span class="transport <?=$secure?'tls':'plain'?>" title="<?=$secure?'当前使用 HTTPS 访问':'当前连接会明文传输管理员密码'?>"><span data-icon="<?=$secure?'shield':'warning'?>"></span><?=$secure?'HTTPS':'HTTP 明文'?></span>
<button type="button" id="theme" title="切换主题" aria-label="切换主题" hidden><span data-icon="moon"></span></button>
<button type="button" id="appearance" title="网页设置" aria-label="网页设置" hidden><span data-icon="settings"></span></button>
<?php if($csrf!==''): ?>
<form method="post" action="/"><input name="csrf" type="hidden" value="<?=h($csrf)?>"><input name="action" type="hidden" value="logout"><button type="submit" title="退出登录" aria-label="退出登录"><span data-icon="logout"></span><span class="logout-title">退出登录</span></button></form>
<?php endif; ?>
</div>
</header>
<main class="wrap<?=$selected?' detail-page':''?>" data-name="<?=h($selected['name']??'')?>">
<?php else: ?>
<div class="top">
<?php if ($csrf !== ''): ?>
<form method="post" action="/"><input name="csrf" type="hidden" value="<?=h($csrf)?>"><input name="action" type="hidden" value="logout"><button type="submit">退出登录</button></form>
<?php endif; ?>
<a class="brand" href="/">PCL-NT</a>远程控制台
</div>
<div class="wrap">
<?php endif; ?>
<?php if ($csrf === ''): ?>
<?php if($modern): ?>
<section class="card login" aria-label="管理员登录">
<img class="app-mark" width="64" height="64" src="/pcl-icon-48.png" alt="">
<h1>PCL-NT远程服务端控制台</h1>
<form method="post" action="<?=h($model['path'])?>">
<input type="hidden" name="action" value="login">
<label for="password">管理员密码</label>
<div class="secret">
<span data-icon="lock"></span>
<input id="password" name="password" type="password" maxlength="128" placeholder="请输入管理员密码" autocomplete="current-password" required>
<button type="button" id="reveal" aria-label="显示密码" aria-pressed="false" title="显示密码" hidden><span data-icon="eye"></span></button>
</div>
<?php if(!$secure): ?><p class="warn">HTTP 会明文传输密码，请仅在可信网络中登录。</p><?php endif; ?>
<?php if($model['error']!==''): ?><p class="warn login-error" role="alert"><?=h($model['error'])?></p><?php endif; ?>
<button class="primary" type="submit">登录<span data-icon="arrow"></span></button>
<button id="help" type="button" hidden><span data-icon="help"></span>如何获取管理员密码？</button>
</form></section>
<?php else: ?>
<div class="card login"><h1>管理员登录</h1>
<?php if ($model['error'] !== ''): ?><p class="warn"><?=h($model['error'])?></p><?php endif; ?>
<form method="post" action="<?=h($model['path'])?>">
<input type="hidden" name="action" value="login">
<label for="password">请输入管理员密码</label>
<input id="password" name="password" type="password" maxlength="128" autocomplete="current-password">
<button type="submit">登录</button>
</form></div>
<?php endif; ?>
<?php elseif ($selected): ?>
<?php $base='?server='.rawurlencode($selected['id']); ?>
<?php if($modern): ?>
<svg class="symbols" width="0" height="0" aria-hidden="true"><?=$model['symbols']??''?></svg>
<div class="tab-frost" aria-hidden="true"></div>
<?php endif; ?>
<div class="tabs">
<?php foreach (['overview'=>'概览','manage'=>'管理','players'=>'玩家管理','backup'=>'备份','settings'=>'设置'] as $key=>$caption): ?>
<a class="<?=$key===$tab?'current':''?>" href="<?=$base?>&amp;tab=<?=$key?>"><?=$caption?></a>
<?php endforeach; ?></div>
<?php if(!empty($model['notice'])):?><div class="notice"><?=h($model['notice'])?></div><?php endif; ?>
<?php if(!$modern): ?><div class="muted"><a class="right" href="/">返回列表</a><?=h($selected['name'])?> · <?=h($selected['state'])?></div><br><?php endif; ?>
<?php if($modern && $tab==='overview'): ?>
<section class="overview-grid">
 <div class="card load-card">
  <div class="card-head"><h1>实时负载</h1><span id="range"></span><button type="button" class="mini" id="chart-settings" title="实时负载设置" aria-label="实时负载设置"></button></div>
  <div class="plot"><canvas id="chart" aria-label="服务器负载折线图"></canvas><output id="point" hidden></output></div>
  <div id="legend"></div>
 </div>
 <div class="card uptime"><div>运行时长<b id="uptime">未启动</b></div>
  <button data-edit="name">修改名称</button><button data-edit="motd">修改 MOTD</button><button data-edit="max-players">修改最大在线玩家数量</button>
 </div>
 <div class="card base-info"><h1>基础信息</h1><dl id="summary">
 <?php foreach(['name'=>'服务器名称','type'=>'服务端类型','state'=>'状态','max'=>'最大在线玩家数量','memory'=>'分配内存','address'=>'服务器连接地址','tps'=>'TPS','latency'=>'玩家平均延迟','version'=>'Minecraft 版本号'] as $key=>$caption):?>
 <dt><?=$caption?>：</dt><dd><span id="info-<?=$key?>">—</span><?php if($key==='address'):?><button class="mini" data-edit="address" title="设置服务器连接地址" aria-label="设置服务器连接地址"></button><?php endif;?></dd>
 <?php endforeach;?></dl>
 <div class="power-buttons">
 <?php foreach(['restart'=>'重启服务器','toggle'=>'开启服务器'] as $key=>$caption):?>
 <div class="split"><button id="<?=$key?>" disabled><?=$caption?></button><button class="drop" aria-label="<?=$caption?>更多操作" aria-expanded="false" disabled></button>
 <button class="force danger" hidden data-op="<?=$key==='restart'?'forceRestart':'forceStop'?>"><?=$key==='restart'?'强制重启':'强制关机'?></button></div>
 <?php endforeach;?></div>
 <div class="file-buttons">
 <button id="root-folder">服务器文件夹</button><button id="extension-folder" disabled>服务器 Mods 文件夹</button>
 <button id="config">服务器配置文件</button><button id="change-icon">修改服务器显示图标</button>
 </div></div>
</section>
<div class="card console"><div class="card-head"><h1>实时服务器控制台</h1><span id="live-status"></span></div>
<pre id="log"><?=h(implode("\n",$model['log'])?:"暂无输出")?></pre>
<form id="command" autocomplete="off"><input placeholder="输入命令、Enter发送" aria-label="服务器命令" required disabled><button class="primary" disabled>发送</button></form>
</div>
<?php elseif($modern && $tab==='manage'): ?>
<label class="search"><i aria-hidden="true"></i><input id="resource-search" placeholder="搜索存档、模组、插件或资源包" aria-label="搜索服务器资源"></label>
<div class="notice" id="restart-notice" data-inline hidden>服务器正在运行，修改后请重启服务器使更改生效。</div>
<div id="resources"><div class="card">正在读取服务器资源…</div></div>
<div id="bulk" hidden></div>
<?php elseif($tab==='overview'): ?>
<div class="card"><h1>基础信息</h1>
<div class="row service"><?php actionButton($selected,$csrf,$model['path']); ?><span><span class="tag"><?=h($selected['type'])?></span>
<?=h($v['version']??$selected['version'])?> · <?=h($selected['state'])?></span></div>
<?php if(isset($v['max'])): ?>
<div class="facts identity"><?php
fact('连接地址',$v['address']);
fact('最大人数',(string)$v['max']);
fact('分配内存',$v['memory'].' MiB');
fact('TPS',$v['tps']);
fact('平均延迟',$v['latency']<0?'—':$v['latency'].' ms');
fact('运行时长',intdiv($v['uptime'],86400).' 天 '.gmdate('H:i:s',$v['uptime']));
?></div>
<?php if(isset($v['load'])):?><div class="facts">
<?php foreach(['cpu'=>'CPU','heap'=>'JVM','ram'=>'物理内存','tps'=>'TPS','players'=>'在线人数'] as $key=>$caption):
$x=$v['load'][$key];fact($caption,$x<0?'—':round($x,2).(in_array($key,['cpu','heap','ram'])?'%':''));
endforeach;?></div><?php endif;?>
<?php if($v['active']): ?>
<details class="detail"><summary>重启及强制操作</summary>
<?php if($v['ready']){beginOp('restart');finishOp('重启服务器');}
foreach(['forceStop'=>'强制关机','forceRestart'=>'强制重启'] as $op=>$title){beginOp($op);finishOp($title,'我已了解强制操作可能导致存档及玩家数据丢失或损坏');}?>
</details><?php endif;endif;?></div>
<div class="card"><a class="right" href="<?=h($model['path'])?>">刷新日志</a><h1><?=$modern?'服务器控制台':'控制台输出'?></h1>
<pre id="log"><?=h(implode("\n", $model['log']) ?: "暂无输出")?></pre>
<?php if(!empty($v['ready'])){beginOp('command');inputRow('value','输入命令、Enter发送','');finishOp('发送');}?></div>
<?php elseif($tab==='manage'): ?>
<?php if(!empty($v['active'])):?><div class="notice">服务器正在运行，修改后请重启服务器使更改生效。</div><?php endif;?>
<label class="search"><i aria-hidden="true"></i><input id="find" placeholder="搜索存档、模组、插件、资源包或数据包" aria-label="搜索服务器资源"></label>
<?php $groups=[];foreach($v['resources']??[] as $r)$groups[$r['group']][]=$r;
if(!$groups):?><div class="card">暂无存档或资源</div><?php endif;
foreach($groups as $group=>$resources):?><div class="card"><h1><?=h($group)?></h1>
<?php foreach($resources as $r):?><details class="detail" data-name="<?=h($r['name'])?>"><summary><?=h($r['name'])?>　<span class="muted">
<?=$group==='存档'?($r['current']?'当前存档':'存档'):($r['enabled']?'已启用':'已禁用')?></span></summary>
<?php if(!$r['current']){beginOp($group==='存档'?'activate':'switch',$r['id']);finishOp($group==='存档'?'切换存档':($r['enabled']?'禁用':'启用'));}
beginOp('rename',$r['id']);inputRow('value','新名称',$r['name']);finishOp('重命名');
if(!$r['current']){beginOp('trash',$r['id']);finishOp('移入回收站','确认移除此条目');}?>
</details><?php endforeach;?></div><?php endforeach;?>
<?php elseif($tab==='players'): ?>
<label class="search"><i aria-hidden="true"></i><input id="find" placeholder="搜索玩家名称或 IP" aria-label="搜索玩家名称或 IP"></label>
<div class="card"><h1>玩家列表</h1><div class="wide"><table><thead><tr>
<?php foreach($v['headers']??[] as $caption):?><th><?=h($caption)?></th><?php endforeach;?></tr></thead>
<tbody id="people"><?php foreach($v['players']??[] as $i=>$r):?>
<tr tabindex="0" data-live="<?=$r[4]==='在线'?1:0?>" data-search="<?=h(strtolower($r[0].' '.$r[7]))?>">
<?php foreach($r as $j=>$cell):?><td<?=in_array($cell,['—','——'],true)?' class="unknown"':''?>><?php if($j===0):
$face=$v['faces'][$i]??'Steve';$src=strlen($face)<10?'?face='.$face:'data:image/png;base64,'.$face;?>
<img class="thumb" style="image-rendering:pixelated" width="22" height="22" src="<?=h($src)?>" alt=""><a href="#playerAction"><?=h($cell)?></a><?php else:?><?=h($cell)?><?php endif;?></td><?php endforeach;?>
</tr><?php endforeach;?></tbody></table></div>
<?php if(empty($v['players'])):?>暂无玩家记录<?php else:?>
<p style="text-align:center"><a href="#people" id="expand">展开所有离线玩家</a></p>
<div id="playerAction" class="detail"><?php beginOp('player');?>
<select name="target" id="who" aria-label="玩家"><?php foreach($v['players'] as $r):?><option><?=h($r[0])?></option><?php endforeach;?></select>
<select name="kind" id="kind" aria-label="操作">
<?php foreach(['tp'=>'传送','ban'=>'封禁','ban-ip'=>'封禁 IP','kick'=>'踢出服务器','op'=>'授予管理员权限','deop'=>'撤销管理员权限','gamemode'=>'更改游戏模式','mute'=>'禁言','unmute'=>'解除禁言','unban'=>'解除封禁','unban-ip'=>'解除 IP 封禁','forget'=>'删除离线记录'] as $op=>$label):?>
<option value="<?=$op?>" <?=str_contains($op,'mute')&&!$v['hammer']?'disabled':''?>><?=$label?></option><?php endforeach;?></select>
<div id="where"><?php inputRow('value','在线玩家或 X Y Z 坐标','');?></div>
<div id="game">游戏模式 <select id="modes" name="mode"><option value="survival">生存</option><option value="creative">创造</option><option value="adventure">冒险</option><option value="spectator">旁观</option></select></div>
<div id="duration"><?php inputRow('minutes','时长（分钟，0 表示永久）','60','number');?></div>
<div id="reason"><?php inputRow('reason','理由（可选）','');?></div>
<?php finishOp('确认操作');?></div><?php endif;?></div>
<?php elseif($tab==='backup' && isset($v['destination'])):?>
<div class="card"><h1>备份设置</h1>
<?php beginOp('schedule');
opt('auto','自动备份',$v['auto']);opt('incremental','增量备份（关闭为全量）',$v['incremental']);
inputRow('time','主机开始时间（HH:mm）',$v['time']);inputRow('repeat','重复间隔（分钟）',$v['repeat'],'number');
inputRow('destination','主机备份目录或其子目录',$v['destination']);inputRow('pattern','文件名称（{time} 为时间）',$v['pattern']);
opt('notifyStart','主机开始时通知',$v['notifyStart']);opt('notifyEnd','主机完成时通知',$v['notifyEnd']);finishOp('保存更改');
if(!$v['busy']){beginOp('backup');finishOp('按已保存设置手动备份');}else echo '正在处理文件，请稍后刷新';?></div>
<div class="card"><h1>服务器备份列表</h1>
<?php if(!$v['backups'])echo '此位置还没有备份';foreach($v['backups'] as $b):?>
<details class="detail"><summary><img class="thumb" width="36" height="36" alt="" src="?backupIcon=1"><?=h($b['time'])?> · <?=h($b['type'])?>备份</summary>
<?=h($b['id'])?> · <?=$b['count']?> 个文件 · <?=round($b['bytes']/1048576,2)?> MiB
<?php beginOp('restore',$b['id']);finishOp('还原备份','已停服，确认替换服务器目录并保留原目录');
beginOp('removeBackup',$b['id']);finishOp('删除备份','确认将此备份移至主机回收站');?></details>
<?php endforeach;?></div>
<?php elseif($tab==='settings' && isset($v['settings'])):?>
<div class="card"><h1>启动设置</h1>
<?php if($v['javaServer']):beginOp('launch');
inputRow('heap','分配内存（MiB）',$v['heap'],'number');?>
<label>内存管理 <select name="memory"><?php foreach(['elastic'=>'弹性分配','fixed'=>'固定内存','custom'=>'自定义初始内存'] as $key=>$text):?>
<option value="<?=$key?>" <?=$v['memory']===$key?'selected':''?>><?=$text?></option><?php endforeach;?></select></label>
<?php inputRow('initial','自定义初始内存（MiB）',$v['initial'],'number');?>
<label>Java 版本 <select name="java"><option value="">自动选择</option><?php foreach($v['runtimes'] as $j):?>
<option value="<?=h($j[0])?>" <?=$v['java']===$j[0]?'selected':''?>><?=h($j[1])?></option><?php endforeach;?></select></label>
<?php inputRow('jvm','JVM 参数',$v['jvm']);opt('nogui','添加 -nogui 参数',$v['nogui']==='true');finishOp('保存启动设置');else:?>此服务端不使用 Java<?php endif;?></div>
<div class="card" id="server-config"><h1>服务器配置</h1>
<?php if($modern && $v['javaServer']): ?>
<div class="row">服务器在多人游戏列表中显示的图标： <button type="button" id="multiplayer-icon">修改图标</button></div>
<?php endif;?>
<?php if(!$v['settings'])echo '请先启动服务端生成 server.properties';else{
beginOp('config');
foreach($v['settings'] as $s){
    echo '<div title="'.h($s['key']).'">';
    if($s['toggle'])opt('p-'.$s['key'],$s['label'],strtolower($s['value'])==='true');
    else inputRow('p-'.$s['key'],$s['label'].($s['secret']?'（留空不变）':''),$s['value'],$s['secret']?'password':'text');
    echo '</div>';
}
finishOp('保存服务器配置');}?></div>
<div class="card"><h1>白名单设置</h1>
<?php beginOp('allowSwitch');opt('target','启用白名单',$v['allow']);finishOp('更改白名单状态','确认更改服务器准入规则');
beginOp('allowAdd');inputRow('target','玩家名称或 UUID','');finishOp('添加');
foreach($v['allowed'] as $a):?><details class="detail"><summary><?=h($a[0].' · '.$a[1])?></summary>
<?php beginOp('allowRemove',$a[0]);finishOp('移出白名单');?></details><?php endforeach;?></div>
<?php endif;?>
<script nonce="<?=h($model['nonce']??'')?>">
(function(){
 function el(id){return document.getElementById(id);}
 if(el('find')&&!el('people')){
   var resources=document.getElementsByTagName('details');
   el('find').oninput=el('find').onkeyup=function(){
     var term=this.value.toLowerCase();
     for(var i=0;i<resources.length;i++){
       var name=resources[i].getAttribute('data-name');
       if(name!==null)resources[i].style.display=name.toLowerCase().indexOf(term)<0?'none':'';
     }
   };
 }
 if(!el('people')||!el('who'))return;
 var rows=el('people').rows, all=false;
 function filter(){var q=el('find').value.toLowerCase();for(var i=0;i<rows.length;i++){
 var r=rows[i];r.style.display=((all||q||r.getAttribute('data-live')==='1')&&r.getAttribute('data-search').indexOf(q)>=0)?'':'none';}}
 el('find').oninput=el('find').onkeyup=filter;
 el('expand').onclick=function(){all=!all;this.innerHTML=all?'收起离线玩家':'展开所有离线玩家';filter();return false;};
 function fields(){
 var op=el('kind').value;
 el('where').style.display=op==='tp'?'':'none';el('game').style.display=op==='gamemode'?'':'none';
 el('duration').style.display=/^(mute|ban|ban-ip)$/.test(op)?'':'none';
 el('reason').style.display=/^(kick|mute|ban|ban-ip)$/.test(op)?'':'none';}
 for(var i=0;i<rows.length;i++)(function(j){
 rows[j].onclick=rows[j].oncontextmenu=function(){el('who').selectedIndex=j;el('playerAction').scrollIntoView();el('kind').focus();return false;};
 })(i);
 el('kind').onchange=fields;fields();filter();
})();
</script>
<?php else: ?>
<div class="card">
<a class="right" href="/">刷新状态</a><h1>远程服务器列表　<span class="muted"><?=$running?> / <?=count($model['servers'])?> 运行中</span></h1>
<?php if (!$model['servers']): ?><p class="muted">请先在主机的开服页导入服务器。</p><?php endif; ?>
<?php foreach ($model['servers'] as $s):
    $detail = '?server=' . rawurlencode($s['id']);
    $address = trim($s['address'] ?? '');
    if ($address === '') $address = $model['host'];
    if (filter_var($address, FILTER_VALIDATE_IP, FILTER_FLAG_IPV6)) $address = '[' . $address . ']';
    if ($address !== '' && $s['port'] && !preg_match('/:\d+$/', $address)) $address .= ':' . (int)$s['port'];
?>
<div class="row">
<div class="server-line">
<div class="server-picture"><img width="44" height="44" alt="" src="?icon=<?=rawurlencode($s['id'])?>"></div>
<div class="server-text">
<h2><a href="<?=h($detail)?>"><?=h($s['name'])?></a></h2>
<div class="muted"><span class="tag"><?=h($s['type'])?></span>
<?=h($s['version'])?>　<span class="<?=$s['state']==='运行中'?'live':''?>"><?=h($s['state'])?></span>
<?php if ($s['port']): ?><span class="port"> · 端口 <?=(int)$s['port']?></span><?php endif; ?>
<?php if ($address !== ''): ?><span class="endpoint">连接地址 <?=h($address)?></span><?php endif; ?></div>
</div>
<div class="server-actions">
<a class="manage" href="<?=h($detail)?>" title="管理服务器" aria-label="管理服务器"><?=$legacy || $model['settingsIcon']==='' ? '&#9881;' : $model['settingsIcon']?></a><?php actionButton($s,$csrf); ?>
</div>
</div></div>
<?php endforeach; ?></div>
<?php endif; ?>
<?php if($modern): ?>
</main>
<dialog id="prompt" aria-labelledby="prompt-title">
<h2 id="prompt-title"></h2>
<div id="prompt-message"></div>
<form id="prompt-form" method="dialog">
<div id="prompt-fields"></div>
<div class="dialog-actions"><button id="approve" type="submit">确定</button><button type="button" id="dismiss">取消</button></div>
</form></dialog>
<?php else: ?></div><?php endif; ?>
</body></html>
