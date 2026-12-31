package com.xraytv.android.web

object WebUiHtml {
    val HTML = """
<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<title>XrayTV — Панель управления</title>
<style>
:root{--bg:#0b0d11;--card:#141821;--card2:#1a202d;--border:#252c3d;--accent:#38bdf8;--green:#10b981;--red:#ef4444;--amber:#f59e0b;--text:#f1f5f9;--muted:#94a3b8}
*{box-sizing:border-box;margin:0;padding:0;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif}
body{background:var(--bg);color:var(--text);padding-bottom:40px}
header{position:sticky;top:0;z-index:10;background:rgba(11,16,27,.95);backdrop-filter:blur(8px);border-bottom:1px solid var(--border);padding:14px 16px;display:flex;align-items:center;justify-content:space-between;gap:10px}
.brand{font-size:19px;font-weight:700;letter-spacing:.3px;display:flex;align-items:center;gap:8px}
.dot{width:10px;height:10px;border-radius:50%;background:var(--muted)}
.dot.on{background:var(--green);box-shadow:0 0 10px var(--green)}
.tabs{display:flex;overflow-x:auto;gap:6px;padding:10px 12px;background:#0e1524;border-bottom:1px solid var(--border)}
.tab{flex:0 0 auto;padding:9px 14px;border-radius:10px;border:1px solid var(--border);background:var(--card);color:var(--muted);font-size:13px;font-weight:600;cursor:pointer}
.tab.active{background:var(--accent);color:#06101a;border-color:var(--accent)}
.wrap{max-width:760px;margin:0 auto;padding:14px}
.card{background:var(--card);border:1px solid var(--border);border-radius:14px;padding:14px;margin-bottom:14px}
.card h3{font-size:15px;margin-bottom:10px;color:var(--accent)}
.row{display:flex;gap:8px;align-items:center;flex-wrap:wrap}
input,textarea,select{width:100%;background:#0b1220;color:var(--text);border:1px solid var(--border);border-radius:10px;padding:10px 12px;font-size:14px;margin-bottom:8px;outline:none}
input:focus,textarea:focus,select:focus{border-color:var(--accent)}
textarea{min-height:82px;font-family:ui-monospace,monospace;font-size:12px}
button{padding:10px 14px;border-radius:10px;border:none;font-size:14px;font-weight:600;cursor:pointer;background:var(--accent);color:#06101a}
button.sec{background:var(--card2);color:var(--text);border:1px solid var(--border)}
button.green{background:var(--green);color:#04150e}
button.red{background:var(--red);color:#fff}
button.sm{padding:6px 10px;font-size:12px;border-radius:8px}
.item{background:var(--card2);border:1px solid var(--border);border-radius:11px;padding:11px 12px;margin-bottom:8px;display:flex;justify-content:space-between;align-items:center;gap:10px}
.item.sel{border-color:var(--accent);box-shadow:0 0 0 1px var(--accent)}
.meta{font-size:12px;color:var(--muted);margin-top:3px;word-break:break-all}
.badge{display:inline-block;padding:2px 7px;border-radius:6px;font-size:11px;font-weight:700;background:#1e293b;color:var(--accent);margin-right:6px}
.badge.direct{color:var(--green)}
.badge.block{color:var(--red)}
.badge.proxy{color:var(--accent)}
.ping{font-weight:700;font-size:12px;min-width:54px;text-align:right}
.ping.good{color:var(--green)}.ping.mid{color:var(--amber)}.ping.bad{color:var(--red)}
.toast{position:fixed;bottom:16px;left:50%;transform:translateX(-50%);background:#1e293b;color:#fff;border:1px solid var(--accent);padding:10px 16px;border-radius:12px;font-size:13px;z-index:99;display:none;max-width:92vw}
.hidden{display:none}
.switch-row{display:flex;justify-content:space-between;align-items:center;padding:8px 0;border-bottom:1px solid #1e2a40}
.switch-row:last-child{border-bottom:none}
.switch-row input[type=checkbox]{width:20px;height:20px;margin:0;accent-color:var(--accent)}
.hint{font-size:12px;color:var(--muted);line-height:1.45;margin-bottom:8px}
pre.log{background:#070b14;border:1px solid var(--border);border-radius:10px;padding:10px;font-size:11px;max-height:360px;overflow:auto;white-space:pre-wrap;color:#cbd5e1}
</style>
</head>
<body>
<header>
  <div class="brand"><span id="vpnDot" class="dot"></span><span>XrayTV</span></div>
  <div class="row">
    <button id="vpnBtn" class="green sm" onclick="toggleVpn()">Подключить</button>
    <button class="sec sm" onclick="loadState()">↻</button>
  </div>
</header>

<div class="tabs">
  <div class="tab active" data-tab="subs" onclick="openTab('subs')">Подписки</div>
  <div class="tab" data-tab="servers" onclick="openTab('servers')">Серверы</div>
  <div class="tab" data-tab="routing" onclick="openTab('routing')">Маршрутизация</div>
  <div class="tab" data-tab="apps" onclick="openTab('apps')">Приложения</div>
  <div class="tab" data-tab="settings" onclick="openTab('settings')">Настройки</div>
  <div class="tab" data-tab="logs" onclick="openTab('logs')">Логи</div>
</div>

<div class="wrap">
  <!-- SUBS -->
  <section id="tab-subs">
    <div class="card">
      <h3>Добавить подписку по URL</h3>
      <input id="subUrl" placeholder="https://example.com/sub/..." autocomplete="off">
      <input id="subName" placeholder="Название (необязательно)">
      <button onclick="addSub()">Добавить подписку</button>
    </div>
    <div class="card">
      <h3>Импорт ссылок или сырого Xray JSON</h3>
      <div class="hint">Поддерживаются vless://, vmess://, trojan://, ss://, wireguard://, hysteria2://, base64 и полноценный Xray JSON.</div>
      <textarea id="rawText" placeholder="Вставьте ссылки (по одной на строку) или JSON конфиг Xray..."></textarea>
      <button onclick="importRaw()">Импортировать</button>
    </div>
    <div class="card">
      <h3>Активные подписки</h3>
      <div id="subsList"></div>
    </div>
  </section>

  <!-- SERVERS -->
  <section id="tab-servers" class="hidden">
    <div class="card">
      <div class="row" style="justify-content:space-between;margin-bottom:10px">
        <h3 style="margin:0">Серверы (<span id="srvCount">0</span>)</h3>
        <div class="row">
          <select id="pingModeSel" style="width:auto;margin:0;padding:6px 10px;font-size:12px">
            <option value="PROXY_GET">Via Proxy GET</option>
            <option value="PROXY_HEAD">Via Proxy HEAD</option>
            <option value="TCP">TCP Ping</option>
          </select>
          <button class="sec sm" onclick="pingAll()">Проверить</button>
        </div>
      </div>
      <input id="srvSearch" placeholder="Поиск сервера (страна, протокол, адрес)..." oninput="renderServers()">
      <div id="serversList"></div>
    </div>
  </section>

  <!-- ROUTING -->
  <section id="tab-routing" class="hidden">
    <div class="card">
      <h3>Маршрут по умолчанию и LAN</h3>
      <select id="routingPreset">
        <option value="GLOBAL">По умолчанию: VPN (исключения через Direct / Block)</option>
        <option value="DIRECT_DEFAULT">По умолчанию: Напрямую (через VPN только правила Proxy)</option>
      </select>
      <select id="domainStrategy">
        <option value="IPIfNonMatch">domainStrategy: IPIfNonMatch (рекомендуется)</option>
        <option value="AsIs">domainStrategy: AsIs (быстрее, без DNS-резолва)</option>
        <option value="IPOnDemand">domainStrategy: IPOnDemand</option>
      </select>
      <div class="switch-row">
        <span>Обход локальной сети (LAN)</span>
        <input type="checkbox" id="bypassLan">
      </div>
      <div style="margin-top:10px"><button onclick="savePreset()">Сохранить режим</button></div>
    </div>

    <div class="card">
      <h3>Добавить / изменить правило Xray</h3>
      <div class="hint">
        Синтаксис доменов (по одному на строку или через запятую):<br>
        <code>domain:example.com</code> · <code>full:api.site.com</code> · <code>keyword:cdn</code> · <code>regexp:^.*\.ru$</code> · <code>geosite:category-ru</code> · <code>geosite:category-ads-all</code><br>
        Синтаксис IP: <code>geoip:ru</code> · <code>geoip:private</code> · <code>192.168.1.0/24</code> · <code>8.8.8.8</code>
      </div>
      <input type="hidden" id="ruleId">
      <input id="ruleName" placeholder="Название правила">
      <select id="ruleOutbound">
        <option value="direct">direct — Напрямую (без VPN)</option>
        <option value="proxy">proxy — Через VPN</option>
        <option value="block">block — Блокировать</option>
      </select>
      <textarea id="ruleDomains" placeholder="Домены: domain:..., full:..., regexp:..., geosite:..."></textarea>
      <textarea id="ruleIps" placeholder="IP / CIDR / GeoIP: geoip:ru, 1.2.3.4/24..." style="min-height:56px"></textarea>
      <div class="row">
        <input id="rulePorts" placeholder="Порты (напр. 80,443)" style="flex:1">
        <input id="ruleNetwork" placeholder="Сеть (tcp / udp / tcp,udp)" style="flex:1">
      </div>
      <div class="row">
        <button onclick="saveRule()">Сохранить правило</button>
        <button class="sec" onclick="clearRuleForm()">Сбросить форму</button>
      </div>
    </div>

    <div class="card">
      <h3>Проверка маршрута для домена / IP</h3>
      <div class="row">
        <input id="testDomainInput" placeholder="example.com, 192.168.1.1" style="flex:1;margin:0">
        <button class="sec" onclick="testDomain()">Проверить</button>
      </div>
      <div id="testDomainRes" class="hint" style="margin-top:8px;margin-bottom:0"></div>
    </div>

    <div class="card">
      <h3>Пользовательские правила (приоритет сверху вниз)</h3>
      <div id="rulesList"></div>
    </div>
  </section>

  <!-- APPS -->
  <section id="tab-apps" class="hidden">
    <div class="card">
      <h3>Раздельное туннелирование по приложениям</h3>
      <select id="perAppMode">
        <option value="ALL">Все приложения через VPN</option>
        <option value="BYPASS">Исключить выбранные (идут напрямую)</option>
        <option value="PROXY_ONLY">Только выбранные идут через VPN</option>
      </select>
      <input id="appSearch" placeholder="Поиск приложения..." oninput="renderApps()">
      <div class="switch-row" style="margin-bottom:8px">
        <span>Показать системные приложения</span>
        <input type="checkbox" id="showSystemApps" onchange="loadApps()">
      </div>
      <div class="row" style="margin-bottom:10px">
        <button onclick="saveApps()">Сохранить список</button>
        <button class="sec" onclick="clearApps()">Сбросить выбор</button>
      </div>
      <div id="appsList"></div>
    </div>
  </section>

  <!-- SETTINGS -->
  <section id="tab-settings" class="hidden">
    <div class="card">
      <h3>HWID и проверка серверов</h3>
      <div class="switch-row"><span>Отправлять HWID при загрузке подписки (x-hwid, x-device-os, x-ver-os, x-device-model)</span><input type="checkbox" id="sendHwid"></div>
      <div class="hint" style="margin-top:6px">Текущий HWID устройства: <code id="deviceHwidVal">—</code></div>
      <input id="customHwid" placeholder="Свой HWID (оставьте пустым для автоматического ID приставки)">
      <div class="hint">URL для проверки Proxy GET / HEAD:</div>
      <input id="pingTestUrl" placeholder="https://www.gstatic.com/generate_204">
    </div>
    <div class="card">
      <h3>DNS и сеть</h3>
      <div class="hint">Удалённый DNS (через VPN):</div>
      <input id="remoteDns" placeholder="1.1.1.1">
      <div class="hint">Прямой DNS (для Direct-правил):</div>
      <input id="domesticDns" placeholder="77.88.8.8">
      <div class="switch-row"><span>Sniffing доменов (http/tls/quic)</span><input type="checkbox" id="enableSniffing"></div>
      <div class="switch-row"><span>FakeDNS (ускоряет DNS и маршрутизацию)</span><input type="checkbox" id="enableFakeDns"></div>
      <div class="switch-row"><span>Mux (мультиплексирование)</span><input type="checkbox" id="enableMux"></div>
      <div class="switch-row"><span>Kill Switch (блокировка трафика вне VPN)</span><input type="checkbox" id="killSwitch"></div>
      <div class="switch-row"><span>Allow Insecure TLS</span><input type="checkbox" id="allowInsecureTls"></div>
      <div class="switch-row"><span>IPv6 в туннеле</span><input type="checkbox" id="enableIpv6"></div>
      <div class="switch-row"><span>Автоподключение при включении приставки</span><input type="checkbox" id="autoConnectOnBoot"></div>
      <div class="switch-row"><span>Автовосстановление туннеля после сна ТВ</span><input type="checkbox" id="wakeRecovery"></div>
      <div class="switch-row"><span>Доступ к SOCKS5 из локальной сети (порт 10808)</span><input type="checkbox" id="allowLanSocks"></div>
      <div class="hint" style="margin-top:8px">Таймер автообновления подписок:</div>
      <select id="subUpdateIntervalHours">
        <option value="0">Выключено</option>
        <option value="-1">По заголовку подписки (сервер)</option>
        <option value="1">Каждый час</option>
        <option value="6">Каждые 6 часов</option>
        <option value="12">Каждые 12 часов</option>
        <option value="24">Каждые 24 часа</option>
        <option value="72">Раз в 3 дня</option>
        <option value="168">Раз в 7 дней</option>
      </select>
      <div class="hint" style="margin-top:8px">Уровень логов Xray-core:</div>
      <select id="logLevel"><option value="warning">warning</option><option value="info">info (подробные маршруты)</option><option value="error">error</option><option value="none">none</option></select>
      <div style="margin-top:8px"><button onclick="saveSettings()">Сохранить настройки</button></div>
    </div>
    <div class="card">
      <h3>Резервная копия и диагностика</h3>
      <div class="row">
        <button class="sec" onclick="exportBackup()">Скачать бэкап</button>
        <button class="sec" onclick="document.getElementById('backupFile').click()">Восстановить бэкап</button>
        <button class="sec" onclick="checkExitIp()">Проверить IP туннеля</button>
      </div>
      <input type="file" id="backupFile" accept=".json" class="hidden" onchange="importBackupFile(this)">
    </div>
    <div class="card">
      <h3>TLS-фрагментация (обход DPI)</h3>
      <div class="switch-row"><span>Включить TLS-фрагментацию</span><input type="checkbox" id="enableFragment"></div>
      <div class="row" style="margin-top:8px">
        <input id="fragPackets" placeholder="packets (tlshello)" style="flex:1">
        <input id="fragLength" placeholder="length (10-20)" style="flex:1">
        <input id="fragInterval" placeholder="interval (10-20)" style="flex:1">
      </div>
    </div>
    <div class="card">
      <h3>Geo-базы (geoip.dat / geosite.dat)</h3>
      <div id="geoInfo" class="hint"></div>
      <input id="geoipUrl" placeholder="URL geoip.dat">
      <input id="geositeUrl" placeholder="URL geosite.dat">
      <div class="row">
        <button onclick="saveSettings()">Сохранить настройки</button>
        <button class="sec" onclick="updateGeo()">Обновить Geo-базы</button>
      </div>
    </div>
  </section>

  <!-- LOGS -->
  <section id="tab-logs" class="hidden">
    <div class="card">
      <div class="row" style="justify-content:space-between;margin-bottom:8px">
        <h3 style="margin:0">Журнал XrayTV</h3>
        <div class="row">
          <button class="sec sm" onclick="loadLogs('all')">Все</button>
          <button class="sec sm" onclick="loadLogs('routes')">Маршруты</button>
          <button class="sec sm" onclick="loadLogs('errors')">Ошибки</button>
          <button class="red sm" onclick="clearLogs()">Очистить</button>
        </div>
      </div>
      <div id="coreVer" class="hint"></div>
      <pre id="logsPre" class="log">Загрузка...</pre>
    </div>
  </section>
</div>

<div id="toast" class="toast"></div>

<script>
let STATE = null;
let APPS = [];
let SELECTED_PKGS = new Set();

function toast(msg){
  const t=document.getElementById('toast');
  t.textContent=msg;t.style.display='block';
  clearTimeout(window._tt);
  window._tt=setTimeout(()=>t.style.display='none',3200);
}

async function api(path, body){
  const opts = body ? {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)} : {method:'GET'};
  const r = await fetch(path, opts);
  const data = await r.json();
  if(body && data.message) toast(data.message);
  return data;
}

function openTab(name){
  document.querySelectorAll('.tab').forEach(el=>el.classList.toggle('active', el.dataset.tab===name));
  document.querySelectorAll('section').forEach(el=>el.classList.add('hidden'));
  document.getElementById('tab-'+name).classList.remove('hidden');
  if(name==='apps' && APPS.length===0) loadApps();
  if(name==='logs') loadLogs();
}

function fmtBytes(b){
  if(b==null||b<0) return '—';
  if(b>=1073741824) return (b/1073741824).toFixed(2)+' ГБ';
  if(b>=1048576) return (b/1048576).toFixed(1)+' МБ';
  return Math.round(b/1024)+' КБ';
}

function esc(s){return (s||'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}

async function loadState(){
  STATE = await api('/api/state');
  const v = STATE.vpn || {};
  const s = STATE.settings || {};
  document.getElementById('vpnDot').className = 'dot' + (v.connected ? ' on' : '');
  const btn = document.getElementById('vpnBtn');
  btn.textContent = v.connected ? 'Отключить' : (v.connecting ? 'Подключение...' : 'Подключить');
  btn.className = (v.connected ? 'red' : 'green') + ' sm';

  // Subs
  const subs = STATE.subscriptions || [];
  document.getElementById('subsList').innerHTML = subs.length ? subs.map(sub=>{
    const used = (sub.uploadBytes>=0 && sub.downloadBytes>=0) ? (sub.uploadBytes+sub.downloadBytes) : -1;
    const info = sub.totalBytes>0 ? (fmtBytes(used)+' / '+fmtBytes(sub.totalBytes)) : 'Подписка';
    const autoStr = sub.autoUpdate === false ? ' · автообн. выкл' : '';
    return '<div class="item"><div><b>'+esc(sub.name)+'</b><div class="meta">'+esc(info+autoStr)+' · '+esc(sub.url)+'</div></div>'
      +'<div class="row"><button class="sec sm" onclick="toggleSubAuto(\''+sub.id+'\')">'+(sub.autoUpdate===false?'Авто: ВЫКЛ':'Авто: ВКЛ')+'</button>'
      +'<button class="sec sm" onclick="updateSub(\''+sub.id+'\')">↻</button>'
      +'<button class="red sm" onclick="deleteSub(\''+sub.id+'\')">✕</button></div></div>';
  }).join('') : '<div class="hint">Подписок пока нет. Добавьте URL выше.</div>';

  // Servers
  renderServers();

  // Routing
  const normPreset = (s.routingPreset === 'DIRECT_DEFAULT' || s.routingPreset === 'BLOCKED_ONLY') ? 'DIRECT_DEFAULT' : 'GLOBAL';
  document.getElementById('routingPreset').value = normPreset;
  document.getElementById('domainStrategy').value = s.domainStrategy || 'IPIfNonMatch';
  document.getElementById('bypassLan').checked = s.bypassLan !== false;
  const rules = STATE.rules || [];
  document.getElementById('rulesList').innerHTML = rules.length ? rules.map(r=>{
    const allP = [].concat(r.domains||[], r.ips||[]);
    const sum = (allP.length>4 ? '('+allP.length+') ' : '') + allP.slice(0,4).join(', ') + (allP.length>4 ? ', ...' : '');
    return '<div class="item" style="opacity:'+(r.enabled?1:0.5)+'">'
      +'<div onclick="editRule(\''+r.id+'\')" style="cursor:pointer;flex:1"><span class="badge '+r.outboundTag+'">'+esc(r.outboundTag.toUpperCase())+'</span><b>'+esc(r.name)+'</b>'
      +'<div class="meta">'+esc(sum)+(r.ports?' · порты:'+esc(r.ports):'')+'</div></div>'
      +'<div class="row"><button class="sec sm" onclick="moveRule(\''+r.id+'\',-1)">↑</button>'
      +'<button class="sec sm" onclick="moveRule(\''+r.id+'\',1)">↓</button>'
      +'<button class="sec sm" onclick="toggleRule(\''+r.id+'\')">'+(r.enabled?'Выкл':'Вкл')+'</button>'
      +'<button class="red sm" onclick="deleteRule(\''+r.id+'\')">✕</button></div></div>';
  }).join('') : '<div class="hint">Пользовательских правил пока нет.</div>';

  // Apps
  document.getElementById('perAppMode').value = s.perAppMode || 'ALL';
  SELECTED_PKGS = new Set(s.perAppPackages || []);
  if(APPS.length) renderApps();

  // Settings
  document.getElementById('pingModeSel').value = s.pingMode || 'PROXY_GET';
  document.getElementById('sendHwid').checked = s.sendHwid !== false;
  document.getElementById('customHwid').value = s.customHwid || '';
  document.getElementById('deviceHwidVal').textContent = STATE.deviceHwid || '—';
  document.getElementById('pingTestUrl').value = s.pingTestUrl || 'https://www.gstatic.com/generate_204';
  document.getElementById('remoteDns').value = s.remoteDns || '1.1.1.1';
  document.getElementById('domesticDns').value = s.domesticDns || '77.88.8.8';
  document.getElementById('enableSniffing').checked = s.enableSniffing !== false;
  document.getElementById('enableFakeDns').checked = !!s.enableFakeDns;
  document.getElementById('enableMux').checked = !!s.enableMux;
  document.getElementById('killSwitch').checked = !!s.killSwitch;
  document.getElementById('allowInsecureTls').checked = !!s.allowInsecureTls;
  document.getElementById('enableIpv6').checked = !!s.enableIpv6;
  document.getElementById('autoConnectOnBoot').checked = !!s.autoConnectOnBoot;
  document.getElementById('wakeRecovery').checked = s.wakeRecovery !== false;
  document.getElementById('logLevel').value = s.logLevel || 'warning';
  const subHours = (s.subUpdateIntervalHours !== undefined && s.subUpdateIntervalHours !== null)
    ? s.subUpdateIntervalHours
    : (s.autoUpdateSubsOnStart !== false ? 24 : 0);
  document.getElementById('subUpdateIntervalHours').value = String(subHours);
  document.getElementById('allowLanSocks').checked = !!s.allowLanSocks;
  document.getElementById('enableFragment').checked = !!s.enableFragment;
  document.getElementById('fragPackets').value = s.fragmentPackets || 'tlshello';
  document.getElementById('fragLength').value = s.fragmentLength || '10-20';
  document.getElementById('fragInterval').value = s.fragmentInterval || '10-20';
  document.getElementById('geoipUrl').value = s.geoipUrl || '';
  document.getElementById('geositeUrl').value = s.geositeUrl || '';
  const g = STATE.geo || {};
  document.getElementById('geoInfo').textContent = 'geoip.dat: '+(g.geoipSizeKb||0)+' КБ · geosite.dat: '+(g.geositeSizeKb||0)+' КБ';
  document.getElementById('coreVer').textContent = STATE.coreVersion || '';
}

async function addSub(){
  const url=document.getElementById('subUrl').value.trim();
  const name=document.getElementById('subName').value.trim();
  if(!url) return toast('Введите URL подписки');
  toast('Загрузка подписки...');
  const r=await api('/api/subscription/add',{url,name});
  if(r.ok){document.getElementById('subUrl').value='';document.getElementById('subName').value='';loadState();}
}
async function updateSub(id){ toast('Обновление...'); await api('/api/subscription/update',{id}); loadState(); }
async function toggleSubAuto(id){ await api('/api/subscription/toggleAutoUpdate',{id}); loadState(); }
async function deleteSub(id){ await api('/api/subscription/delete',{id}); loadState(); }
async function importRaw(){
  const text=document.getElementById('rawText').value.trim();
  if(!text) return toast('Вставьте ссылки или JSON');
  const r=await api('/api/import/raw',{text});
  if(r.ok){document.getElementById('rawText').value='';loadState();}
}
function renderServers(){
  if(!STATE) return;
  const s = STATE.settings || {};
  const q = (document.getElementById('srvSearch')?.value || '').toLowerCase();
  const srvs = (STATE.servers || [])
    .filter(x => !q || (x.name||'').toLowerCase().includes(q) || (x.address||'').toLowerCase().includes(q) || (x.protocol||'').toLowerCase().includes(q))
    .slice()
    .sort((a,b) => (b.pinned?1:0) - (a.pinned?1:0));
  document.getElementById('srvCount').textContent = srvs.length;
  document.getElementById('serversList').innerHTML = srvs.length ? srvs.map(srv=>{
    const sel = srv.id === s.selectedServerId;
    let pCls='', pTxt='—';
    if(srv.pingMs>0){ pTxt=srv.pingMs+' мс'; pCls=srv.pingMs<180?'good':(srv.pingMs<400?'mid':'bad'); }
    else if(srv.pingMs===-1){ pTxt='timeout'; pCls='bad'; }
    return '<div class="item'+(sel?' sel':'')+'" onclick="selectServer(\''+srv.id+'\')">'
      +'<div><span class="badge">'+esc(srv.protocol.toUpperCase())+'</span><b>'+(srv.pinned?'★ ':'')+esc(srv.name)+'</b>'
      +'<div class="meta">'+esc(srv.address)+(srv.port?':'+srv.port:'')+'</div></div>'
      +'<div class="row"><span class="ping '+pCls+'">'+pTxt+'</span>'
      +'<button class="sec sm" onclick="event.stopPropagation();pinServer(\''+srv.id+'\')">'+(srv.pinned?'★':'☆')+'</button>'
      +'<button class="red sm" onclick="event.stopPropagation();deleteServer(\''+srv.id+'\')">✕</button></div></div>';
  }).join('') : '<div class="hint">Серверов нет.</div>';
}
async function pinServer(id){ await api('/api/server/pin',{id}); loadState(); }
async function selectServer(id){ await api('/api/server/select',{id,reconnect:true}); loadState(); }
async function deleteServer(id){ await api('/api/server/delete',{id}); loadState(); }
async function pingAll(){
  const mode=document.getElementById('pingModeSel').value;
  toast('Проверка серверов ('+mode+')...');
  await api('/api/server/ping',{mode});
  loadState();
}
async function toggleVpn(){
  const on = STATE && STATE.vpn && STATE.vpn.connected;
  await api('/api/vpn/control',{action: on ? 'stop' : 'start'});
  setTimeout(loadState, 800);
}
async function savePreset(){
  await api('/api/routing/preset',{
    preset:document.getElementById('routingPreset').value,
    domainStrategy:document.getElementById('domainStrategy').value,
    bypassLan:document.getElementById('bypassLan').checked
  });
  loadState();
}
function editRule(id){
  const r=(STATE.rules||[]).find(x=>x.id===id); if(!r) return;
  document.getElementById('ruleId').value=r.id;
  document.getElementById('ruleName').value=r.name;
  document.getElementById('ruleOutbound').value=r.outboundTag;
  document.getElementById('ruleDomains').value=(r.domains||[]).join('\n');
  document.getElementById('ruleIps').value=(r.ips||[]).join('\n');
  document.getElementById('rulePorts').value=r.ports||'';
  document.getElementById('ruleNetwork').value=r.network||'';
  window.scrollTo({top:180,behavior:'smooth'});
}
function clearRuleForm(){
  ['ruleId','ruleName','ruleDomains','ruleIps','rulePorts','ruleNetwork'].forEach(id=>document.getElementById(id).value='');
}
async function saveRule(){
  const r=await api('/api/routing/rule/save',{
    id:document.getElementById('ruleId').value,
    name:document.getElementById('ruleName').value,
    enabled:true,
    outboundTag:document.getElementById('ruleOutbound').value,
    domains:document.getElementById('ruleDomains').value,
    ips:document.getElementById('ruleIps').value,
    ports:document.getElementById('rulePorts').value,
    network:document.getElementById('ruleNetwork').value
  });
  if(r.ok){clearRuleForm();loadState();}
}
async function toggleRule(id){ await api('/api/routing/rule/toggle',{id}); loadState(); }
async function moveRule(id,delta){ await api('/api/routing/rule/move',{id,delta}); loadState(); }
async function deleteRule(id){ await api('/api/routing/rule/delete',{id}); loadState(); }

async function loadApps(){
  const sys = document.getElementById('showSystemApps')?.checked ? '?system=1' : '';
  APPS = await api('/api/apps'+sys);
  renderApps();
}
function clearApps(){ SELECTED_PKGS.clear(); renderApps(); }
function renderApps(){
  const q=(document.getElementById('appSearch').value||'').toLowerCase();
  const filtered=APPS.filter(a=>a.label.toLowerCase().includes(q)||a.packageName.toLowerCase().includes(q));
  document.getElementById('appsList').innerHTML = filtered.map(a=>{
    const chk = SELECTED_PKGS.has(a.packageName) ? 'checked' : '';
    return '<label class="switch-row" style="cursor:pointer"><div><b>'+esc(a.label)+'</b><div class="meta">'+esc(a.packageName)+'</div></div>'
      +'<input type="checkbox" '+chk+' onchange="togglePkg(\''+a.packageName+'\',this.checked)"></label>';
  }).join('');
}
function togglePkg(pkg,on){ if(on) SELECTED_PKGS.add(pkg); else SELECTED_PKGS.delete(pkg); }
async function saveApps(){
  await api('/api/apps/save',{mode:document.getElementById('perAppMode').value,packages:Array.from(SELECTED_PKGS)});
  loadState();
}
async function saveSettings(){
  await api('/api/settings/save',{
    pingMode:document.getElementById('pingModeSel').value,
    pingTestUrl:document.getElementById('pingTestUrl').value,
    sendHwid:document.getElementById('sendHwid').checked,
    customHwid:document.getElementById('customHwid').value,
    remoteDns:document.getElementById('remoteDns').value,
    domesticDns:document.getElementById('domesticDns').value,
    bypassLan:document.getElementById('bypassLan').checked,
    enableSniffing:document.getElementById('enableSniffing').checked,
    enableFakeDns:document.getElementById('enableFakeDns').checked,
    enableMux:document.getElementById('enableMux').checked,
    killSwitch:document.getElementById('killSwitch').checked,
    allowInsecureTls:document.getElementById('allowInsecureTls').checked,
    enableIpv6:document.getElementById('enableIpv6').checked,
    autoConnectOnBoot:document.getElementById('autoConnectOnBoot').checked,
    wakeRecovery:document.getElementById('wakeRecovery').checked,
    logLevel:document.getElementById('logLevel').value,
    subUpdateIntervalHours:parseInt(document.getElementById('subUpdateIntervalHours').value, 10),
    allowLanSocks:document.getElementById('allowLanSocks').checked,
    enableFragment:document.getElementById('enableFragment').checked,
    fragmentPackets:document.getElementById('fragPackets').value,
    fragmentLength:document.getElementById('fragLength').value,
    fragmentInterval:document.getElementById('fragInterval').value,
    geoipUrl:document.getElementById('geoipUrl').value,
    geositeUrl:document.getElementById('geositeUrl').value
  });
  loadState();
}
async function updateGeo(){ toast('Скачивание Geo-баз...'); await api('/api/geo/update',{}); loadState(); }
async function testDomain(){
  const target=document.getElementById('testDomainInput').value.trim();
  if(!target) return;
  const r=await api('/api/routing/test',{target});
  document.getElementById('testDomainRes').textContent=r.message||'';
}
async function checkExitIp(){ toast('Проверка IP через VPN...'); await api('/api/vpn/exitip',{}); }
function exportBackup(){ window.location='/api/backup/export'; }
async function importBackupFile(input){
  const f=input.files && input.files[0]; if(!f) return;
  const text=await f.text();
  try{
    const obj=JSON.parse(text);
    const r=await api('/api/backup/import',obj);
    if(r.ok) loadState();
  }catch(e){ toast('Невалидный JSON файл'); }
  input.value='';
}
let LAST_LOG_FILTER='all';
async function loadLogs(f){
  if(f) LAST_LOG_FILTER=f;
  const r=await api('/api/logs?filter='+LAST_LOG_FILTER);
  document.getElementById('logsPre').textContent=r.logs||'';
}
async function clearLogs(){ await api('/api/logs/clear',{}); loadLogs(); }

loadState();
</script>
</body>
</html>
""".trimIndent()
}
