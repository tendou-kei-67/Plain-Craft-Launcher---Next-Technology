<?php
declare(strict_types=1);
$model = json_decode(stream_get_contents(STDIN), true, 512, JSON_THROW_ON_ERROR);
$legacy = preg_match('/MSIE\s+[5-8]\./i', $model['agent']);
$phone = preg_match('/Mobile|Android|iPhone|Windows Phone/i', $model['agent']);
$mode = $legacy ? 'legacy' : ($phone ? 'phone' : 'desktop');
function h(string $value): string { return htmlspecialchars($value, ENT_QUOTES | ENT_SUBSTITUTE, 'UTF-8'); }
$csrf = $model['csrf'];
$selected = null;
$running = 0;
foreach ($model['servers'] as $s) {
    if ($s['id'] === $model['selected']) $selected = $s;
    if ($s['state'] === '运行中') $running++;
}
function actionButton(array $s, string $csrf, string $path = '/'): void {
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
<html lang="zh-CN">
<head>
<meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
<meta http-equiv="X-UA-Compatible" content="IE=edge">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>PCL-NT · 远程控制台</title>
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
</style>
</head>
<body class="<?=$mode?>">
<div class="top">
<?php if ($csrf !== ''): ?>
<form method="post" action="/"><input name="csrf" type="hidden" value="<?=h($csrf)?>"><input name="action" type="hidden" value="logout"><button type="submit">退出登录</button></form>
<?php endif; ?>
<a class="brand" href="/">PCL-NT</a>远程控制台
</div>
<div class="wrap">
<?php if ($csrf === ''): ?>
<div class="card login"><h1>管理员登录</h1>
<?php if ($model['error'] !== ''): ?><p class="warn"><?=h($model['error'])?></p><?php endif; ?>
<form method="post" action="<?=h($model['path'])?>">
<input type="hidden" name="action" value="login">
<label for="password">请输入主机「开服 · 设置」中的管理员密码</label>
<input id="password" name="password" type="password" maxlength="128" autocomplete="current-password">
<button type="submit">登录</button>
</form></div>
<?php elseif ($selected): ?>
<div class="card"><a class="right" href="/">返回列表</a><h1><?=h($selected['name'])?></h1>
<div class="row"><?php actionButton($selected,$csrf,$model['path']); ?><span class="tag"><?=h($selected['type'])?></span>
<?=h($selected['version'])?> · <?=h($selected['state'])?></div></div>
<div class="card"><a class="right" href="?server=<?=h($selected['id'])?>">刷新日志</a><h1>控制台输出</h1>
<pre><?=h(implode("\n", $model['log']) ?: "暂无输出")?></pre></div>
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
<?php if ($s['port']): ?> · 端口 <?=(int)$s['port']?><?php endif; ?>
<?php if ($address !== ''): ?><span class="endpoint">连接地址 <?=h($address)?></span><?php endif; ?></div>
</div>
<div class="server-actions">
<a class="manage" href="<?=h($detail)?>" title="管理服务器" aria-label="管理服务器"><?=$legacy || $model['settingsIcon']==='' ? '&#9881;' : $model['settingsIcon']?></a><?php actionButton($s,$csrf); ?>
</div>
</div></div>
<?php endforeach; ?></div>
<?php endif; ?>
</div></body></html>
