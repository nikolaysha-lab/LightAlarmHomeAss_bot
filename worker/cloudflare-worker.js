// Оповещения о свете: SmartESS (DessMonitor) -> Telegram. Cloudflare Worker.
// Каждую минуту: проверка сети + связи с инвертором. Всё подробно — в мини-приложении (кнопка «📱 Открыть»), в чат — только оповещения.
// Секреты: SMARTESS_USER, SMARTESS_PASS, TG_TOKEN, TG_CHAT_ID (несколько id через запятую).
// Переменная WORKER_URL — адрес этого воркера (для приёма нажатий кнопок). KV: STATE.
// Необязательная переменная HC_URL — адрес пинга Healthchecks.io (сторож: тревога, если бот перестал работать).
// Батарея: плата ESP32 рядом с JK BMS раз в минуту шлёт POST /bms с заголовком X-Key.
// Ключ платы выводится из TG_TOKEN (команда /bmskey в боте), отдельный секрет не нужен.
// Прошивка платы обновляется по Wi‑Fi: GitHub Actions -> POST /fw/upload, команда /update в боте.
// Служебные команды: /update (прошивка платы), /health (отчёт о батарее), /dtek (карточка графика ДТЭК), /bmskey
// Привязка BROWSER (браузер Cloudflare) — для картинок графика ДТЭК; без неё всё уходит текстом.

const BASE = "https://api.dessmonitor.com/public/";
const COMPANY_KEY = "bnrl_frRFjEz8Mkn";
const MIN_VOLTAGE = 170;
const STALE_MIN = 30; // столько минут без новых данных от SmartESS = потеря связи (облако само обновляется раз в 5–15 мин)
const LINK_SAVE_SEC = 1200; // отметку «данные SmartESS свежие» пишем в KV не чаще раза в 20 мин


// Оповещения по заряду: от 60% каждые 10%, от 20% каждые 5%
const SOC_LEVELS = [60, 50, 40, 30, 20, 15, 10, 7];
// Инвертор сам отключает батарею по напряжению: Battery Cut-off Voltage = 24,0 В (8S LiFePO4 → 3,0 В на банку ≈ 5%).
// Всё «хватит на …» считаем только до этого запаса, а не до нуля.
const INV_CUTOFF_V = 24.0, RESERVE_SOC = 5;
const SOC_REARM = 3;          // порог снова «взводится», когда заряд поднялся выше него на 3%
const BMS_STALE_MIN = 10;     // нет данных от платы дольше — сообщаем
const BMS_SAVE_SEC = 360;     // данные батареи пишем в KV раз в 6 мин (+ сразу при важных событиях)
// Бюджет записей KV в сутки (лимит 1000): батарея ~240, SmartESS ~72, события/статистика ~30 → ~350 (35%)
const ESP_PRIMARY_MIN = 8;    // плата — главный источник света, пока её данные свежее 8 минут
const APP_PAUSE_MIN = 15;     // на сколько минут плата отпускает Bluetooth для приложения JK
// График отключений ДТЭК (Одеса): зеркало сайта ДТЭК на GitHub, обновляется сообществом каждые несколько минут
const DTEK_GROUP = "2.1"; // группа по умолчанию; поменять можно в мини-приложении (хранится в KV dtek.group)

const DTEK_URL = "https://raw.githubusercontent.com/uapowerguardkit/outage-data-ua/main/data/odesa.json";
const GRID_OFF_A = 1.5;       // «света нет» по плате — только если батарея реально разряжается сильнее 1,5 А
                              // (при 100% инвертор/балансировка тянут ~0,5–1 А и при свете — это не отключение)

// ---------- SmartESS ----------
async function sha1(s) {
  const buf = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(s));
  return [...new Uint8Array(buf)].map(b => b.toString(16).padStart(2, "0")).join("");
}
function quotePlus(v) { // как urllib.parse.quote_plus в Python — подпись должна совпадать
  return encodeURIComponent(String(v))
    .replace(/[!'()*]/g, c => "%" + c.charCodeAt(0).toString(16).toUpperCase())
    .replace(/%20/g, "+");
}
async function call(env, auth, action, params = {}) {
  const act = `&action=${action}` + Object.entries(params).map(([k, v]) => `&${k}=${quotePlus(v)}`).join("");
  const salt = String(Date.now());
  let url;
  if (!auth) {
    const sign = await sha1(salt + (await sha1(env.SMARTESS_PASS)) + act);
    url = `${BASE}?sign=${sign}&salt=${salt}${act}`;
  } else {
    const sign = await sha1(salt + auth.secret + auth.token + act);
    url = `${BASE}?sign=${sign}&salt=${salt}&token=${auth.token}${act}`;
  }
  const resp = await (await fetch(url, { headers: { "User-Agent": "power-watch" } })).json();
  if (resp.err && resp.err !== 0) throw new Error(`${action}: ${resp.err} ${resp.desc}`);
  return resp.dat;
}
async function getAuth(env, force = false) {
  let auth = await env.STATE.get("auth", "json");
  if (!force && auth && Date.now() / 1000 < auth.expire - 600) return auth;
  // повторный вход не чаще раза в 30 мин: если облако просто отвечает ошибкой (инвертор офлайн),
  // не тратим записи KV каждую минуту
  if (force && auth && auth.at && Date.now() / 1000 - auth.at < 1800) return null;
  const dat = await call(env, null, "authSource", {
    usr: env.SMARTESS_USER, "company-key": COMPANY_KEY, source: "1",
    _app_client_: "web", _app_id_: "power-watch", _app_version_: "1.0",
  });
  auth = { token: dat.token, secret: dat.secret, expire: Date.now() / 1000 + Number(dat.expire), at: Date.now() / 1000 };
  await env.STATE.put("auth", JSON.stringify(auth));
  return auth;
}
async function getDevice(env, auth) {
  let dev = await env.STATE.get("dev", "json");
  if (dev) return dev;
  const plants = (await call(env, auth, "queryPlants", { pagesize: 50 }))?.plant || [];
  for (const p of plants) {
    const cols = (await call(env, auth, "webQueryCollectorsEs", { pid: p.pid, page: 0, pagesize: 50 }))?.collector || [];
    for (const c of cols) {
      const devs = (await call(env, auth, "queryCollectorDevices", { pn: c.pn }))?.dev || [];
      if (devs.length) {
        const d = devs[0];
        dev = { pn: c.pn, devcode: d.devcode, devaddr: d.devaddr, sn: d.sn };
        await env.STATE.put("dev", JSON.stringify(dev));
        return dev;
      }
    }
  }
  throw new Error("Инверторы в аккаунте не найдены");
}
async function readInverter(env) {
  try {
    const auth = await getAuth(env);
    return await call(env, auth, "queryDeviceLastData", { ...(await getDevice(env, auth)), i18n: "en" }) || [];
  } catch (e) { // токен мог протухнуть — входим заново (но не чаще раза в 30 мин)
    const auth = await getAuth(env, true);
    if (!auth) throw e;
    await env.STATE.delete("dev");
    return await call(env, auth, "queryDeviceLastData", { ...(await getDevice(env, auth)), i18n: "en" }) || [];
  }
}
function val(points, title) {
  const p = points.find(x => String(x.title).toLowerCase() === title.toLowerCase());
  return p ? p.val : undefined;
}
function num(points, title) {
  const v = parseFloat(val(points, title));
  return isNaN(v) ? null : v;
}
function findGridVoltage(points) {
  const words = ["grid", "ac input", "mains", "utility", "line", "input voltage"];
  for (const p of points) {
    const t = String(p.title || "").toLowerCase();
    if (t.includes("volt") && words.some(w => t.includes(w)) && !t.includes("pv") &&
        !t.includes("battery") && !t.includes("output")) {
      const v = parseFloat(p.val);
      return isNaN(v) ? 0 : v;
    }
  }
  return null;
}

// ---------- батарея (данные от ESP32) ----------
async function getBms(env) {
  const b = await env.STATE.get("bms", "json");
  if (!b || !b.at) return null;
  b.age = nowSec() - b.at;
  b.fresh = b.age < BMS_STALE_MIN * 60 && b.online !== false && b.soc != null;
  return b;
}
function bar(soc) {
  const n = Math.max(0, Math.min(10, Math.round(soc / 10)));
  return "▰".repeat(n) + "▱".repeat(10 - n);
}
function f1(x) { return (Math.round(x * 10) / 10).toString().replace(".", ","); }
function f2(x) { return x.toFixed(2).replace(".", ","); }
function f3(x) { return x.toFixed(3).replace(".", ","); }
function socIcon(soc) { return soc <= 20 ? "🪫" : "🔋"; }
function hours(sec) { // ~11 д 20 ч / ~5 ч 30 мин / ~45 мин (минуты округляем до 10)
  if (sec < 3600) return `~${Math.max(1, Math.round(sec / 60))} мин`;
  if (sec >= 86400) { const t = Math.round(sec / 3600), d = Math.floor(t / 24), h = t % 24; return h ? `~${d} д ${h} ч` : `~${d} д`; }
  const h = Math.floor(sec / 3600), m = Math.round((sec % 3600) / 600) * 10;
  return m === 60 ? `~${h + 1} ч` : m ? `~${h} ч ${m} мин` : `~${h} ч`;
}
function timeCell(b) { // ⏱ хватит ~16 ч  /  ⏱ полная ~1,5 ч
  if (b.current == null || b.remain_ah == null) return null;
  const a = Math.abs(b.current);
  if (b.current < -GRID_OFF_A) {
    const usable = Math.max(0, b.remain_ah - (b.capacity_ah || 0) * RESERVE_SOC / 100); // до отключения инвертора, а не до нуля
    const sec = b.avgW > 30 && b.voltage ? usable * b.voltage / b.avgW * 3600 : usable / a * 3600;
    return `⏱ хватит до <b>${kyivTime((nowSec() + sec) * 1000)}</b> · ${hours(sec).replace("~", "")}`;
  }
  if (b.current > 0.5 && b.capacity_ah && b.soc < 99) { const sec = Math.max(0, b.capacity_ah - b.remain_ah) / a * 3600; return `⏱ полная к <b>${kyivTime((nowSec() + sec) * 1000)}</b> · ${hours(sec).replace("~", "")}`; }
  return null;
}
// ----- оформление «вариант B»: шапка + карточки -----
const quote = rows => rows.length ? `<blockquote>${rows.join("\n")}</blockquote>` : "";
// сообщение: шапка строками подряд, дальше карточки через пустую строку — чтобы текст не шёл сплошняком
const msg = (head, ...cards) => [head.filter(Boolean).join("\n"), ...cards.filter(Boolean)].filter(Boolean).join("\n\n");
const CHG = "🔺", DIS = "🔻";            // значки заряда / разряда
const ICON_BOARD = "📟";   // плата у батареи
function row(icon, label, value) { return `${icon}  ${value}`; }               // таблица: значок + цифры (подпись не выводим)
function lightHead(on, dur, verb) {
  if (on === null || on === undefined) return "⚪ <b>Свет: неизвестно</b>";
  const t = verb ? (on ? "Свет появился" : "Свет пропал") : (on ? "Свет есть" : "Света нет");
  return `${on ? "🟢" : "🔴"} <b>${t}</b>` + (dur ? ` · ${esc(dur)}` : "");
}
function battHead(b) { return `${socIcon(b.soc)} <b>${Math.round(b.soc)}%</b>  ${bar(b.soc)}`; }
function battFlowRow(b) {
  if (b.current == null) return null;
  const w = b.power != null ? Math.abs(b.power) : Math.abs(b.current) * (b.voltage || 0);
  if (b.current > 0.5) return row(CHG, "Заряд", `+${f1(b.current)} А · ${Math.round(w)} Вт`);
  if (b.current < -0.5) return row(DIS, "Разряд", `−${f1(-b.current)} А · ${Math.round(w)} Вт`);
  return row("⏸", "Ток", "0 А");
}
function battTech(b) {
  const R = [];
  const errs = errList(b.err || 0);
  if (errs.length) R.push(`⚠️  <b>${esc(errs.join(", "))}</b>`);
  if (b.dis === false) R.push("⛔  <b>разряд отключён BMS</b>");
  if (b.chg === false && b.soc < 98) R.push("⛔  <b>заряд отключён BMS</b>");
  if (b.voltage != null) R.push(row("🔋", "Напряжение", `${f2(b.voltage)} В`));
  const fl = battFlowRow(b); if (fl) R.push(fl);
  if (b.remain_ah != null) R.push(row("📦", "Ёмкость", `${Math.round(b.remain_ah)} / ${Math.round(b.capacity_ah ?? 0)} А·ч`));
  if (b.cell_min != null && b.cell_max != null) {
    const d = b.cell_max - b.cell_min;
    R.push(row("🧩", "Банки", `Δ ${f3(d)} В ${d >= 0.05 ? "⚠️" : "✅"}`));
  }
  const t = [b.t1, b.t2].filter(x => x != null).map(x => `${f1(x)}°`).join(" / ");
  if (t) R.push(row("🌡️", "Темп.", t));
  if (b.mos_t != null) R.push(row("🌡️", "", `BMS ${f1(b.mos_t)}°`));
  if (b.balancing) R.push(row("⚖️", "", "балансировка"));
  return R;
}
// пуш тревоги батареи: заголовок, текст и карточка (слева заряд, справа банки, разница, температура, ток)
function alarmPush(b, lines, bad) {
  const pl = x => x.replace(/<[^>]+>/g, "").replace(/^[‼️⚠️✅\s]+/u, "");
  const first = pl(lines[0]), [head, why] = first.split(" — ");
  const cs = (b.cells || []).filter(v => v > 0), mn = cs.length ? Math.min(...cs) : null, mx = cs.length ? Math.max(...cs) : null;
  const tt = [b.t1, b.t2].filter(x => x != null);
  const card = { soc: b.soc != null ? String(Math.round(b.soc)) : "", lvl: bad ? "bad" : "ok", head,
    note: bad ? (why || (lines.length > 1 ? pl(lines[1]) : "")) : "всё в порядке",
    cells: cs.length ? `${f2(mn)}–${f2(mx)} В` : "", diff: cs.length ? `${f2(mx - mn)} В` : "", dd: cs.length ? String(mx - mn) : "",
    temp: tt.length ? `${f1(Math.max(...tt))} °C` : "", tmax: tt.length ? String(Math.max(...tt)) : "", cur: b.current != null ? `${f1(b.current)} А` : "" };
  return [(bad ? "‼️ " : "✅ ") + head, lines.map(pl).join("\n"), card];
}
// ----- ошибки BMS (биты JK02), служебные биты не показываем -----
const BMS_ERRORS = {
  0: "сопротивление проводов", 1: "перегрев MOSFET", 2: "число банок не совпадает с настройками",
  5: "перенапряжение батареи", 6: "превышен ток заряда", 7: "КЗ при заряде", 8: "перегрев при заряде",
  9: "слишком холодно для заряда", 10: "ошибка сопроцессора BMS", 11: "банка разряжена ниже минимума",
  12: "батарея разряжена ниже минимума", 13: "превышен ток разряда", 14: "КЗ при разряде",
  15: "перегрев при разряде", 16: "неисправен MOSFET заряда", 17: "неисправен MOSFET разряда",
  20: "не удалось включить разряд", 21: "перегрев батареи", 22: "неисправен датчик температуры",
  23: "ошибка модуля PL", 24: "не снялась защита от КЗ", 25: "превышен ток разряда (ур. 2)",
  26: "превышен ток разряда (ур. 3)", 27: "слишком холодно для разряда",
};
const ERR_MASK = Object.keys(BMS_ERRORS).reduce((m, k) => m | (1 << Number(k)), 0) >>> 0;
function errList(mask) { return Object.keys(BMS_ERRORS).filter(k => (mask >>> 0) & (1 << Number(k))).map(k => BMS_ERRORS[k]); }
const kwh = wh => `${f1(wh / 1000)} кВт·ч`;
function kyivDay(ts = Date.now()) { return new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/Kyiv" }).format(new Date(ts)); }
async function enrich(env, b, st) { // средняя нагрузка за текущее отключение
  st = st || (await getState(env)) || {};
  if (b && st.grid_on === false && st.out && b.st && st.out.wh != null) {
    const h = (nowSec() - st.out.at) / 3600;
    if (h > 1 / 6) b.avgW = Math.max(0, b.st.tot_out - st.out.wh) / h;
  }
  return st;
}
// ---------- здоровье батареи: отчёт раз в месяц / каждые 10 циклов / по команде /health ----------
async function healthAdd(env, wk) {
  const h = (await env.STATE.get("health", "json")) || {};
  h.samples = [...(h.samples || []), wk].slice(-60);
  await env.STATE.put("health", JSON.stringify(h));
}
async function healthText(env) {
  const b = await getBms(env);
  const h = (await env.STATE.get("health", "json")) || {};
  if (!b || b.soc == null) return msg(["🩺 <b>Здоровье батареи</b>"], quote(["Нет данных от платы у батареи"]));
  const now = nowSec(), DAY = 86400;
  const all = [...(h.samples || []), ...(b.wk ? [b.wk] : [])];
  const recent = all.filter(x => now - x.t < 30 * DAY), older = all.filter(x => now - x.t >= 30 * DAY && now - x.t < 60 * DAY);
  const avg = a => a.reduce((s, x) => s + x.d, 0) / a.length;
  let warn = false;
  const A = [];
  if (b.soh != null) A.push(row("💚", "", `SOH ${Math.round(b.soh)}% <i>(по данным BMS)</i>`));
  if (b.cycles != null) A.push(row("🔁", "", `циклов: ${b.cycles}` + (h.rep && h.rep.cycles != null ? ` · +${b.cycles - h.rep.cycles} с прошлого отчёта` : "")));
  if (b.capacity_ah) A.push(row("📦", "", `${Math.round(b.capacity_ah)} А·ч <i>(ёмкость из настроек BMS)</i>`));
  const C = ["🧩 <b>Банки под нагрузкой</b>"];
  if (!recent.length) C.push("Пока мало данных — нужен хотя бы один разряд от батареи (ток больше 3 А)");
  else {
    const cnt = {}; recent.forEach(x => cnt[x.idx] = (cnt[x.idx] || 0) + 1);
    const [k, c] = Object.entries(cnt).sort((x, y) => y[1] - x[1])[0];
    C.push(row("⬇️", "", `слабее всех банка №${k} — в ${c} из ${recent.length} разрядов`));
    const a = avg(recent), mark = a >= 0.1 ? "‼️" : a >= 0.05 ? "⚠️" : "✅";
    if (a >= 0.05) warn = true;
    let trend = "";
    if (older.length) { const o = avg(older); trend = a > o * 1.3 && a - o > 0.01 ? ` · растёт (было ${f3(o)})` : " · стабильно"; if (trend.includes("растёт")) warn = true; }
    C.push(row("📏", "", `разброс ~${f3(a)} В ${mark}${trend}`));
  }
  const cs = (b.cells || []).filter(v => v > 0);
  if (cs.length >= 2) C.push(row("😴", "", `сейчас Δ ${f3(Math.max(...cs) - Math.min(...cs))} В`));
  const W = [];
  const rs = (b.res || []).map((v, i) => [v, i + 1]).filter(x => x[0] > 0);
  if (rs.length) {
    const [mx, i] = rs.sort((x, y) => y[0] - x[0])[0];
    if (mx > 0.2) warn = true;
    W.push(row("🔌", "", `провода балансировки до ${f3(mx)} Ом ` + (mx > 0.2 ? `⚠️ проверьте контакт банки №${i}` : "✅")));
  }
  return msg(["🩺 <b>Здоровье батареи</b>", warn ? "⚠️ Есть на что посмотреть" : "✅ Всё в норме"], quote(A), quote(C), quote(W));
}
async function healthDaily(env) { // раз в день в 10:xx: итог разряда + плановый отчёт
  const today = kyivDay();
  if ((await env.STATE.get("health_day")) === today) return;
  await env.STATE.put("health_day", today);
  const b = await env.STATE.get("bms", "json");
  if (!b || !b.at) return;
  if (b.wk && nowSec() - b.wk.t > 6 * 3600) { await healthAdd(env, b.wk); b.wk = null; await env.STATE.put("bms", JSON.stringify(b)); }
  const h = (await env.STATE.get("health", "json")) || {};
  const month = kyivDay().slice(0, 7), day1 = kyivDay().endsWith("-01");
  if (!h.rep) { h.rep = { t: nowSec(), cycles: b.cycles ?? null, month }; await env.STATE.put("health", JSON.stringify(h)); return; }
  const byCycles = b.cycles != null && h.rep.cycles != null && b.cycles - h.rep.cycles >= 10;
  if ((day1 && h.rep.month !== month) || byCycles) {
    const ht = await healthText(env);
    await tgSendAll(env, ht, NIGHT_SILENT, undefined, "health");
    { const warn = ht.includes("Есть на что посмотреть"), cs = (b.cells || []).filter(v => v > 0);
      const mon = new Intl.DateTimeFormat("ru-RU", { timeZone: "Europe/Kyiv", month: "long" }).format(new Date());
      await pushSend(env, "health", `🩺 Здоровье батареи · ${mon}`, plainLines(ht).slice(1).join("\n"),
        { soc: b.soh != null ? String(Math.round(b.soh)) : "", lvl: warn ? "warn" : "ok", head: `Здоровье батареи · ${mon}`,
          note: (warn ? "есть на что посмотреть" : "всё в норме") + (b.cycles != null ? ` · ${b.cycles} циклов` : ""),
          cyc: b.cycles != null && h.rep.cycles != null ? `+${b.cycles - h.rep.cycles}` : "",
          diff: cs.length >= 2 ? `${f3(Math.max(...cs) - Math.min(...cs))} В` : "", cap: b.capacity_ah ? `${Math.round(b.capacity_ah)} А·ч` : "" }); }
    h.rep = { t: nowSec(), cycles: b.cycles ?? null, month };
    await env.STATE.put("health", JSON.stringify(h));
  }
}
// диагностика от платы: числа с ограничениями, причина перезагрузки — короткая строка
function boardDiag(g) {
  if (!g || typeof g !== "object") return null;
  const n = (v, lo, hi) => Number.isFinite(+v) ? Math.min(hi, Math.max(lo, Math.round(+v))) : 0;
  return { up: n(g.up, 0, 1e9), boots: n(g.boots, 0, 999), off: n(g.off, 0, 1e7), nf: n(g.nf, 0, 1e7), drops: n(g.drops, 0, 9999),
    rmin: g.rmin != null ? n(g.rmin, -120, 0) : null, rst: typeof g.rst === "string" ? g.rst.slice(0, 40) : "" };
}
// почему плата молчала — по её же счётчикам
function diagText(g, gap) {
  if (!g) return ["плата без диагностики — обновите прошивку"];
  const out = [], min = s => fmtDuration(s);
  const raz = k => k % 10 >= 2 && k % 10 <= 4 && (k % 100 < 12 || k % 100 > 14) ? `${k} раза` : `${k} раз`;
  if (g.boots > 0) out.push(`перезагружалась ${raz(g.boots)}` + (g.rst ? ` · ${rstRu(g.rst)}` : ""));
  else if (g.up < gap) out.push("плата выключалась или перезагружалась" + (g.rst ? ` · ${rstRu(g.rst)}` : ""));
  if (g.off >= 60) out.push(`Wi‑Fi не было ${min(g.off)}` + (g.drops > 1 ? ` · отваливался ${raz(g.drops)}` : ""));
  if (g.nf >= 60) out.push(`Wi‑Fi был, а интернета нет ${min(g.nf)} — роутер или провайдер`);
  if (g.rmin != null) out.push(`сигнал до ${g.rmin} дБм` + (g.rmin <= -80 ? " — слабый" : g.rmin <= -72 ? " — на грани" : ""));
  if (!out.length) out.push("плата Wi‑Fi не теряла и отправляла — данные не доходили до бота");
  return out;
}
function rstRu(r) {
  const m = [[/power ?on/i, "пропадало питание"], [/brownout/i, "просело питание"], [/watchdog/i, "зависла (сторожевой таймер)"],
    [/software|sw_|restart/i, "перезагрузка по программе"], [/panic|exception/i, "сбой программы"], [/deep ?sleep/i, "сон"], [/ext|pin/i, "кнопка RESET"]];
  for (const [re, t] of m) if (re.test(r)) return t;
  return r;
}
async function bmsKey(env) { return (await sha1("bms-" + env.TG_TOKEN)).slice(0, 24); }
async function handleBms(request, env) {
  if (request.headers.get("X-Key") !== await bmsKey(env)) return new Response("forbidden", { status: 403 });
  const d = await request.json();
  const now = nowSec();
  const prev = (await env.STATE.get("bms", "json")) || {};
  const pauseUntil = Number(await env.STATE.get("app_pause_until")) || 0;
  const pause = pauseUntil > now ? Math.ceil((pauseUntil - now) / 60) : 0;
  const b = {
    at: now, online: d.online !== false, paused: pause > 0, rssi: d.rssi != null ? Math.round(d.rssi) : null,
    soc: d.soc, remain_ah: d.remain_ah,
    capacity_ah: d.capacity_ah || (d.remain_ah != null && d.soc > 1 ? Math.round(d.remain_ah / d.soc * 1000) / 10 : null), voltage: d.voltage, current: d.current,
    power: d.power, cell_min: d.cell_min, cell_max: d.cell_max, t1: d.t1, t2: d.t2, mos_t: d.mos_t,
    cycles: d.cycles, balancing: !!d.balancing,
    grid: typeof d.grid === "boolean" ? d.grid : null,
    chg: typeof d.chg === "boolean" ? d.chg : null, dis: typeof d.dis === "boolean" ? d.dis : null,
    err: d.err != null ? (Number(d.err) & ERR_MASK) >>> 0 : 0,
    cells: Array.isArray(d.cells) ? d.cells.slice(0, 32) : null,
    e_in: d.e_in, e_out: d.e_out,
    soh: d.soh, res: Array.isArray(d.res) ? d.res.slice(0, 32) : null,
    fw: d.fw != null ? String(d.fw) : (prev.fw ?? null),
    dg: boardDiag(d.dg),  // что плата сама знает об обрыве (Wi-Fi, перезагрузки, сигнал)
    wk: prev.wk || null, // худший разброс банок под нагрузкой за текущий разряд (для отчёта о здоровье)
  };
  // статистика энергии: плата шлёт Вт·ч с момента включения, бот копит по дням
  const today = kyivDay();
  const ps = prev.st || {};
  const st = ps.day === today ? { ...ps } : { day: today, in: 0, out: 0, tot_out: ps.tot_out || 0, tot_in: ps.tot_in || 0,
    prev: ps.day ? { day: ps.day, in: ps.in || 0, out: ps.out || 0 } : null }; // вчерашние итоги — для приложения
  const din = d.e_in == null ? 0 : (prev.e_in != null && d.e_in >= prev.e_in ? d.e_in - prev.e_in : d.e_in);
  const dout = d.e_out == null ? 0 : (prev.e_out != null && d.e_out >= prev.e_out ? d.e_out - prev.e_out : d.e_out);
  b.st = st;
  if (!b.online) b.grid = null;
  // свет по току батареи считаем сами (с запасом), плата лишь будит бота при смене:
  // разряд сильнее 1,5 А — света нет; ток выше −0,5 А — свет есть; между — как было
  if (b.online && b.current != null) b.grid = b.current < -GRID_OFF_A ? false : b.current > -0.5 ? true : (prev.grid ?? true);
  if (b.online && b.soc == null) b.online = false;
  if (!b.online) { b.chg = prev.chg ?? null; b.dis = prev.dis ?? null; b.err = prev.err || 0; }
  // здоровье: запоминаем самый большой разброс банок под нагрузкой (разряд > 3 А)
  const cv = (b.cells || []).filter(v => v > 0);
  if (b.online && b.current < -3 && cv.length >= 2) {
    const mn = Math.min(...cv), dd = Math.max(...cv) - mn;
    if (!b.wk || dd >= b.wk.d) b.wk = { d: Math.round(dd * 1000) / 1000, idx: cv.indexOf(mn) + 1, soc: b.soc, t: now };
  }
  if (prev.grid === false && b.grid === true && b.wk) { await healthAdd(env, b.wk); b.wk = null; }

  // --- срочные оповещения BMS: ошибки, отключение заряда/разряда ---
  if (b.online && prev.at) {
    const newErr = (b.err & ~(prev.err || 0)) >>> 0, goneErr = ((prev.err || 0) & ~b.err) >>> 0;
    const bad = [], good = [];
    if (b.dis === false && prev.dis !== false) bad.push("‼️ <b>BMS отключила разряд</b> — инвертор не может брать энергию из батареи");
    if (b.chg === false && prev.chg !== false && b.soc < 98) bad.push(`⚠️ <b>BMS отключила заряд</b> при ${Math.round(b.soc)}%`);
    if (newErr) bad.push(`⚠️ <b>BMS: ${esc(errList(newErr).join(", "))}</b>`);
    if (b.dis === true && prev.dis === false) good.push("✅ <b>BMS снова разрешила разряд</b>");
    if (b.chg === true && prev.chg === false && (prev.soc ?? 100) < 98) good.push("✅ <b>BMS снова разрешила заряд</b>");
    if (goneErr && !b.err) good.push(`✅ <b>Ошибка BMS снята</b> — ${esc(errList(goneErr).join(", "))}`);
    if (bad.length) await tgSendAll(env, msg([...bad, battHead(b)], quote(battTech(b))));
    else if (good.length) await tgSendAll(env, msg([...good, battHead(b)]), SILENT);
    if (bad.length || good.length) await pushSend(env, "alarm", ...alarmPush(b, bad.length ? bad : good, !!bad.length));
  }

  // быстрое определение света по току батареи (до оповещений по заряду — чтобы в них было актуальное «свет есть/нет»)
  if (b.grid != null) await setGrid(env, b.grid, null, "battery", { ...b, age: 0, fresh: true });

  // --- оповещения по заряду ---
  let alerts = null;
  if (b.online) {
    alerts = (await env.STATE.get("soc_alerts", "json")) || { low: null, full: true };
    const soc = b.soc;
    let changed = false;
    // взводим обратно пороги, если батарея подзарядилась
    if (alerts.low != null && soc >= alerts.low + SOC_REARM) {
      const above = SOC_LEVELS.filter(l => l > soc - SOC_REARM);
      alerts.low = above.length ? Math.min(...above) : null; changed = true;
    }
    // самый низкий пересечённый порог, о котором ещё не сообщали
    const crossed = SOC_LEVELS.filter(l => soc <= l && (alerts.low == null || l < alerts.low));
    if (crossed.length) {
      const lvl = Math.min(...crossed);
      alerts.low = lvl; changed = true;
      const title = lvl <= 7 ? `🪫‼️ <b>Инвертор вот-вот отключится</b> — при ~${RESERVE_SOC}% (${f1(INV_CUTOFF_V)} В)`
                  : lvl <= 10 ? `🪫‼️ <b>Батарея почти пуста</b> — инвертор отключится при ~${RESERVE_SOC}%`
                  : lvl <= 20 ? "🪫 <b>Батарея садится</b> — пора экономить" : `🔋 <b>Заряд батареи ${lvl}%</b>`;
      const st = await enrich(env, b);
      const lh = st.grid_on !== undefined ? lightHead(st.grid_on, st.since ? fmtDuration(now - st.since) : "") : null;
      const fl = battFlowRow(b); let pl = null; try { pl = await progLine(env, { ...b, fresh: true }, st.grid_on); } catch (e) {}
      const socText = msg([title], [lh, battHead(b), timeCell(b)].filter(Boolean).join("\n"), quote([fl, pl].filter(Boolean)));
      await tgSendAll(env, socText, lvl > 20 ? NIGHT_SILENT : undefined, undefined, "soc");
      const sl = plainLines(socText);
      await pushSend(env, lvl <= 10 ? "critical" : "battery", (lvl <= 10 ? "‼️ " : "🟠 ") + sl[0].replace(/^[🪫🔋‼️\s]+/u, ""), sl.slice(1).join("\n"),
        pushCard({ ...b, fresh: true }, st.grid_on === false && st.since ? "без света " + hClock(now - st.since) : "", pl));
    }
    // начало заряда: запоминаем, с какого % и когда начали (сбрасываем, если батарея снова пошла в разряд)
    if (b.current > 0.5 && !alerts.cs && soc < 100) { alerts.cs = { soc, at: now, wh: st.tot_in || 0 }; changed = true; }
    if (b.current < -GRID_OFF_A && alerts.cs) { delete alerts.cs; changed = true; }
    // полный заряд
    // взводим: после отключения света (если батарея хоть немного потратилась) или при падении ниже 95%
    if (alerts.full && (soc < 95 || (b.grid === false && soc < 100))) { alerts.full = false; changed = true; }
    if (soc >= 100 && !alerts.full && b.grid !== false) {
      alerts.full = true; changed = true;
      const cs = alerts.cs, R = [];
      const fullCard = { soc: "100", note: cs ? `с ${Math.round(cs.soc)}% до 100%` : "", right: cs ? "за " + hClock(now - cs.at) : "" };
      if (cs) {
        R.push(row(CHG, "", `${Math.round(cs.soc)}% → 100% за ${fmtDuration(now - cs.at)}`));
        const wh = (st.tot_in || 0) + din - (cs.wh || 0);
        if (wh > 10) R.push(row("⚡", "", `зарядили ${kwh(wh)}`));
      }
      R.push(row("📦", "Ёмкость", `${Math.round(b.remain_ah ?? 0)} А·ч`), row("🔋", "Напряжение", `${f2(b.voltage ?? 0)} В`));
      delete alerts.cs;
      await tgSendAll(env, msg(["✅ <b>Батарея заряжена</b>", `🔋 <b>100%</b>  ${bar(100)}`], quote(R)), SILENT, undefined, "full");
      await pushSend(env, "full", "✅ Батарея заряжена", [fullCard.note, fullCard.right].filter(Boolean).join(" · "), fullCard);
    }
    if (changed) await env.STATE.put("soc_alerts", JSON.stringify(alerts));
  }

  // сохраняем не чаще раза в 5 минут (или сразу, если что-то важное изменилось)
  const important = !prev.at || prev.online !== b.online || prev.paused !== b.paused || prev.grid !== b.grid ||
    prev.lost ||
    prev.err !== b.err || prev.chg !== b.chg || prev.dis !== b.dis || (prev.wk && !b.wk) || prev.fw !== b.fw;
  const saving = important || now - prev.at >= BMS_SAVE_SEC;
  st.tot_out = (st.tot_out || 0) + dout; st.tot_in = (st.tot_in || 0) + din;
  if (saving) { st.in = (st.in || 0) + din; st.out = (st.out || 0) + dout; }
  else { b.e_in = prev.e_in; b.e_out = prev.e_out; } // не сохраняем — дельту учтём при сохранении (итоги выше — только для этого ответа)
  // история для графиков: точка раз в ~6 мин за сутки + почасовые итоги за неделю (пишется вместе с данными батареи — лишних записей в KV нет)
  b.h24 = prev.h24 || []; b.h7 = prev.h7 || [];
  if (saving && b.online && b.soc != null) {
    const w = b.current != null ? Math.round(b.current * (b.voltage || 0)) : 0;
    const off = b.grid === false ? 1 : 0;
    b.h24.push([Math.round(now), Math.round(b.soc), w, off]);
    while (b.h24.length && b.h24[0][0] < now - 2 * 86400) b.h24.shift(); // двое суток — для «Вчера» в приложении
    const hr = Math.floor(now / 3600) * 3600, last = b.h7[b.h7.length - 1];
    if (last && last[0] === hr) { last[1] = Math.round(b.soc); last[2] += Math.round(dout); last[3] += Math.round(din); last[4] = last[4] || off; }
    else b.h7.push([hr, Math.round(b.soc), Math.round(dout), Math.round(din), off]);
    while (b.h7.length && b.h7[0][0] < hr - 7 * 86400) b.h7.shift();
  }
  if (saving) {
    if (prev.lost) {
      const why = diagText(b.dg, now - prev.at);
      b.lastOut = { a: prev.at, b: now, why };
      await tgSendAll(env, msg([`${ICON_BOARD} <b>Плата у батареи снова на связи</b>`], quote([row("⏳", "", `не было данных ${fmtDuration(now - prev.at)}`), ...why.map(t => row("🔎", "", t))])), SILENT, undefined, "link");
      await linkPush(env, "board", true, now - prev.at, { soc: b.soc, why, cloudOk: !((await env.STATE.get("link", "json")) || {}).lost });
    }
    await env.STATE.put("bms", JSON.stringify(b));
  }
  const update = await fwCheck(env, b.fw);
  return new Response(JSON.stringify({ ok: true, pause, update }), { headers: { "content-type": "application/json" } });
}

// ---------- обновление прошивки платы по Wi‑Fi ----------
// GitHub Actions после сборки шлёт файл сюда (POST /fw/upload, ключ платы), бот хранит его в KV.
// По команде /update бот в ответе на данные платы говорит update:true — плата сама скачивает /fw/bin и перезагружается.
async function fwUpload(request, env) {
  if (request.headers.get("X-Key") !== await bmsKey(env)) return new Response("forbidden", { status: 403 });
  const ver = String(request.headers.get("X-Ver") || ""), md5 = String(request.headers.get("X-Md5") || "");
  if (!/^\d+$/.test(ver) || !/^[0-9a-f]{32}$/.test(md5)) return new Response("bad meta", { status: 400 });
  const bin = await request.arrayBuffer();
  if (bin.byteLength < 100000) return new Response("too small", { status: 400 });
  await env.STATE.put("fw_bin", bin);
  await env.STATE.put("fw_meta", JSON.stringify({ ver, md5, size: bin.byteLength, at: nowSec() }));
  const b = await getBms(env);
  if (!b || b.fw !== ver)
    await tgSendAll(env, msg([`🆕 <b>Готова прошивка платы №${ver}</b>`], quote([`${ICON_BOARD}  сейчас на плате: ${b && b.fw ? "№" + esc(b.fw) : "неизвестно"}`, "⬆️  Обновить по Wi‑Fi: /update"])), SILENT);
  return new Response("ok");
}
async function fwServe(request, env, what) {
  const url = new URL(request.url);
  if (url.searchParams.get("k") !== await bmsKey(env)) return new Response("forbidden", { status: 403 });
  if (what === "md5") { const m = await env.STATE.get("fw_meta", "json"); return new Response(m ? m.md5 : "", { status: m ? 200 : 404 }); }
  const bin = await env.STATE.get("fw_bin", "arrayBuffer");
  if (!bin) return new Response("no firmware", { status: 404 });
  return new Response(bin, { headers: { "content-type": "application/octet-stream", "content-length": String(bin.byteLength) } });
}
async function fwCheck(env, cur) { // вызывается при каждом приёме данных платы
  const req = await env.STATE.get("fw_req", "json");
  if (!req) return false;
  if (cur === req.ver) { // плата уже на новой версии
    await env.STATE.delete("fw_req");
    await tgSendAll(env, msg([`✅ <b>Плата обновлена до прошивки №${esc(cur)}</b>`]), SILENT);
    return false;
  }
  if (nowSec() - req.at > 15 * 60) {
    await env.STATE.delete("fw_req");
    await tgSendAll(env, msg(["⚠️ <b>Плата не обновилась за 15 мин</b>"], quote([`${ICON_BOARD}  осталась прошивка №${esc(cur ?? "?")}`, "Попробуйте ещё раз: /update"])));
    return false;
  }
  return true;
}
async function fwText(env) {
  const m = await env.STATE.get("fw_meta", "json"), b = await getBms(env), req = await env.STATE.get("fw_req", "json");
  const cur = b && b.fw ? `№${esc(b.fw)}` : "неизвестно (прошивка без обновления по Wi‑Fi)";
  const rows = [`${ICON_BOARD}  на плате: ${cur}`, `🆕  последняя сборка: ${m ? `№${m.ver} · ${Math.round(m.size / 1024)} КБ` : "нет"}`];
  if (req) rows.push(`⏳  обновление запрошено ${fmtDuration(nowSec() - req.at)} назад`);
  const can = m && b && b.fw && b.fw !== m.ver && !req;
  return { text: msg(["⬆️ <b>Прошивка платы</b>"], quote(rows), can ? null : `<i>${!m ? "Сборок пока нет" : !b || !b.fw ? "Первый раз прошейте плату по USB, дальше — по Wi‑Fi" : req ? "Ждём, пока плата скачает прошивку (~1–2 мин)" : "Обновлять нечего — на плате последняя версия"}</i>`),
           kb: can ? { inline_keyboard: [[{ text: `⬆️ Обновить до №${m.ver}`, callback_data: "fw:go" }]] } : undefined };
}

// Плата перестала присылать данные (проверяется раз в минуту)
async function checkBmsLink(env) {
  const prev = await env.STATE.get("bms", "json");
  if (!prev || !prev.at || prev.lost) return;
  const age = nowSec() - prev.at;
  if (age > BMS_STALE_MIN * 60) {
    prev.lost = true;
    await env.STATE.put("bms", JSON.stringify(prev));
    const link = (await env.STATE.get("link", "json")) || {};
    await tgSendAll(env, msg([`⚠️ <b>Нет данных от платы у батареи</b> · ${fmtDuration(age)}`],
      quote(link.lost ? ["☁️  SmartESS тоже молчит — скорее всего, дома нет интернета"]
                      : ["📟  Проверьте, что плата включена и ловит Wi‑Fi", "💡  Свет пока определяется по SmartESS · до 15 мин"])), NIGHT_SILENT, undefined, "link");
    await linkPush(env, "board", false, age, { lastAt: prev.at, cloudOk: !link.lost });
  }
}

// ---------- форматирование ----------
const esc = t => String(t).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
/** Длительность часами через двоеточие: 6:05 (больше суток — тоже в часах: 27:40) */
function hClock(sec) {
  sec = Math.max(0, Math.floor(sec));
  return `${Math.floor(sec / 3600)}:${String(Math.floor((sec % 3600) / 60)).padStart(2, "0")}`;
}
function fmtDuration(sec) {
  sec = Math.max(0, Math.floor(sec));
  const d = Math.floor(sec / 86400), h = Math.floor((sec % 86400) / 3600), m = Math.floor((sec % 3600) / 60);
  const parts = [];
  if (d) parts.push(`${d} д`);
  if (h) parts.push(`${h} ч`);
  if (m || !parts.length) parts.push(`${m} мин`);
  return parts.join(" ");
}
function kyivTime(ts = Date.now()) {
  return new Intl.DateTimeFormat("ru-RU", { timeZone: "Europe/Kyiv", hour: "2-digit", minute: "2-digit" }).format(new Date(ts));
}
const nowSec = () => Date.now() / 1000;

// ---------- Telegram ----------
function chatIds(env) { return String(env.TG_CHAT_ID).split(",").map(s => s.trim()).filter(Boolean); }
async function tg(env, method, body) {
  return fetch(`https://api.telegram.org/bot${env.TG_TOKEN}/${method}`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
  });
}
// тихо: мелкие новости всегда, «средние» — ночью (23:00–07:00). Свет, садящаяся батарея и ошибки BMS — всегда со звуком
const SILENT = "silent", NIGHT_SILENT = "night";
function isNight() { const h = Number(new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Kyiv", hour: "2-digit", hour12: false }).format(new Date())); return h >= 23 || h < 7; }
// Сообщения откладываем до конца обработки: если запись в KV не удалась (например, исчерпан дневной лимит),
// состояние не сохранится — и сообщение не уйдёт, иначе оно повторялось бы каждую минуту
async function deferSends(env, fn) {
  const e = Object.create(env); e.__q = [];
  const res = await fn(e);
  for (const a of e.__q) typeof a === "function" ? await a(env) : await tgSendAll(env, ...a);
  return res;
}
// ---------- пуши в приложение «Свет дома» (Firebase Cloud Messaging) ----------
// Шлём data-сообщения: приложение само показывает уведомление в своём канале (звук настраивается по типу)
// и сразу обновляет виджет. Типы: off, on, battery, schedule, refresh (тихо, только виджет).
// Ошибки пушей никогда не мешают Telegram.
const b64u = buf => btoa(String.fromCharCode(...new Uint8Array(buf))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const b64uStr = s => b64u(new TextEncoder().encode(s));
let fcmTokCache = null;
async function fcmAccess(env) {
  const now = nowSec();
  if (fcmTokCache && fcmTokCache.exp > now + 60) return fcmTokCache;
  const kv = await env.STATE.get("fcm_tok", "json");
  if (kv && kv.exp > now + 60) return (fcmTokCache = kv);
  const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT);
  const pem = sa.private_key.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), c => c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const unsigned = b64uStr(JSON.stringify({ alg: "RS256", typ: "JWT" })) + "." + b64uStr(JSON.stringify({
    iss: sa.client_email, scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600 }));
  const jwt = unsigned + "." + b64u(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)));
  const r = await fetch("https://oauth2.googleapis.com/token", { method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + jwt });
  const j = await r.json();
  if (!j.access_token) throw new Error("FCM: Google не выдал токен — " + JSON.stringify(j).slice(0, 200));
  fcmTokCache = { t: j.access_token, exp: now + (j.expires_in || 3600), pid: sa.project_id };
  try { await env.STATE.put("fcm_tok", JSON.stringify(fcmTokCache), { expirationTtl: 3600 }); } catch (e) {}
  return fcmTokCache;
}
// HTML телеграм-сообщения → обычный текст: первая строка — заголовок, остальное — текст уведомления
function plainLines(html) {
  return String(html).replace(/<br\s*\/?>/gi, "\n").replace(/<[^>]+>/g, "")
    .replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, "\"").replace(/&#39;/g, "'").replace(/&amp;/g, "&")
    .split("\n").map(s => s.replace(/\s+/g, " ").trim()).filter(Boolean);
}
// поля карточки в шторке: заряд крупно, строка под ним, строка справа от заголовка, нижний ряд
const noIcon = t => String(t || "").replace(/^[^\p{L}\p{N}]+/u, "").trim();
function pushCard(b, right, pl) {
  const fresh = b && b.fresh && b.soc != null;
  return { soc: fresh ? String(Math.round(b.soc)) : "", note: fresh ? noIcon(plainLines(timeCell(b) || "")[0]) : "",
    right: noIcon(right), r1: pl ? noIcon(plainLines(pl).join(" ")) : "" };
}
async function pushSend(env, type, title, body, card) {
  if (env.__q) { env.__q.push(e => pushSend(e, type, title, body, card)); return; } // как и Telegram — после записи состояния
  if (!env.FCM_SERVICE_ACCOUNT) return;
  try {
    const reg = (await env.STATE.get("fcm", "json")) || { tokens: {} };
    const toks = Object.keys(reg.tokens);
    if (!toks.length) return;
    const a = await fcmAccess(env);
    const data = { type, title: String(title || ""), body: String(body || ""), ts: String(nowSec()) };
    if (card) for (const [k, v] of Object.entries(card)) if (v) data["c_" + k] = String(v); // старые версии приложения их просто не читают
    let dead = false;
    const liftType = type === "off" || type === "on" || type === "soon";
    for (const token of toks) {
      // «Лифт» получает только свет пропал / дали / скоро отключат, остальные — всё, кроме «скоро»
      if (reg.tokens[token].lift ? !liftType : type === "soon") continue;
      const r = await fetch(`https://fcm.googleapis.com/v1/projects/${a.pid}/messages:send`, { method: "POST",
        headers: { Authorization: "Bearer " + a.t, "Content-Type": "application/json" },
        body: JSON.stringify({ message: { token, data, android: { priority: "HIGH", ttl: type === "schedule" ? "21600s" : "1800s" } } }) });
      if (r.ok) continue;
      const t = await r.text();
      if (r.status === 404 || /UNREGISTERED|registration token is not a valid/i.test(t)) { delete reg.tokens[token]; dead = true; }
      else console.log(`FCM ${r.status}: ${t.slice(0, 300)}`);
    }
    if (dead) await env.STATE.put("fcm", JSON.stringify(reg));
  } catch (e) { console.log("push: " + e.message); }
}
// проверка: настоящий пуш только на телефоны «Лифт» (по ключу платы), ответ — что сказал Firebase
async function pushTest(request, env) {
  if (request.headers.get("X-Key") !== await bmsKey(env)) return new Response("forbidden", { status: 403 });
  const type = new URL(request.url).searchParams.get("type") || "soon";
  const reg = (await env.STATE.get("fcm", "json")) || { tokens: {} };
  const out = { all: Object.keys(reg.tokens).length, lift: [] };
  const a = await fcmAccess(env);
  for (const [token, t] of Object.entries(reg.tokens)) {
    if (!t.lift) continue;
    const r = await fetch(`https://fcm.googleapis.com/v1/projects/${a.pid}/messages:send`, { method: "POST",
      headers: { Authorization: "Bearer " + a.t, "Content-Type": "application/json" },
      body: JSON.stringify({ message: { token, data: { type, title: "", body: "", ts: String(nowSec()) }, android: { priority: "HIGH", ttl: "600s" } } }) });
    out.lift.push({ name: t.name, at: t.at, status: r.status, resp: (await r.text()).slice(0, 200) });
  }
  return new Response(JSON.stringify(out, null, 1), { headers: { "Content-Type": "application/json" } });
}
// пуш о связи (плата у батареи / SmartESS): телефон рисует карточку «Связь», часы — свой круг
// lvl: bad — плохо, warn — пропало, но свет и заряд всё равно видны, ok — вернулось
// плата на связи = присылает данные; батарея = плата при этом видит BMS по Bluetooth (это разные вещи)
function linkOf(bm) {
  const boardOk = !!bm && bm.age < BMS_STALE_MIN * 60;
  return { boardOk, bmsOk: !!bm && bm.fresh, soc: bm && bm.fresh ? bm.soc : null };
}
async function linkPush(env, what, back, sec, o = {}) {
  const st = (await getState(env)) || {};
  const soc = o.soc != null ? Math.round(o.soc) + "%" : "н/д";
  const board = what === "board" ? !back ? "нет" : "есть" : o.boardOk ? "есть" : "нет";
  const cloud = what === "cloud" ? !back ? "нет" : "есть" : o.cloudOk ? "есть" : "нет";
  const name = what === "board" ? "Плата у батареи" : "SmartESS";
  const title = back ? `✅ ${what === "board" ? "Плата" : "SmartESS"} снова на связи` : what === "board" ? "⚠️ Плата у батареи не на связи" : "⚠️ Нет данных от инвертора (SmartESS)";
  const note = !back ? (o.lastAt ? "последние данные в " + kyivTime(o.lastAt * 1000) : "")
    : what === "board" ? `батарея ${soc}` + (st.grid_on === undefined ? "" : st.grid_on ? " · свет есть" : " · света нет")
    : !o.boardOk ? "плата пока молчит" : o.bmsOk ? "всё работает" : "плата на связи, батарея (BMS) не отвечает";
  const lvl = back ? "ok" : what === "cloud" && o.boardOk ? "warn" : "bad";
  const boardTxt = !o.boardOk ? "плата тоже молчит" : o.bmsOk ? "плата на связи" : "плата на связи, батарея не отвечает";
  const wnote = !back ? (what === "cloud" ? boardTxt : note.replace("последние данные", "данные были"))
    : what === "board" ? "не было · батарея " + soc : "не было";
  await pushSend(env, "link", title, `${back ? "не было" : "нет данных"} ${hClock(sec)} · ${note}` + (o.why ? "\n" + o.why.join("\n") : ""),
    { what, lvl, dur: hClock(sec), unit: back ? "не было" : "нет данных", note: what === "cloud" && !back ? (o.boardOk && o.bmsOk ? "свет и заряд — по плате, она на связи" : boardTxt) : note,
      cl: cloud, bd: board, bt: what === "board" && !back ? "н/д" : soc, head: title.replace(/^[✅⚠️\s]+/u, ""), wn: wnote, name });
}
// телефон сообщает свой токен (при установке и когда Firebase его меняет). Данные в пушах те же, что открыто отдаёт /widget
async function pushRegister(request, env) {
  let b; try { b = await request.json(); } catch (e) { return new Response("bad json", { status: 400 }); }
  const ok = t => typeof t === "string" && /^[A-Za-z0-9_:\-]{100,400}$/.test(t);
  if (!ok(b.token)) return new Response("bad token", { status: 400 });
  const reg = (await env.STATE.get("fcm", "json")) || { tokens: {} };
  if (ok(b.old)) delete reg.tokens[b.old];
  reg.tokens[b.token] = { at: nowSec(), name: String(b.name || "").slice(0, 40) };
  if (b.lift === true) reg.tokens[b.token].lift = 1; // приложение «Светлячок · Лифт» (телефон ребёнка)
  const keys = Object.keys(reg.tokens).sort((x, y) => reg.tokens[y].at - reg.tokens[x].at);
  for (const k of keys.slice(10)) delete reg.tokens[k]; // не больше 10 телефонов: на бесплатном Cloudflare 50 запросов на запуск
  await env.STATE.put("fcm", JSON.stringify(reg));
  return new Response(JSON.stringify({ ok: true, devices: Object.keys(reg.tokens).length }), { headers: { "Content-Type": "application/json" } });
}
// kind — тип оповещения (soc, full, dtek, link, health): каждый может выключить его у себя в мини-приложении.
// Без kind (свет, аварии BMS) — приходит всем всегда.
const appBtn = env => env.WORKER_URL ? [{ text: "📱 Открыть", web_app: { url: env.WORKER_URL + "/app" } }] : [];
const openKb = env => env.WORKER_URL ? { inline_keyboard: [appBtn(env)] } : undefined;
async function tgSendAll(env, text, mode, kb, kind) {
  if (env.__q) { env.__q.push([text, mode, kb, kind]); return 1; }
  const prefs = (await env.STATE.get("notif", "json")) || {};
  let ok = 0, sent = 0;
  for (const id of chatIds(env)) {
    const p = prefs[id] || {};
    if (kind && p[kind] === false) continue;
    const quiet = mode === SILENT || (mode === NIGHT_SILENT && isNight() && p.night !== false);
    sent++;
    const r = await tg(env, "sendMessage", { chat_id: id, text, parse_mode: "HTML", reply_markup: kb || openKb(env), disable_notification: quiet });
    if (r.ok) ok++; else console.log(`Telegram не принял сообщение для ${id}: ${await r.text()}`);
  }
  if (sent && !ok) throw new Error("Telegram не принял сообщение — проверьте TG_TOKEN и TG_CHAT_ID");
}
// ---------- новая версия приложения-виджета: GitHub собрал APK → ссылка в бот всем ----------
// Смотрим, куда ведёт «последний релиз» (обычная страница, без лимитов API); пишем в KV только когда версия сменилась
const APK_URL = "https://github.com/nikolaysha-lab/LightAlarmHomeAss_bot/releases/latest/download/svet-doma.apk";
async function appRelease(env) {
  const r = await fetch("https://github.com/nikolaysha-lab/LightAlarmHomeAss_bot/releases/latest", { redirect: "manual", headers: { "user-agent": "power-watch" } });
  const m = (r.headers.get("location") || "").match(/\/tag\/(widget-v(\d+))$/);
  if (!m) return;
  const last = await env.STATE.get("apk_tag");
  if (last === m[1]) return;
  await env.STATE.put("apk_tag", m[1]);
  if (!last) return; // первый запуск — просто запоминаем текущую версию
  await tgSendAll(env, `📲 <b>Виджет «Свет дома» обновился</b> — версия 1.${m[2]}\nОткрой ссылку на телефоне и поставь поверх старой — виджеты и настройки останутся.`,
    SILENT, { inline_keyboard: [[{ text: "⬇️ Скачать APK", url: APK_URL }]] });
}
// режим «Лифт» (телефон ребёнка): за 10 минут до отключения по графику — «не садись в лифт».
// Пуш уходит всем телефонам, но показывают его только телефоны в режиме «Лифт»
async function liftSoon(env) {
  const d = await env.STATE.get("dtek", "json");
  if (!d || d.emergency) return;
  const today = kyivDay(), p = kyivTime().split(":"), nm = Number(p[0]) * 60 + Number(p[1]);
  const slot = (d.days[today] || []).find(([a]) => a - nm >= 9 && a - nm <= 10);
  if (!slot) return;
  const key = today + "-" + slot[0];
  if ((await env.STATE.get("lift_soon")) === key) return;
  const st = await getState(env);
  if (st && st.grid_on === false) return; // света и так нет
  await env.STATE.put("lift_soon", key);
  await pushSend(env, "soon", "⚠️ Через 10 мин отключат свет", `в ${hm(slot[0])} по графику — лифтом не пользуйся`);
}
// новая сборка для часов (релизы watch-vN не «последние») — по ленте релизов, ссылка в бот
async function watchRelease(env) {
  const r = await fetch("https://github.com/nikolaysha-lab/LightAlarmHomeAss_bot/releases.atom", { headers: { "user-agent": "power-watch" } });
  if (!r.ok) return;
  const n = Math.max(0, ...[...(await r.text()).matchAll(/\/tag\/watch-v(\d+)/g)].map(x => Number(x[1])));
  if (!n) return;
  const last = Number(await env.STATE.get("watch_tag") || 0);
  if (n <= last) return;
  await env.STATE.put("watch_tag", String(n));
  if (!last) return; // первый запуск — просто запоминаем
  const url = `https://github.com/nikolaysha-lab/LightAlarmHomeAss_bot/releases/download/watch-v${n}/svet-watch.apk`;
  await tgSendAll(env, `⌚ <b>«Светлячок» для часов обновился</b> — версия w1.${n}\nСкачай на телефоне и поставь на часы через WearLoad.`,
    SILENT, { inline_keyboard: [[{ text: "⬇️ Скачать для часов", url }]] });
}
async function webhookSecret(env) { return (await sha1("pw-" + env.TG_TOKEN)).slice(0, 32); }
async function ensureWebhook(env) {
  if (!env.WORKER_URL) return;
  const want = env.WORKER_URL + "/tg";
  const ver = want + "|v4";
  if ((await env.STATE.get("webhook")) === ver) return;
  const r = await tg(env, "setWebhook", { url: want, secret_token: await webhookSecret(env), allowed_updates: ["message", "callback_query"] });
  // кнопка «📱 Открыть» слева от поля ввода — открывает мини-приложение
  await tg(env, "setChatMenuButton", { menu_button: { type: "web_app", text: "📱 Открыть", web_app: { url: env.WORKER_URL + "/app" } } });
  if (r.ok) {
    await env.STATE.put("webhook", ver);
    for (const id of chatIds(env)) await tg(env, "sendMessage", { chat_id: id, text: "Кнопки вернулись 👇", reply_markup: BOT_KB, disable_notification: true });
  } else console.log("setWebhook: " + await r.text());
}

// ---------- единая смена состояния света (от платы или из облака) ----------
async function getState(env) { return env.STATE.get("state", "json"); }
async function setGrid(env, gridOn, volts, source, bmsData) {
  const now = nowSec();
  const state = (await getState(env)) || {};
  if (state.grid_on === undefined) {
    await env.STATE.put("state", JSON.stringify({ grid_on: gridOn, since: now, src: source }));
    return;
  }
  if (state.grid_on === gridOn) return;
  const dur = fmtDuration(now - (state.since || now));
  const b = bmsData || await getBms(env);
  const next = { ...state, grid_on: gridOn, since: now, src: source };
  let last = null;
  if (!gridOn) { // свет пропал: запоминаем, с чего начали
    next.out = { at: now, soc: b && b.fresh ? b.soc : null, wh: b && b.st ? b.st.tot_out : null };
  } else {       // свет появился: итог отключения + время без света за сегодня
    const o = state.out || {};
    const start = state.since || now;
    last = { start, end: now, soc0: o.soc ?? null, soc1: b && b.fresh ? b.soc : null,
             wh: o.wh != null && b && b.st ? Math.max(0, b.st.tot_out - o.wh) : null };
    next.last = last; delete next.out;
    const today = kyivDay();
    next.off_sec = (state.off_day === today ? state.off_sec || 0 : 0) + (now - start);
    next.off_day = today;
  }
  // сначала состояние — кнопка «Что сейчас» сразу увидит новое событие. Если KV не принял запись,
  // не шлём ничего: без сохранённого состояния сообщение повторялось бы при каждой проверке
  try { await env.STATE.put("state", JSON.stringify(next)); }
  catch (e) { console.log("state: " + e.message); return; }
  let pl = null; try { pl = await progLine(env, b, gridOn); } catch (e) { console.log("prog: " + e.message); }
  const text = gridMsg(gridOn, kyivTime(), dur, b, volts, last, pl);
  await tgSendAll(env, text, undefined, gridKb(gridOn, now, env), "light");
  await pushSend(env, gridOn ? "on" : "off", (gridOn ? "🟢 Свет дали · " : "🔴 Свет пропал · ") + kyivTime(), plainLines(text).slice(1).join("\n"),
    pushCard(b, (gridOn ? "не было " : "свет был ") + hClock(now - (state.since || now)), pl));
}
// 📅 строка прогноза: когда по графику вернут свет и сколько останется / следующее отключение
async function progLine(env, b, gridOn) {
  const d = await env.STATE.get("dtek", "json");
  if (!d) return null;
  const now = nowSec(), today = kyivDay(), p = kyivTime().split(":"), nm = Number(p[0]) * 60 + Number(p[1]);
  const r = d.days[today] || [];
  if (gridOn === false) {
    const ad = await env.STATE.get("addr", "json"), st = await getState(env);
    if (ad && ad.res && ad.res.off && st && ad.at >= (st.since || 0)) return addrLine(ad.res);
    if (d.emergency) { const u = attUntil(d.att); return row("⚠️", "", "ДТЭК: экстренные отключения" + (u ? ` до ${u}` : "") + " — график сейчас может не действовать"); }
    const cur = r.find(([a, e]) => a <= nm && nm < e);
    if (!cur) return row("📅", "", "отключение вне графика ДТЭК");
    let tail = "";
    if (b && b.fresh && b.capacity_ah && b.voltage) {
      const W = b.avgW > 30 ? b.avgW : Math.abs(b.current || 0) * b.voltage;
      if (W > 30) { const end = b.soc - W * (cur[1] - nm) / 60 / (b.capacity_ah * b.voltage) * 100; tail = end >= RESERVE_SOC ? ` · прогноз остатка батареи ~${Math.round(end)}%` : " · батареи может не хватить"; }
    }
    return row("📅", "", `по графику включение в ${hm(cur[1])}${tail}`);
  }
  let nx = r.find(([a]) => a > nm), tom = "";
  if (!nx) { const t = Object.keys(d.days).filter(x => x > today).sort()[0]; if (t && d.days[t].length) { nx = d.days[t][0]; tom = " завтра"; } }
  return nx ? row("📅", "", `следующее по графику${tom} ${hm(nx[0])} – ${hm(nx[1])}`) : null;
}
function gridMsg(gridOn, time, dur, b, volts, last, pl) {
  const fresh = b && b.fresh;
  const R = [row("⏳", "", (gridOn ? "не было " : "был ") + dur)];
  if (gridOn && volts) R.push(row("⚡", "Сеть", `${Math.round(volts)} В`));
  if (fresh) { const fl = battFlowRow(b); if (fl) R.push(fl); }
  if (last && last.soc0 != null && last.soc1 != null) R.push(row("🔋", "", `${Math.round(last.soc0)}% → ${Math.round(last.soc1)}%` + (last.wh != null ? ` · потрачено ${kwh(last.wh)}` : "")));
  if (pl) R.push(pl);
  return msg([lightHead(gridOn, time, true), fresh ? battHead(b) : null, fresh ? timeCell(b) : null], quote(R));
}
async function espIsPrimary(env, b) { // b можно передать, чтобы не читать KV повторно
  if (b === undefined) b = await getBms(env);
  return !!(b && b.online !== false && b.grid != null && b.age < ESP_PRIMARY_MIN * 60);
}

// ---------- проверка раз в минуту ----------
async function check(env) {
  const now = nowSec();
  const link = (await env.STATE.get("link", "json")) || { ts: null, seen: now, saved: 0, lost: false };
  let points;
  try {
    points = await readInverter(env);
  } catch (e) {
    console.log("Ошибка облака: " + e.message);
    points = null;
  }

  // --- связь: данные от инвертора должны обновляться каждые ~5 минут ---
  const ts = points ? val(points, "Timestamp") : null;
  let linkChanged = false;
  if (ts && ts !== link.ts && (link.lost || now - (link.saved || 0) >= LINK_SAVE_SEC)) {
    if (link.lost) {
      await tgSendAll(env, msg([`✅ <b>SmartESS снова на связи</b> · ${kyivTime()}`], quote([row("⏳", "", `не было данных ${fmtDuration(now - link.seen)}`)])), SILENT, undefined, "link");
      { const bm = await getBms(env); await linkPush(env, "cloud", true, now - link.seen, linkOf(bm)); }
    }
    link.ts = ts; link.seen = now; link.saved = now; link.lost = false; linkChanged = true;
  } else if (!link.lost && (!ts || ts === link.ts) && now - link.seen > STALE_MIN * 60) {
    const viaBoard = await espIsPrimary(env);
    await tgSendAll(env, msg([`⚠️ <b>Нет данных от инвертора (SmartESS)</b> · ${fmtDuration(now - link.seen)}`],
      quote(viaBoard ? ["💡  Свет определяется по плате · ~30 сек"]
                     : ["📟  Плата тоже молчит — скорее всего, дома нет интернета", "Пока связи нет, о свете бот сообщить не сможет"])), viaBoard ? NIGHT_SILENT : undefined, undefined, viaBoard ? "link" : undefined);
    { const bm = await getBms(env); await linkPush(env, "cloud", false, now - link.seen, { lastAt: link.seen, ...linkOf(bm) }); }
    link.lost = true; linkChanged = true;
  }
  if (linkChanged) try { await env.STATE.put("link", JSON.stringify(link)); }
  catch (e) { // KV не принял запись: сообщения о связи не шлём (иначе повторялись бы каждую минуту), свет проверяем дальше
    console.log("link: " + e.message); if (env.__q) env.__q.length = 0;
    if (points) link.lost = false;
  }
  if (!points || link.lost) return;

  // --- свет ---
  const volts = findGridVoltage(points);
  if (volts === null) { console.log("Не нашёл напряжение сети"); return; }
  const gridOn = volts >= MIN_VOLTAGE;
  if (await espIsPrimary(env)) {
    // плата быстрее; облако только сверяем
    const st = (await getState(env)) || {};
    if (st.grid_on !== undefined && st.grid_on !== gridOn) console.log(`Облако и плата расходятся: облако=${gridOn}, бот=${st.grid_on}`);
  } else {
    await setGrid(env, gridOn, volts, "cloud");
  }
  console.log(`Grid voltage=${volts} V -> ${gridOn ? "есть" : "нет"} (данные от ${ts})`);
}

// ---------- ответы на кнопки ----------
function modeText(points) {
  const m = String(val(points, "Model") || val(points, "Working mode") || "").toLowerCase();
  if (m.includes("line") || m.includes("grid") || m.includes("bypass")) return "от сети";
  if (m.includes("battery")) return "от батареи";
  if (m.includes("standby")) return "ожидание";
  if (m.includes("fault")) return "⚠️ ошибка";
  return m ? m : null;
}
function hhmm(ts) { const m = String(ts || "").match(/(\d{1,2}:\d{2})(:\d{2})?\s*$/); return m ? m[1] : "?"; }
const nowHMS = () => new Intl.DateTimeFormat("ru-RU", { timeZone: "Europe/Kyiv", hour: "2-digit", minute: "2-digit", second: "2-digit" }).format(new Date());
// 🔄 под сообщением «Свет пропал/появился»: заголовок события не трогаем, обновляем только «что сейчас»
const gridKb = (on, at, env) => ({ inline_keyboard: [[{ text: "🔄 Что сейчас", callback_data: `g:${on ? 1 : 0}:${Math.round(at)}` }, ...(env ? appBtn(env) : [])]] });
async function gridLive(env, on, at) {
  const now = nowSec(), st = (await getState(env)) || {};
  const b = await getBms(env);
  const fresh = b && b.fresh;
  if (fresh) await enrich(env, b, st);
  const same = st.grid_on === on && Math.abs((st.since || 0) - at) < 5;
  const R = [same ? row("⏳", "", `${on ? "свет есть" : "без света"} уже ${fmtDuration(now - at)}`)
                  : row(st.grid_on ? "🟢" : "🔴", "", `${st.grid_on ? "свет вернулся" : "свет снова пропал"} в ${kyivTime((st.since || now) * 1000)}`)];
  if (fresh) { const fl = battFlowRow(b); if (fl) R.push(fl); }
  return msg([lightHead(on, kyivTime(at * 1000), true), fresh ? battHead(b) : null, fresh ? timeCell(b) : null], quote(R)) + `\n\n<i>🔄 обновлено ${nowHMS()}</i>`;
}
// ---------- график отключений ДТЭК ----------
// В файле: fact.data = { <полночь по Киеву, unix>: { "GPV2.1": { "1": "yes" | "no" | "first" | "second", ... "24": ... } } }
// "1" — час 00:00–01:00; first — нет света первые 30 мин, second — последние 30 мин.
function dtekSlots(hours) { // → 48 получасов: 1 = нет света по графику
  const s = [];
  for (let h = 1; h <= 24; h++) {
    const v = String((hours || {})[h] ?? (hours || {})[String(h)] ?? "yes").toLowerCase();
    s.push(v === "no" || v === "first" ? 1 : 0, v === "no" || v === "second" ? 1 : 0);
  }
  return s;
}
function dtekRanges(slots) { // [[минута начала, минута конца], ...]
  const r = [];
  slots.forEach((v, i) => { if (!v) return; const last = r[r.length - 1]; if (last && last[1] === i * 30) last[1] += 30; else r.push([i * 30, i * 30 + 30]); });
  return r;
}
const hm = m => `${String(Math.floor(m / 60)).padStart(2, "0")}:${String(m % 60).padStart(2, "0")}`;
const hrs = m => `${f1(m / 60)} ч`;
async function dtekFetch(group = DTEK_GROUP) {
  const r = await fetch(DTEK_URL, { headers: { "User-Agent": "power-watch" }, cf: { cacheTtl: 120 } });
  if (!r.ok) throw new Error("ДТЭК " + r.status);
  const j = await r.json(), data = (j.fact && j.fact.data) || {}, days = {}, all = new Set();
  for (const [ts, groups] of Object.entries(data)) {
    Object.keys(groups || {}).forEach(k => all.add(k.replace(/^GPV/, ""))); // список групп берём из самого графика — сколько их, столько и покажем
    const g = groups && (groups["GPV" + group] || groups[group]);
    if (g) days[kyivDay(Number(ts) * 1000 + 3 * 3600e3)] = dtekRanges(dtekSlots(g)); // +3 ч — на случай перехода времени
  }
  const groups = [...all].sort((a, b) => a.localeCompare(b, "en", { numeric: true }));
  const att = j.attention && typeof j.attention === "object" ? j.attention.text : j.attention;
  return { days, groups, upd: (j.fact && j.fact.update) || j.lastUpdated || null, att: att ? String(att).trim() : null };
}
function dayTitle(day) { return new Intl.DateTimeFormat("ru-RU", { timeZone: "Europe/Kyiv", weekday: "long", day: "numeric", month: "long" }).format(new Date(day + "T12:00:00Z")); }
function dtekDayText(day, ranges) {
  const off = ranges.reduce((a, x) => a + x[1] - x[0], 0);
  const t = dayTitle(day);
  const head = `<b>${t[0].toUpperCase() + t.slice(1)}</b> · ` + (off ? `без света ${hrs(off)}` : "свет весь день");
  return [head, ranges.length ? quote(ranges.map(([a, b]) => `🔴  ${hm(a)} – ${hm(b)} · ${hrs(b - a)}`)) : null].filter(Boolean).join("\n");
}
async function dtekCheck(env) {
  const prev = (await env.STATE.get("dtek", "json")) || { days: {} };
  const G = prev.group || DTEK_GROUP;
  const f = await dtekFetch(G), { days, groups, upd } = f;
  // окно ДТЭК то пропадает, то появляется: пропавшее окно — «нет новостей», держим прошлый текст до 6 часов
  const attGone = f.att ? 0 : prev.attGone || nowSec(); // с какого момента окна нет
  const att = f.att || (nowSec() - attGone > 6 * 3600 ? null : prev.att || null);
  const today = kyivDay();
  const changed = [], added = [];
  for (const [day, r] of Object.entries(days)) {
    if (day < today) continue;
    const old = prev.days[day];
    if (!old) added.push(day); else if (JSON.stringify(old) !== JSON.stringify(r)) changed.push(day);
  }
  const yday = kyivDay((nowSec() - 86400) * 1000);
  const keep = Object.fromEntries(Object.entries({ ...prev.days, ...days }).filter(([d]) => d >= yday)); // вчера — для приложения
  const lost = groups.length > 0 && !groups.includes(G); // ДТЭК перекроил группы, нашей больше нет
  const same = JSON.stringify(keep) === JSON.stringify(prev.days) && JSON.stringify(groups) === JSON.stringify(prev.groups || []) && !!lost === !!prev.lost && att === prev.att && !!attGone === !!prev.attGone;
  if (same) return;
  // экстренные/аварийные отключения: ДТЭК пишет об этом в окне на сайте, а таблица графика может остаться прежней
  const emergency = !!att && /екстрен|аварійн|графік[иі]?\s+(погодинних\s+відключень\s+)?не\s+ді|ГАВ/i.test(att);
  await env.STATE.put("dtek", JSON.stringify({ group: G, groups, lost, days: keep, upd, att, attGone, emergency, at: nowSec() }));
  // уведомляем только об экстренных отключениях: начались (или ДТЭК изменил текст) и закончились.
  // Обычные сообщения ДТЭК («технічні роботи» и т.п.) только запоминаем — они то пропадают, то появляются снова.
  if (prev.at && "att" in prev) {
    if (emergency && (!prev.emergency || att !== prev.att)) {
      const until = attUntil(att);
      const t = msg(["⚠️ <b>ДТЭК: экстренные отключения</b>" + (until ? ` · до ${until}` : "")], quote([esc(att)]), "<i>Пока так — график ДТЭК может не действовать</i>");
      await tgSendAll(env, t, undefined, undefined, "dtek");
      let card = null; // заряд и «хватит до» — для экрана на часах
      try { const b = await getBms(env), st = await getState(env); if (b && b.soc != null) { await enrich(env, b, st || {}); card = pushCard({ ...b, fresh: true }, "", null); } } catch (e) {}
      await pushSend(env, "schedule", "⚠️ ДТЭК: экстренные отключения" + (until ? ` · до ${until}` : ""), att, card);
    } else if (!emergency && prev.emergency) {
      const t = msg(["✅ <b>ДТЭК: экстренные отключения отменены</b>"], "Снова действует обычный график");
      await tgSendAll(env, t, NIGHT_SILENT, undefined, "dtek");
      await pushSend(env, "schedule", "✅ ДТЭК: экстренные отключения отменены", "Снова действует обычный график");
    }
  }
  if (lost && !prev.lost && prev.at) await tgSendAll(env, msg([`⚠️ <b>Группы ${G} больше нет в графике ДТЭК</b>`], quote(["Похоже, ДТЭК поменял группы", "Выбери свою новую группу: кнопка «📅 График ДТЭК»"])));
  if (!prev.at) return; // первый запуск — без сообщений
  for (const day of [...changed, ...added].sort()) {
    const ch = changed.includes(day);
    const head = ch ? `🔄 <b>Изменился график ДТЭК</b> · группа ${G}` : `📅 <b>Новый график ДТЭК</b> · группа ${G}`;
    const was = ch ? `<i>было: ${prev.days[day].length ? prev.days[day].map(([a, b]) => `${hm(a)}–${hm(b)}`).join(", ") : "свет весь день"}</i>` : null;
    const text = msg([head], dtekDayText(day, keep[day]), was);
    const tomorrow = day === kyivDay((nowSec() + 86400) * 1000);
    const when = day === today ? "на сегодня" : tomorrow ? "на завтра" : "на " + dayTitle(day);
    await pushSend(env, "schedule", ch ? `📅 График ${when} изменился` : `📅 Появился график ${when}`,
      plainLines(msg([], dtekDayText(day, keep[day]), was)).join("\n"));
    // картинкой — сразу, не откладывая (сообщения о графике повторяться не могут: состояние уже записано выше)
    const png = await screenshot(env, dtekCardHtml(day, keep[day], ch ? prev.days[day] : null, G, ch ? "🔄 Изменился график ДТЭК" : "📅 Новый график ДТЭК"));
    const base = env.__q ? Object.getPrototypeOf(env) : env;
    if (png && await tgPhotoAll(base, png, text.length <= 1000 ? text : msg([head], was), NIGHT_SILENT, "dtek")) continue;
    await tgSendAll(env, text, NIGHT_SILENT, undefined, "dtek");
  }
}
// «до 18:00», «до 01:30 22.12», «орієнтовно до 21 години» → время, до которого ДТЭК обещает свет
function attUntil(t) {
  if (!t) return null;
  const m = String(t).match(/до\s+(\d{1,2})[:.](\d{2})(?!\.\d)(?:\s+(\d{1,2}\.\d{1,2}(?:\.\d{2,4})?))?/i)
    || String(t).match(/до\s+(\d{1,2})\s*(?:год|годин)/i);
  if (!m) return null;
  return `${m[1].padStart(2, "0")}:${m[2] && /^\d{2}$/.test(m[2]) ? m[2] : "00"}` + (m[3] ? " " + m[3] : "");
}
// ---------- авария по адресу дома: та же проверка, что форма на сайте ДТЭК ----------
// Сайт защищён от ботов, поэтому открываем его браузером Cloudflare и уже изнутри страницы
// делаем запрос формы «Перевірити адресу». Браузер — по минутам, поэтому только пока света нет.
const DTEK_SITE = "https://www.dtek-oem.com.ua/ua/shutdowns";
const DTEK_ADDR = { city: "м. Одеса", street: "вул. Бувалкіна Владислава", house: "61Б" };
const ADDR_EVERY = 15 * 60; // пока света нет — раз в 15 мин
// то же, что делает форма на сайте: запрос по улице, в ответе — все дома улицы
const ADDR_IN_PAGE = `async (a) => {
  const tok = (document.querySelector('meta[name="csrf-token"]') || {}).content || "";
  const upd = (window.DisconSchedule && DisconSchedule.fact && DisconSchedule.fact.update) || "";
  const b = new URLSearchParams(); b.append("method", "getHomeNum");
  b.append("data[0][name]", "city"); b.append("data[0][value]", a.city);
  b.append("data[1][name]", "street"); b.append("data[1][value]", a.street);
  b.append("data[2][name]", "updateFact"); b.append("data[2][value]", upd);
  const r = await fetch("/ua/ajax", { method: "POST", credentials: "same-origin", body: b, headers: { "X-CSRF-Token": tok, "X-Requested-With": "XMLHttpRequest", "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8" } });
  return { s: r.status, tok: !!tok, t: (await r.text()).slice(0, 30000) };
}`;
// основной способ: свой скрипт в браузере (Puppeteer) — страница не может его запретить
async function addrViaScript(env, a) {
  const code = `async ({ page }) => {
    await page.setBypassCSP(true);
    await page.setRequestInterception(true);
    page.on("request", r => ["image", "font", "media", "stylesheet"].includes(r.resourceType()) ? r.abort() : r.continue());
    await page.goto(${JSON.stringify(DTEK_SITE)}, { waitUntil: "domcontentloaded", timeout: 40000 });
    try { return await page.evaluate(${ADDR_IN_PAGE}, ${JSON.stringify(a)}); }
    catch (e) { return { e: String(e && e.message || e), title: await page.title().catch(() => "") }; }
  }`;
  const r = await env.BROWSER.script(code, { library: "puppeteer", timeout: 60000, keepAlive: 10000 });
  const sid = r.headers.get("cf-browser-session-id");
  try {
    const t = await r.text();
    if (!r.ok) return { fail: `браузер ${r.status}`, raw: t.slice(0, 300) };
    let j; try { j = JSON.parse(t); } catch (e) { return { fail: "ответ браузера не JSON", raw: t.slice(0, 300) }; }
    return j.result || { fail: "пустой ответ браузера", raw: t.slice(0, 300) };
  } finally { if (sid) try { await env.BROWSER.closeSession(sid); } catch (e) {} } // браузер оплачивается, пока открыт
}
// → { ok, off: true/false, reason, start, end } или { ok:false, err, raw }
async function dtekAddr(env, a = DTEK_ADDR) {
  if (!env.BROWSER || !env.BROWSER.script) return { ok: false, err: "нет браузера Cloudflare (привязка BROWSER)" };
  let o;
  try { o = await addrViaScript(env, a); } catch (e) { return { ok: false, err: "браузер: " + e.message }; }
  if (o.fail) return { ok: false, err: o.fail, raw: o.raw };
  if (o.e) return { ok: false, err: "страница: " + o.e, raw: o.title };
  let j; try { j = JSON.parse(o.t); } catch (e) { return { ok: false, err: `сайт ответил ${o.s}, не JSON (токен ${o.tok ? "есть" : "нет"})`, raw: String(o.t).slice(0, 300) }; }
  const data = j.data || {}, norm = x => String(x).toUpperCase().replace(/A/g, "А").replace(/\s+/g, "");
  const key = Object.keys(data).find(k => norm(k) === norm(a.house));
  if (!key) return { ok: false, err: `дом ${a.house} не найден в ответе (${Object.keys(data).length} домов)`, raw: Object.keys(data).slice(0, 30).join(", ") };
  const h = data[key] || {};
  const reason = String(h.sub_type || "").trim(), start = String(h.start_date || "").trim(), end = String(h.end_date || "").trim();
  return { ok: true, off: !!(reason || start || end), reason, start, end, type: h.type ?? null, house: key, rec: h,
    top: Object.keys(j).filter(k => k !== "data").join(", ") };
}
function addrLine(x) { // строка для сообщений: причина и когда обещают свет
  if (!x || !x.ok || !x.off) return null;
  return row("🛠", "", `ДТЭК: ${esc(x.reason || "отключение")}` + (x.end ? ` · обещают до ${esc(x.end)}` : ""));
}
// пока света нет: проверяем адрес; если ДТЭК подтвердил отключение или сменил время — сообщаем.
// Лимиты бесплатного Cloudflare: браузер 10 мин в сутки (UTC) на всё — нам до 6 мин, остальное картинкам графика;
// и не чаще 1 запуска браузера в 10 сек. Поэтому: в первый час отключения — раз в 15 мин, дальше — раз в 30.
const ADDR_BUDGET = 360; // секунд браузера в сутки на проверку адреса
async function addrCheck(env) {
  const st = (await getState(env)) || {};
  if (st.grid_on !== false) return; // свет есть — сайт ДТЭК не трогаем (старая запись не мешает: она раньше начала отключения)
  const prev = (await env.STATE.get("addr", "json")) || {};
  const now = nowSec(), outStart = st.since || 0, day = new Date(now * 1000).toISOString().slice(0, 10); // сутки лимита — по UTC
  const used = prev.day === day ? prev.used || 0 : 0;
  if (used >= ADDR_BUDGET || (prev.day === day && prev.capped)) return;
  const every = now - outStart < 3600 ? 15 * 60 : 30 * 60;
  if (prev.at && prev.at >= outStart && now - prev.at < every) return;
  const t0 = Date.now(), res = await dtekAddr(env), spent = Math.round((Date.now() - t0) / 1000);
  const busy = !res.ok && /\b429\b/.test(res.err + " " + (res.raw || ""));
  const capped = busy && /time limit|limit exceeded/i.test(res.err + " " + (res.raw || ""));
  const old = prev.at >= outStart ? prev.res : null;
  // браузер занят (картинка графика в ту же минуту) — повторим через минуту, время проверки не записываем
  await env.STATE.put("addr", JSON.stringify({ at: busy && !capped ? prev.at || 0 : now, res: res.ok ? res : (old || null),
    err: res.ok ? null : res.err, day, used: used + spent, capped: capped || undefined }));
  if (!res.ok) { console.log("addr: " + res.err + " · " + (res.raw || "")); return; }
  if (!res.off) return;
  // отключение по графику — «Свет пропал» уже сказал, когда включат; отдельно сообщаем только об авариях,
  // экстренных и ремонтных отключениях (и если такое сменило время)
  const sched = r => /графік|стабілізац/i.test(r && r.reason || "");
  if (sched(res)) return;
  if (old && old.off && !sched(old) && old.reason === res.reason && old.end === res.end) return; // ничего нового
  const again = old && old.off && !sched(old); // уже сообщали о не-плановом — значит, поменялось время
  const head = again ? "🛠 <b>ДТЭК изменил время восстановления</b>" : "🛠 <b>ДТЭК: отключение по нашему адресу</b>";
  const text = msg([head], quote([row("⚠️", "", "Причина: " + esc(res.reason || "не указана")), res.start ? row("🕒", "", "с " + esc(res.start)) : null, res.end ? row("✅", "", "обещают свет до " + esc(res.end)) : null].filter(Boolean)));
  await tgSendAll(env, text, undefined, undefined, "light");
  let card = {};
  try { const b = await getBms(env); if (b && b.soc != null) { await enrich(env, b, st); card = pushCard({ ...b, fresh: true }, "", null); } } catch (e) {}
  const um = String(res.end || "").match(/\d{1,2}:\d{2}/);
  card.until = um ? um[0] : "?";
  await pushSend(env, "off", again ? "🛠 ДТЭК: новое время восстановления" : "🛠 ДТЭК: " + (res.reason || "отключение по адресу"),
    plainLines(text).slice(1).join("\n"), card);
}
// ---------- карточка графика ДТЭК картинкой (встроенный браузер Cloudflare, ~3 сек на снимок) ----------
const slotsOf = r => { const s = new Array(48).fill(0); (r || []).forEach(([a, b]) => { for (let m = a; m < b; m += 30) s[m / 30] = 1; }); return s; };
function dtekCardHtml(day, ranges, old, group, head) {
  const S = slotsOf(ranges), O = old ? slotsOf(old) : null, off = ranges.reduce((a, x) => a + x[1] - x[0], 0);
  const t = dayTitle(day), title = t[0].toUpperCase() + t.slice(1);
  const ch = i => O && O[i] !== S[i];
  const col = i => ch(i) ? "#ffb547" : S[i] ? "#ff5a5f" : "#3ecf7a";
  let cells = "";
  for (let h = 0; h < 24; h++) cells += `<div class=c><i style="background:${col(2 * h)}"></i><i style="background:${col(2 * h + 1)}"></i></div>`;
  const rows = ranges.map(([a, b]) => {
    const changed = O && S.slice(a / 30, b / 30).some((v, k) => ch(a / 30 + k));
    const was = changed ? (old || []).filter(([x, y]) => x < b && y > a).map(([x, y]) => `${hm(x)}–${hm(y)}`).join(", ") : "";
    return `<div class="r${changed ? " ch" : ""}"><b>${hm(a)} – ${hm(b)}</b><em>${hrs(b - a)}</em>${changed ? `<small>${was ? "было " + was : "новое отключение"}</small>` : ""}</div>`;
  }).join("") || `<div class="r ok"><b>Свет весь день</b></div>`;
  const on = []; let st = 0; ranges.forEach(([a, b]) => { if (a > st) on.push([st, a]); st = b; }); if (st < 1440) on.push([st, 1440]);
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
*{box-sizing:border-box;margin:0}body{width:600px;background:#0f2233;color:#e9f1f7;font:16px/1.35 Inter,"Segoe UI",Roboto,Arial,sans-serif;padding:28px}
.h{color:#ffb547;font-weight:700;font-size:17px}.t{font-size:32px;font-weight:800;margin:4px 0 18px}
.top{display:flex;align-items:center;background:#17324a;border-radius:18px;padding:16px 22px;gap:22px}
.top span{display:block;color:#8fa6b8;font-size:13px;font-weight:600}.g{font-size:46px;font-weight:800;margin-right:auto}.n{font-size:30px;font-weight:800;color:#ff5a5f}.n.o{color:#8fa6b8}
.cells{display:grid;grid-template-columns:repeat(24,1fr);gap:4px;margin:20px 0 6px}.c{height:30px;border-radius:5px;display:flex;overflow:hidden}.c i{flex:1}
.tk{display:flex;justify-content:space-between;color:#8fa6b8;font-size:13px;margin-bottom:18px}
.l{font-weight:700;margin:14px 0 8px}.r{display:flex;flex-wrap:wrap;justify-content:space-between;background:#3a2a33;border-radius:14px;padding:14px 20px;margin-bottom:8px}
.r b{font-size:26px}.r em{font-style:normal;font-weight:700;color:#ff5a5f;font-size:18px;align-self:center}.r small{width:100%;color:#ffb547;font-size:14px;margin-top:2px}
.r.ch{background:#4a3a22}.r.ch em{color:#ffb547}.r.ok{background:#1f4a3a}
.ons{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}.on{background:#1f4a3a;border-radius:12px;padding:10px 0;text-align:center;font-weight:700;font-size:17px}
</style></head><body><div class=h>${esc(head)}</div><div class=t>${esc(title)}</div>
<div class=top><div style="flex:1"><span>ГРУППА</span><div class=g>${esc(group)}</div></div><div><span>Без света</span><div class=n>${hrs(off)}</div></div>${old ? `<div><span>было</span><div class="n o">${hrs(old.reduce((a, x) => a + x[1] - x[0], 0))}</div></div>` : ""}</div>
<div class=cells>${cells}</div><div class=tk>${[0, 3, 6, 9, 12, 15, 18, 21, 24].map(x => `<span>${String(x).padStart(2, "0")}</span>`).join("")}</div>
<div class=l>Света не будет</div>${rows}
<div class=l>Свет есть</div><div class=ons>${on.map(([a, b]) => `<div class=on>${hm(a)} – ${hm(b)}</div>`).join("")}</div></body></html>`;
}
async function screenshot(env, html) { // PNG или null, если браузера нет / кончились минуты на сегодня
  if (!env.BROWSER || !env.BROWSER.quickAction) return null;
  try {
    const r = await env.BROWSER.quickAction("screenshot", { html, viewport: { width: 600, height: 400, deviceScaleFactor: 2 }, screenshotOptions: { fullPage: true, type: "png" } });
    if (r instanceof Response) { if (!r.ok) throw new Error("browser " + r.status + " " + (await r.text()).slice(0, 200)); return await r.arrayBuffer(); }
    return r && r.byteLength ? r : null;
  } catch (e) { console.log("screenshot: " + e.message); return null; }
}
async function tgPhotoAll(env, png, caption, mode, kind, onlyChat) { // картинка всем (с учётом настроек), подпись HTML
  const prefs = (await env.STATE.get("notif", "json")) || {};
  let ok = 0, sent = 0;
  for (const id of onlyChat ? [onlyChat] : chatIds(env)) {
    const p = prefs[id] || {};
    if (!onlyChat && kind && p[kind] === false) continue;
    sent++;
    const fd = new FormData();
    fd.append("chat_id", id); fd.append("caption", caption); fd.append("parse_mode", "HTML");
    fd.append("disable_notification", String(mode === SILENT || (mode === NIGHT_SILENT && isNight() && p.night !== false)));
    const kb = openKb(env); if (kb) fd.append("reply_markup", JSON.stringify(kb));
    fd.append("photo", new Blob([png], { type: "image/png" }), "dtek.png");
    const r = await fetch(`https://api.telegram.org/bot${env.TG_TOKEN}/sendPhoto`, { method: "POST", body: fd });
    if (r.ok) ok++; else console.log("sendPhoto: " + await r.text());
  }
  return !sent || ok > 0;
}
// ---------- кнопки в чате бота: «Состояние» и «График ДТЭК» (ответ текстом) ----------
const BTN_STATUS = "💡 Состояние", BTN_DTEK = "📅 График ДТЭК";
const BOT_KB = { keyboard: [[{ text: BTN_STATUS }, { text: BTN_DTEK }]], resize_keyboard: true, is_persistent: true };
async function statusText(env) {
  const now = nowSec(), st = (await getState(env)) || {}, b = await getBms(env), fresh = b && b.fresh;
  if (fresh) await enrich(env, b, st);
  const R = [];
  if (st.since) R.push(row("⏳", "", `${st.grid_on ? "свет есть" : "без света"} уже ${fmtDuration(now - st.since)}`));
  if (fresh) { const fl = battFlowRow(b); if (fl) R.push(fl); }
  const pl = await progLine(env, fresh ? b : null, st.grid_on); if (pl) R.push(pl);
  return msg([lightHead(st.grid_on, st.since ? "с " + kyivTime(st.since * 1000) : ""), fresh ? battHead(b) : `${ICON_BOARD} нет свежих данных от платы`, fresh ? timeCell(b) : null], quote(R));
}
async function dtekBot(env) { // текст графика + кнопки выбора группы
  const d = await env.STATE.get("dtek", "json"), G = (d && d.group) || DTEK_GROUP, today = kyivDay();
  const days = d ? Object.keys(d.days).filter(x => x >= today).sort() : [];
  const text = msg([`📅 <b>График ДТЭК</b> · группа ${esc(G)}`],
    ...(days.length ? days.map(x => dtekDayText(x, d.days[x])) : ["Графика на сегодня пока нет"]),
    d && d.lost ? `⚠️ Группы ${esc(G)} больше нет в графике — выбери свою ниже` : null,
    `<i>Сменить группу — кнопкой ниже${d && d.upd ? ` · ДТЭК обновил ${esc(d.upd)}` : ""}</i>`);
  const gs = (d && d.groups) || [], rows = [];
  for (let i = 0; i < gs.length; i += 4) rows.push(gs.slice(i, i + 4).map(g => ({ text: g === G ? `✅ ${g}` : g, callback_data: "dg:" + g })));
  return { text, kb: rows.length ? { inline_keyboard: rows } : undefined };
}
async function setDtekGroup(env, g) { // группа общая для дома; график перечитываем сразу, без оповещений
  const known = ((await env.STATE.get("dtek", "json")) || {}).groups || [];
  if (!/^\d{1,2}\.\d$/.test(g) || (known.length && !known.includes(g))) return false;
  await env.STATE.put("dtek", JSON.stringify({ group: g, days: {} }));
  try { await dtekCheck(env); } catch (e) { console.log("dtek: " + e.message); }
  return true;
}
async function handleCallback(env, cq) {
  const chat = String(cq.message?.chat?.id || "");
  if (!chatIds(env).includes(chat)) return;
  if (cq.data === "fw:go") {
    const m = await env.STATE.get("fw_meta", "json");
    if (m) await env.STATE.put("fw_req", JSON.stringify({ ver: m.ver, at: nowSec() }));
    const f = await fwText(env);
    await tg(env, "editMessageText", { chat_id: chat, message_id: cq.message.message_id, parse_mode: "HTML", text: f.text, reply_markup: f.kb });
    await tg(env, "answerCallbackQuery", { callback_query_id: cq.id, text: "Плата обновится в течение 1–2 минут" });
    return;
  }
  const dg = String(cq.data || "").match(/^dg:(\d{1,2}\.\d)$/);
  if (dg) {
    const ok = await setDtekGroup(env, dg[1]);
    if (ok) { const t = await dtekBot(env); await tg(env, "editMessageText", { chat_id: chat, message_id: cq.message.message_id, parse_mode: "HTML", text: t.text, reply_markup: t.kb }); }
    await tg(env, "answerCallbackQuery", { callback_query_id: cq.id, text: ok ? `Группа ${dg[1]}` : "Такой группы нет" });
    return;
  }
  const g = String(cq.data || "").match(/^g:([01]):(\d+)$/);
  if (g) {
    const on = g[1] === "1", at = Number(g[2]);
    await tg(env, "editMessageText", { chat_id: chat, message_id: cq.message.message_id, parse_mode: "HTML",
      text: await gridLive(env, on, at), reply_markup: gridKb(on, at, env) });
    await tg(env, "answerCallbackQuery", { callback_query_id: cq.id, text: "Обновлено" });
    return;
  }
  await tg(env, "answerCallbackQuery", { callback_query_id: cq.id }); // старые кнопки
}

async function handleTelegram(request, env) {
  if (request.headers.get("X-Telegram-Bot-Api-Secret-Token") !== await webhookSecret(env)) {
    return new Response("forbidden", { status: 403 });
  }
  const upd = await request.json();
  if (upd.callback_query) { await handleCallback(env, upd.callback_query); return new Response("ok"); }
  const um = upd.message;
  if (!um || !um.chat) return new Response("ok");
  const chat = String(um.chat.id);
  if (!chatIds(env).includes(chat)) return new Response("ok"); // чужим не отвечаем
  const text = (um.text || "").trim();
  let reply, kb = openKb(env);
  const dm = text.match(/^\/start dev_(\S+)$/);
  if (dm && DEV_KEY.test(dm[1])) { // «Привязать телефон» в Светлячке → этот человек; до 10 телефонов
    const devs = (await env.STATE.get("devices", "json")) || {};
    devs[dm[1]] = { uid: chat, at: nowSec() };
    const keys = Object.keys(devs).sort((a, b) => devs[b].at - devs[a].at);
    for (const k of keys.slice(10)) delete devs[k];
    await env.STATE.put("devices", JSON.stringify(devs));
    reply = msg(["✅ <b>Телефон привязан</b>"], "Вернись в «Светлячок» — экраны откроются сами (бывает, через полминуты), с твоими настройками оповещений.");
    kb = BOT_KB;
  }
  else if (text === "/telefony") { // какие телефоны привязаны к «Светлячку» (для проверки)
    const devs = (await env.STATE.get("devices", "json")) || {};
    const mine = Object.entries(devs).filter(([, d]) => String(d.uid) === chat);
    reply = msg(["📱 <b>Телефоны в «Светлячке»</b>"], mine.length
      ? mine.map(([k, d], i) => `${i + 1}. …${esc(k.slice(-4))} · привязан ${kyivTime(d.at * 1000)} ${esc(kyivDay(d.at * 1000).slice(5).split("-").reverse().join("."))}`).join("\n")
      : "Пока ни одного. В «Светлячке» нажми «Привязать через бота».");
    kb = BOT_KB;
  }
  else if (text === BTN_STATUS || text === "/status") { reply = await statusText(env); kb = BOT_KB; }
  else if (text === BTN_DTEK || text === "/dtek" || text === "/start dtek") { const t = await dtekBot(env); reply = t.text; kb = t.kb || BOT_KB; }
  else if (text === "/update") { const f = await fwText(env); reply = f.text; kb = f.kb || kb; }
  else if (text === "/health") reply = await healthText(env);
  else if (text === "/card") { // проверка карточки ДТЭК: присылает картинку только спросившему
    const d = await env.STATE.get("dtek", "json"), day = d && Object.keys(d.days).filter(x => x >= kyivDay()).sort().pop();
    if (!day) reply = "Графика ДТЭК пока нет";
    else {
      const png = await screenshot(env, dtekCardHtml(day, d.days[day], null, d.group || DTEK_GROUP, "📅 График ДТЭК"));
      if (png && await tgPhotoAll(env, png, msg(["📅 <b>График ДТЭК</b> · группа " + esc(d.group || DTEK_GROUP)], dtekDayText(day, d.days[day])), SILENT, null, chat)) return new Response("ok");
      reply = msg(["📅 <b>График ДТЭК</b> · группа " + esc(d.group || DTEK_GROUP)], dtekDayText(day, d.days[day]), "<i>картинка не получилась — показываю текстом</i>");
    }
  }
  else if (text === "/adres") { // проверить отключение по адресу дома на сайте ДТЭК прямо сейчас
    const x = await dtekAddr(env);
    reply = x.ok ? msg(["🏠 <b>ДТЭК по адресу</b> · " + esc(DTEK_ADDR.street + ", " + DTEK_ADDR.house)],
        x.off ? quote([row("⚠️", "", "Причина: " + esc(x.reason || "не указана")), x.start ? row("🕒", "", "с " + esc(x.start)) : null, x.end ? row("✅", "", "обещают до " + esc(x.end)) : null].filter(Boolean))
              : "✅ ДТЭК: отключений по адресу нет",
        // сырая запись ДТЭК по дому — чтобы сверить поля с тем, что видно на сайте
        "<i>ДТЭК ответил (дом " + esc(x.house) + "):</i>\n<code>" + esc(JSON.stringify(x.rec).slice(0, 700)) + "</code>" + (x.top ? "\n<i>прочее в ответе: " + esc(x.top) + "</i>" : ""))
      : msg(["⚠️ <b>Проверка адреса не удалась</b>"], quote([esc(x.err), x.raw ? "<code>" + esc(String(x.raw).slice(0, 300)) + "</code>" : null].filter(Boolean)));
  }
  else if (text === "/bmskey") reply = msg(["🔑 <b>Ключ платы</b> (секрет BMS_KEY на GitHub)"], `<code>${await bmsKey(env)}</code>`);
  else { reply = "Кнопки внизу: <b>Состояние</b> и <b>График ДТЭК</b>. Подробнее — 📱 <b>Открыть</b> слева от поля ввода."; kb = BOT_KB; }
  await tg(env, "sendMessage", { chat_id: chat, text: reply, parse_mode: "HTML", reply_markup: kb });
  return new Response("ok");
}

// ---------- данные для виджета на телефоне (GET /widget) ----------
// Без личных данных: свет, заряд, время работы и график ДТЭК на сегодня (с фактическим временем прошедших отключений)
async function widgetData(env) {
  const now = nowSec(), st = (await getState(env)) || {}, b = await getBms(env), dt = await env.STATE.get("dtek", "json");
  const p = kyivTime().split(":"), nm = Number(p[0]) * 60 + Number(p[1]), mid = Math.floor(now / 60) * 60 - nm * 60; // полночь по Киеву
  const on = st.grid_on ?? null, out = { now: Math.round(now), on, since: st.since ? Math.round(st.since) : null, soc: null, charging: false, until: null, rows: [], tomorrow: null, tom: [], offSchedule: false, forecast: null, last: null };
  let W = 0, capWh = 0;
  if (b && b.soc != null && b.fresh) {
    await enrich(env, b, st);
    out.soc = Math.round(b.soc); out.charging = b.current > 0.5;
    const usable = Math.max(0, (b.remain_ah || 0) - (b.capacity_ah || 0) * RESERVE_SOC / 100);
    W = b.avgW > 30 ? b.avgW : Math.abs(b.current || 0) * (b.voltage || 0); capWh = (b.capacity_ah || 0) * (b.voltage || 0);
    if (b.current < -GRID_OFF_A && W > 30 && b.voltage) out.until = Math.round(now + usable * b.voltage / W * 3600);
    else if (b.current > 0.5 && b.capacity_ah && b.soc < 99) out.until = Math.round(now + Math.max(0, b.capacity_ah - b.remain_ah) / b.current * 3600);
  }
  // фактические отключения за сегодня — по истории платы [ts, soc, w, off]
  const facts = []; let s = null;
  for (const q of ((b && b.h24) || []).filter(q => q[0] >= mid)) {
    if (q[3] && !s) s = q[0];
    if (!q[3] && s) { facts.push([s, q[0]]); s = null; }
  }
  if (on === false && st.since) { if (s == null) s = Math.max(st.since, mid); facts.push([s, null]); }
  const today = kyivDay(), days = (dt && dt.days) || {};
  for (const [a, e] of days[today] || []) {
    const A = mid + a * 60, E = mid + e * 60;
    if (now >= A && now < E) {
      out.rows.push({ a, e, state: "now" });
      if (on === false && out.soc != null && W > 30 && capWh) out.forecast = Math.max(0, Math.round(out.soc - W * (E - now) / 3600 / capWh * 100));
    } else if (now >= E) {
      const f = facts.find(([x, y]) => x < E + 3600 && (y == null ? now : y) > A - 3600); // свет пропадал в это окно (±1 ч)
      out.rows.push(f ? { a: Math.round((f[0] - mid) / 60), e: f[1] ? Math.round((f[1] - mid) / 60) : null, state: "done" } : { a, e, state: "skipped" });
    } else out.rows.push({ a, e, state: "next", in: Math.round(A - now) });
  }
  if (W > 30) out.w = Math.round(W); // расход (или заряд) сейчас, Вт — для плитки на часах
  out.offSchedule = on === false && !out.rows.some(r => r.state === "now");
  const tom = Object.keys(days).filter(x => x > today).sort()[0];
  if (tom && days[tom].length) { out.tomorrow = { a: days[tom][0][0], e: days[tom][0][1] }; out.tom = days[tom].map(([a, e]) => ({ a, e })); }
  const lastFact = facts.length ? facts[facts.length - 1][0] : ((b && b.h24) || []).filter(q => q[3]).map(q => q[0]).pop();
  out.last = lastFact ? Math.round(lastFact) : (st.out && st.out.at ? Math.round(st.out.at) : null);
  // свет пропал не по графику: что говорит ДТЭК (авария по адресу или экстренные) и до скольки обещают — для плитки часов
  if (on === false) {
    const ad = await env.STATE.get("addr", "json");
    if (ad && ad.res && ad.res.off && ad.at >= (st.since || 0) && !/графік|стабілізац/i.test(ad.res.reason || "")) {
      const m = String(ad.res.end || "").match(/\d{1,2}:\d{2}/);
      out.dtek = { kind: "авария", until: m ? m[0] : null };
    } else if (dt && dt.emergency) out.dtek = { kind: "экстренные", until: attUntil(dt.att) || null };
  }
  // связь — точками на плитке часов: облако SmartESS, плата у батареи, плата ↔ BMS
  const link = (await env.STATE.get("link", "json")) || {};
  out.link = { cloud: !link.lost, board: !!b && b.age != null && b.age < 600, bms: !!b && b.online !== false && !b.paused };
  // последняя версия приложения (номер сборки) — приложение само предложит обновиться
  const tag = await env.STATE.get("apk_tag"), am = tag && tag.match(/^widget-v(\d+)$/);
  if (am) out.apk = Number(am[1]);
  const wt = Number(await env.STATE.get("watch_tag") || 0); if (wt) out.wapk = wt; // последняя сборка для часов — кнопка «Скачать» в настройках
  const fm = await env.STATE.get("fw_meta", "json"), fr = await env.STATE.get("fw_req", "json");
  out.fw = { cur: b && b.fw ? String(b.fw) : null, last: fm ? String(fm.ver) : null, req: !!fr }; // прошивка платы — кнопка «Обновить»
  return out;
}

// ---------- мини-приложение Telegram ----------
// Страница /app открывается внутри Telegram; данные /app/data отдаём только своим (проверка подписи Telegram initData)
const APP_HTML = "<!DOCTYPE html>\n<html lang=\"ru\">\n<head>\n<meta charset=\"utf-8\">\n<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,viewport-fit=cover\">\n<title>Свет дома</title>\n<meta name=\"claude:search\" content=\"Мини-приложение Telegram для домашней батареи и света: заряд, график заряда за сутки, свет по факту и по графику ДТЭК по часам, отключения, банки BMS и связь. Тёмная карточка в стиле экрана батареи телефона. Черновик на примерных данных.\">\n<link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">\n<link href=\"https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700;800&display=swap\" rel=\"stylesheet\">\n<style>\n:root{--bg:#0f2233;--card:#17324a;--card2:#1d3b56;--ink:#e9f1f7;--mut:#8fa6b8;--grn:#3ecf7a;--red:#ff5a5f;--blu:#4aa3ff;--amb:#ffb547;--dgrn:#24533f;--dred:#8a3a44;--line:#2a4a66;color-scheme:dark}\n*{box-sizing:border-box;min-width:0}\n[hidden]{display:none!important}\nhtml,body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.4 Inter,system-ui,-apple-system,\"Segoe UI\",Roboto,sans-serif;overflow-x:clip;-webkit-tap-highlight-color:transparent}\nmain{max-width:560px;margin:0 auto;padding:max(14px,env(safe-area-inset-top)) 14px calc(24px + env(safe-area-inset-bottom))}\nsection{background:var(--card);border-radius:18px;padding:16px;margin-top:12px}\nh2{font-size:16px;margin:0 0 12px;font-weight:700;display:flex;justify-content:space-between;align-items:baseline;gap:8px}\nh2 small{font-weight:500;color:var(--mut);font-size:13px}\ndetails.sec{background:var(--card);border-radius:18px;padding:16px;margin-top:12px}\ndetails.sec>summary{list-style:none;cursor:pointer;-webkit-tap-highlight-color:transparent}\ndetails.sec>summary::-webkit-details-marker{display:none}\ndetails.sec>summary h2{margin:0;justify-content:flex-start}\ndetails.sec>summary h2 small{margin-left:auto}\ndetails.sec>summary h2::after{content:\"\";width:8px;height:8px;border:solid var(--mut);border-width:0 2px 2px 0;transform:rotate(45deg);margin:0 4px 0 10px;align-self:center;transition:transform .2s}\ndetails.sec>summary h2:not(:has(small))::after{margin-left:auto}\ndetails.sec[open]>summary h2::after{transform:rotate(-135deg);position:relative;top:3px}\ndetails.sec[open]>summary h2{margin-bottom:12px}\n.mut{color:var(--mut)}\n.top{display:flex;align-items:flex-end;gap:16px;margin-top:4px}\n.date{color:var(--mut);font-weight:600;font-size:14px}\n.soc{flex:none;font-size:64px;font-weight:800;line-height:.95;letter-spacing:-2px}\n.st b{display:block;font-size:17px}\n.st{flex:1}.st span{display:block;color:var(--mut);font-size:14px}\n.on{color:var(--grn)}.off{color:var(--red)}\n.bar{height:10px;border-radius:6px;background:var(--card);margin-top:14px;overflow:hidden}\n.bar i{display:block;height:100%;border-radius:6px;background:var(--grn)}\n.tiles{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px;margin-top:14px}\n.tile{background:var(--card);border-radius:16px;padding:12px}\n.tile span{color:var(--mut);font-size:13px}\n.tile b{display:block;font-size:18px;margin-top:4px;white-space:nowrap}\nsvg{display:block;width:100%;touch-action:pan-y}\n.tip{font-size:13px;color:var(--mut);height:18px;margin-top:6px}\n.tip b{color:var(--ink)}\n.row{display:grid;grid-template-columns:44px minmax(0,1fr);align-items:center;gap:8px;margin:6px 0}\n.row>span{color:var(--mut);font-size:12px}\n.cells{display:grid;grid-template-columns:repeat(24,minmax(0,1fr));gap:3px;position:relative}\n.c{height:22px;border-radius:4px;display:flex;overflow:hidden}\n.c i{flex:1}\n.ticks{display:grid;grid-template-columns:44px minmax(0,1fr);gap:8px}\n.ticks div{display:flex;justify-content:space-between;color:var(--mut);font-size:11px}\n.now{position:absolute;top:-4px;bottom:-4px;width:2px;background:var(--ink);border-radius:1px}\n.seg{display:flex;gap:6px;margin-bottom:10px}\n.seg button{flex:1;height:36px;border-radius:10px;border:0;background:var(--card2);color:var(--mut);font:600 14px Inter,sans-serif}\n.seg button[aria-pressed=true]{background:var(--ink);color:var(--bg)}\n.chips{display:flex;flex-direction:column;gap:6px;margin-top:8px}\n.chip{display:flex;justify-content:space-between;gap:10px;padding:10px 14px;border-radius:12px;font-weight:700;font-size:16px;background:var(--dred)}\n.chip em{font-style:normal;font-weight:600;font-size:14px;opacity:.85}\n.chip.past{background:#2a3f52;color:var(--mut)}\n.chip.cur{background:#c94850}\n.chip.none{background:var(--dgrn)}\n.list>div{display:grid;grid-template-columns:auto minmax(0,1fr) auto;gap:10px;align-items:center;padding:9px 0;border-top:1px solid var(--line)}\n.list>div:first-child{border-top:0}\n.dot{width:9px;height:9px;border-radius:50%;background:var(--red)}\n.list b{font-size:15px}\n.list em{font-style:normal;color:var(--mut);font-size:13px;text-align:right}\n.kv{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}\n.kv div{background:var(--card2);border-radius:12px;padding:10px 12px}\n.kv span{display:block;color:var(--mut);font-size:12px}\n.kv b{font-size:16px;white-space:pre-line}\n.bank{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px;margin-top:10px}\n.bank div{background:var(--card2);border-radius:12px;padding:8px;text-align:center}\n.bank span{display:block;color:var(--mut);font-size:11px}\n.bank b{font-size:14px}\n.bank .lo{outline:2px solid var(--red)}.bank .hi{outline:2px solid var(--blu)}\n.link>div{display:flex;justify-content:space-between;gap:10px;padding:9px 0;border-top:1px solid var(--line)}\n.link>div:first-child{border-top:0}\n.link span{color:var(--mut)}\n.btn{width:100%;height:48px;border-radius:14px;border:0;background:var(--card2);color:var(--ink);font:600 15px Inter,sans-serif;margin-top:12px}\n.btn:active{opacity:.7}\n.foot{text-align:center;color:var(--mut);font-size:12px;margin-top:14px}\n.prog{margin-top:12px;background:var(--card);border-radius:14px;padding:11px 14px;font-size:14px;line-height:1.35}\n.prog b{color:var(--ink)}.prog.warn{background:#4a2a2e}.prog .mut{display:block;font-size:12px;margin-top:2px}\n.tabs{display:flex;gap:6px;margin-top:14px}\n.tabs button{flex:1;height:40px;border-radius:12px;border:0;background:var(--card);color:var(--mut);font:600 15px Inter,sans-serif}\n.tabs button[aria-pressed=true]{background:var(--ink);color:var(--bg)}\n.days>div{display:grid;grid-template-columns:minmax(0,1fr) auto auto auto;gap:12px;padding:9px 0;border-top:1px solid var(--line);font-size:14px;align-items:center}\n.days>div:first-child{border-top:0}.days span{color:var(--mut);font-size:12px}\n.sw{display:flex;justify-content:space-between;align-items:center;gap:12px;padding:10px 0;border-top:1px solid var(--line)}\n.sw:first-of-type{border-top:0}.sw span{display:block;color:var(--mut);font-size:12px}\n.tg{position:relative;width:50px;height:30px;flex:none;border-radius:15px;border:0;background:#2f4d66;transition:background .2s}\n.tg::after{content:\"\";position:absolute;top:3px;left:3px;width:24px;height:24px;border-radius:50%;background:#fff;transition:transform .2s}\n.tg[aria-checked=true]{background:var(--grn)}.tg[aria-checked=true]::after{transform:translateX(20px)}\n.tg:disabled{opacity:.5}\n.gbtn{border:0;background:var(--card2);color:var(--ink);font:600 13px Inter,sans-serif;border-radius:999px;padding:5px 10px 5px 12px;cursor:pointer}\n.gbtn::after{content:\" ▾\";color:var(--mut)}.gbtn[aria-expanded=true]::after{content:\" ▴\"}\n.grp{display:grid;grid-template-columns:repeat(auto-fill,minmax(52px,1fr));gap:6px;margin:8px 0 6px}\n.grp button{height:40px;border-radius:10px;border:0;background:var(--card2);color:var(--ink);font:600 14px Inter,sans-serif}\n.grp button[aria-pressed=true]{background:var(--blu);color:#fff}\n@media(prefers-reduced-motion:reduce){.tg,.tg::after{transition:none}}\n.demo{background:#4a3a22;color:var(--amb);font-size:13px;border-radius:12px;padding:8px 12px;margin-bottom:10px}\nbutton:focus-visible{outline:2px solid var(--blu);outline-offset:2px}\n</style>\n</head>\n<body>\n<main>\n<div class=\"demo\" id=\"demo\" hidden>Черновик: данные примерные, не с твоей батареи</div>\n<div class=\"date\" id=\"date\">Батарея</div>\n<div class=\"top\"><div class=\"soc\" id=\"soc\">–</div><div class=\"st\" id=\"st\"><b>Загрузка…</b><span></span></div></div>\n<div class=\"bar\"><i id=\"barI\" style=\"width:0\"></i></div>\n<div class=\"prog\" id=\"prog\" hidden></div>\n<div class=\"tiles\" id=\"tiles\"></div>\n<div class=\"tabs\"><button id=\"tToday\" aria-pressed=\"true\">Сегодня</button><button id=\"tYest\" aria-pressed=\"false\">Вчера</button><button id=\"tWeek\" aria-pressed=\"false\">Неделя</button></div>\n<div id=\"vWeek\" hidden>\n<section><h2>Заряд за неделю <small>по часам</small></h2><svg id=\"wch\" height=\"170\" role=\"img\" aria-label=\"Заряд за неделю\"></svg></section>\n<section><h2>По дням <small>потрачено · заряжено · без света</small></h2><div class=\"days\" id=\"days\"></div></section>\n</div>\n<div id=\"vToday\">\n\n<section><h2><span id=\"chT\">Заряд · сегодня</span> <small>тяни пальцем по графику</small></h2>\n<svg id=\"ch\" height=\"190\" role=\"img\" aria-label=\"Заряд батареи за последние 24 часа\"></svg>\n<div class=\"tip\" id=\"tip\"></div></section>\n\n<section id=\"dtekSec\"><h2>Свет <button class=gbtn id=\"grp\" aria-expanded=\"false\"></button></h2>\n<div id=\"grpBox\" hidden><div class=grp id=\"grpSel\"></div><div class=mut style=\"font-size:12px;margin-bottom:10px\" id=\"grpNote\">Группа общая для всех в доме. Свою можно узнать на сайте ДТЭК по адресу.</div></div>\n<div class=\"seg\" id=\"seg\"><button id=\"dToday\" aria-pressed=\"true\">Сегодня</button><button id=\"dTom\" aria-pressed=\"false\">Завтра</button></div>\n<div id=\"strip\"></div>\n<div class=\"mut\" style=\"margin-top:12px;font-size:13px\" id=\"chipsT\">По графику ДТЭК света не будет:</div>\n<div class=\"chips\" id=\"chips\"></div></section>\n\n<section><h2>Отключения <small id=\"outT\">сегодня</small></h2><div class=\"list\" id=\"outs\"></div></section>\n\n<details class=sec><summary><h2>Батарея <small id=\"bAge\"></small></h2></summary><div class=\"kv\" id=\"kv\"></div><div class=\"bank\" id=\"bank\"></div></details>\n\n<details class=sec><summary><h2>Инвертор <small id=\"invAge\"></small></h2></summary><div class=\"kv\" id=\"inv\"></div></details>\n</div>\n<details class=sec><summary><h2>Связь</h2></summary><div class=\"link\" id=\"link\"></div>\n<button class=\"btn\" id=\"rel\">📱 Отпустить BMS для JK на 15 мин</button></details>\n\n<details class=sec><summary><h2>Оповещения <small id=\"setFor\"></small></h2></summary><div id=\"sets\"></div></details>\n<div class=\"foot\" id=\"foot\"></div>\n</main>\n<div id=\"appSet\" hidden style=\"text-align:center;padding:4px 0 24px\"><a href=\"#\" onclick=\"window.Svet&&Svet.openSettings();return false\" style=\"color:inherit;opacity:.7;font-size:14px\">⚙️ Виджет, уведомления, обновления</a></div>\n<script>if(window.Svet)document.getElementById(\"appSet\").hidden=false</script>\n<script>\n{\nconst TZ=\"Europe/Kyiv\";\nconst tg=window.Telegram&&window.Telegram.WebApp;\nconst QS=new URLSearchParams(location.search),DEV=QS.get(\"dev\")||\"\",IN_APP=!!DEV;\nfunction bindScreen(){\n  const m=document.querySelector(\"main\");\n  m.innerHTML='<div style=\"padding:32px 20px;text-align:center;line-height:1.5\"><div style=\"font-size:44px\">📱</div>'\n   +'<h2 style=\"margin:12px 0 8px\">Привяжи телефон</h2>'\n   +'<p style=\"opacity:.75;margin:0 0 20px\">Один раз: откроется бот, нажми «Старт». Так «Светлячок» узнает, чьи это настройки оповещений.</p>'\n   +'<a id=\"bindBtn\" style=\"display:inline-block;padding:12px 22px;border-radius:12px;background:#2AABEE;color:#fff;text-decoration:none;font-weight:600\" href=\"https://t.me/LightAlarmHomeAssist_bot?start=dev_'+encodeURIComponent(DEV)+'\">Привязать через бота</a>'\n   +'<p id=\"bindWait\" style=\"opacity:.6;font-size:13px;margin-top:16px\">Потом просто вернись сюда — экран откроется сам.</p></div>';\n  let tries=0;const poll=async()=>{ // привязка видна не сразу (до ~30 с) — проверяем, пока не появится\n    try{const r=await fetch(\"/app/data\",{headers:AUTH()});if(r.ok){location.reload();return}}catch(e){}\n    if(++tries<40)setTimeout(poll,5000);\n  };\n  document.addEventListener(\"visibilitychange\",()=>{if(document.visibilityState===\"visible\"&&!tries){$(\"bindWait\").textContent=\"Проверяю привязку… обычно до полминуты\";poll()}});\n}\nconst AUTH=()=>tg&&tg.initData?{\"X-Init\":tg.initData}:DEV?{\"X-Dev\":DEV}:null;\nconst $=id=>document.getElementById(id);\nconst esc=s=>String(s).replace(/[&<>\"']/g,c=>({\"&\":\"&amp;\",\"<\":\"&lt;\",\">\":\"&gt;\",'\"':\"&quot;\",\"'\":\"&#39;\"}[c]));\nconst f1=x=>(Math.round(x*10)/10).toString().replace(\".\",\",\");\nconst kwh=wh=>f1(wh/1000)+\" кВт·ч\";\nconst pad=n=>String(n).padStart(2,\"0\");\nconst parts=ts=>{const o={};new Intl.DateTimeFormat(\"en-GB\",{timeZone:TZ,year:\"numeric\",month:\"2-digit\",day:\"2-digit\",hour:\"2-digit\",minute:\"2-digit\",hour12:false}).formatToParts(new Date(ts*1000)).forEach(p=>o[p.type]=p.value);return o};\nconst hm=ts=>{const p=parts(ts);return (p.hour===\"24\"?\"00\":p.hour)+\":\"+p.minute};\nconst dayKey=ts=>{const p=parts(ts);return p.year+\"-\"+p.month+\"-\"+p.day};\nconst minOfDay=ts=>{const p=parts(ts);return (+p.hour%24)*60+ +p.minute};\nconst hmm=m=>m>=1440?\"24:00\":pad(Math.floor(m/60))+\":\"+pad(m%60);\nconst dur=s=>{s=Math.max(0,Math.round(s/60));const d=Math.floor(s/1440),h=Math.floor(s%1440/60),m=s%60;return [d?d+\" д\":\"\",h?h+\" ч\":\"\",(m||(!d&&!h))?m+\" мин\":\"\"].filter(Boolean).join(\" \")};\nconst dayTitle=(k,opt)=>new Intl.DateTimeFormat(\"ru-RU\",Object.assign({timeZone:TZ},opt)).format(new Date(k+\"T12:00:00Z\"));\n\n// ---------- примерные данные для черновика ----------\nfunction demo(){\n  const now=Math.floor(Date.now()/1000),h24=[];let s=100;\n  const clock=t=>minOfDay(t)/60;\n  const inr=(c,rs)=>rs.some(([a,b])=>a<=c&&c<b);\n  const nowC=clock(now);\n  for(let t=now-2*86400;t<=now;t+=360){\n    const c=clock(t),today=dayKey(t)===dayKey(now);\n    const off=today?(inr(c,[[7.05,8],[11,99]])&&c<=nowC):inr(c,[[6,9.5],[14.2,17],[21.6,24]]);\n    let w=off?-(300+80*Math.sin(t/2000)+Math.random()*60):(s<99.5?Math.min(1500,(100-s)*120):0);\n    s=Math.min(100,Math.max(5,s+w*0.1/5888*100));h24.push([t,Math.round(s),Math.round(w),off?1:0]);\n  }\n  const last=h24[h24.length-1],tom=dayKey(now+86400),tod=dayKey(now);\n  return {demo:true,now,\n    light:{on:!last[3],since:(()=>{let i=h24.length-1;while(i>0&&h24[i-1][3]===last[3])i--;return h24[i][0]})()},\n    batt:{soc:last[1],v:25.9,a:-13.9,w:-last[2],remain:Math.round(230*last[1]/100),cap:230,runtime:10.3*3600,avgW:360,\n      cells:[3.238,3.241,3.236,3.240,3.229,3.239,3.242,3.237],t1:17.2,t2:16.8,mos:21.5,chg:true,dis:true,cycles:41,soh:100,balancing:false,age:20,err:[]},\n    today:{in:1100,out:1600,off:7*3600+55*60},\n    h24,\n    dtek:{group:\"2.1\",groups:[\"1.1\",\"1.2\",\"2.1\",\"2.2\",\"3.1\",\"3.2\",\"4.1\",\"4.2\",\"5.1\",\"5.2\",\"6.1\",\"6.2\"],days:{[dayKey(now-86400)]:[[360,570],[840,1020],[1290,1440]],[tod]:[[420,480],[660,1110],[1290,1440]],[tom]:[[0,180],[600,840],[1080,1260]]}},\n    inv:{load:420,pct:8,grid:null,outV:230,outF:50,mode:\"от батареи\",age:240},\n    h7:(()=>{const a=[];let hr=Math.floor(now/3600)*3600-167*3600,s=100;for(let i=0;i<168;i++,hr+=3600){const c=minOfDay(hr)/60,off=[[7,8],[11,15],[18,22]].some(([x,y])=>x<=c&&c<y)&&(i%48<40);const o=off?Math.round(300+Math.random()*120):0,inn=!off&&s<100?Math.round(Math.min(1400,(100-s)*59)):0;s=Math.min(100,Math.max(5,s-o/59+inn/59));a.push([hr,Math.round(s),o,inn,off?1:0])}return a})(),\n    settings:{soc:true,full:true,dtek:true,night:true,link:true,health:true},\n    link:{cloud:true,inv:hm(now-240),invLost:false,boardAge:20,rssi:-76,bms:true,paused:false,src:\"плата · ~30 сек\"}};\n}\n\n// ---------- загрузка ----------\nlet D=null,day=\"today\",sel=\"t\";\nconst mid=off=>Math.floor(D.now/60)*60-minOfDay(D.now)*60+off*86400;   // полночь сегодня (0) / вчера (-1)\nconst dayPts=off=>{const a=mid(off),b=a+86400;return (D.h24||[]).filter(p=>p[0]>=a&&p[0]<b)};\nfunction dayTotals(off){ // итоги дня по точкам графика (шаг ~6 мин)\n  const P=dayPts(off);let o=0,i=0,f=0;\n  P.forEach((p,k)=>{const dt=k?Math.min(900,p[0]-P[k-1][0]):360;if(p[2]<0)o+=-p[2]*dt/3600;else i+=p[2]*dt/3600;if(p[3])f+=dt});\n  return {out:o,in:i,off:f};\n}\nasync function load(){\n  try{\n    if(AUTH()){\n      const r=await fetch(\"/app/data\",{headers:AUTH()});\n      if(r.status===403&&IN_APP){bindScreen();return}\n      if(!r.ok)throw new Error(r.status);\n      D=await r.json();\n    }else D=demo();\n    render();\n  }catch(e){$(\"st\").innerHTML=e.message===\"403\"?\"<b class=off>Нет доступа</b><span>Приложение открывается только из своего бота</span>\":\"<b class=off>Нет связи с ботом</b><span>\"+esc(e.message)+\"</span>\"}\n}\n\nfunction render(){\n  const b=D.batt,L=D.light,now=D.now;\n  $(\"demo\").hidden=!D.demo;\n  $(\"date\").textContent=\"Батарея · \"+dayTitle(dayKey(now),{day:\"numeric\",month:\"long\"});\n  $(\"soc\").textContent=b?Math.round(b.soc)+\"%\":\"–\";\n  const full=b&&L&&L.on&&b.soc>=97&&Math.abs(b.w)<80;\n  const flow=b?(full?\"заряжена\":b.a<-0.5?\"разряжается · \"+Math.round(Math.abs(b.w))+\" Вт\":b.a>0.5?\"заряжается · \"+Math.round(Math.abs(b.w))+\" Вт\":\"батарея в покое\"):\"\";\n  const until=b&&b.runtime?now+b.runtime:null;\n  const when=t=>hm(t);\n  const rt=until?(b.a<0?\"хватит до \"+when(until)+\" · \"+dur(b.runtime):\"полная к \"+when(until)+\" · \"+dur(b.runtime))+\" · \":\"\";\n  $(\"st\").innerHTML=(L.on==null?\"<b class=mut>Свет: неизвестно</b>\":\"<b class=\"+(L.on?\"on\":\"off\")+\">\"+(L.on?\"Свет есть\":\"Света нет\")+\" · \"+dur(now-L.since)+\"</b>\")+\"<span>\"+esc(rt.replace(/ · $/,\"\"))+\"</span><span>\"+esc(flow)+\"</span>\";\n  const bi=$(\"barI\");bi.style.width=(b?b.soc:0)+\"%\";bi.style.background=b&&b.soc<=20?\"var(--red)\":b&&b.soc<=40?\"var(--amb)\":\"var(--grn)\";\n  tiles();\n  chart();strip();outs();batt();link();prog();inv();week();sets();\n  $(\"foot\").textContent=\"обновлено \"+hm(now)+\" · данные платы \"+(b?dur(b.age)+\" назад\":\"нет\");\n}\nfunction tiles(){\n  const T=sel===\"y\"?Object.assign(dayTotals(-1),D.yday||{}):(D.today||{});\n  $(\"tiles\").innerHTML=[[\"Потрачено\",kwh(T.out||0),\"off\"],[\"Заряжено\",kwh(T.in||0),\"on\"],[\"Без света\",dur(T.off||0),\"\"]].map(([a,v,c])=>`<div class=tile><span>${a}</span><b class=\"${c}\">${v}</b></div>`).join(\"\");\n}\n\n// ---------- график заряда ----------\nlet pts=[];\nfunction chart(){\n  const off=sel===\"y\"?-1:0,svg=$(\"ch\"),W=svg.clientWidth||340,H=190,pl=34,pr=6,pt=8,pb=22,h=dayPts(off);\n  $(\"chT\").textContent=\"Заряд · \"+(off?\"вчера\":\"сегодня\");\n  if(h.length<2){svg.innerHTML=`<text x=\"${W/2}\" y=\"90\" fill=\"#8fa6b8\" text-anchor=\"middle\" font-size=\"13\">Данных пока мало</text>`;return}\n  const t0=mid(off),t1=t0+86400;\n  const X=t=>pl+(t-t0)/(t1-t0)*(W-pl-pr),Y=v=>pt+(100-v)/100*(H-pt-pb);\n  pts=h.map(p=>({t:p[0],x:X(p[0]),y:Y(p[1]),s:p[1],w:p[2],off:p[3]}));\n  let shade=\"\";let st=null;\n  pts.forEach((p,i)=>{if(p.off&&st===null)st=i;if((!p.off||i===pts.length-1)&&st!==null){const e=p.off?i:i-1;shade+=`<rect x=\"${pts[st].x-2}\" y=\"${pt}\" width=\"${Math.max(3,pts[e].x-pts[st].x+4)}\" height=\"${H-pt-pb}\" fill=\"#ff5a5f\" opacity=\".13\"/>`;st=null}});\n  const line=pts.map((p,i)=>(i?\"L\":\"M\")+p.x.toFixed(1)+\" \"+p.y.toFixed(1)).join(\"\");\n  const area=line+`L${pts[pts.length-1].x} ${Y(0)}L${pts[0].x} ${Y(0)}Z`;\n  let grid=\"\";[0,50,100].forEach(v=>grid+=`<line x1=\"${pl}\" x2=\"${W-pr}\" y1=\"${Y(v)}\" y2=\"${Y(v)}\" stroke=\"#2a4a66\"/><text x=\"${pl-6}\" y=\"${Y(v)+4}\" fill=\"#8fa6b8\" font-size=\"11\" text-anchor=\"end\">${v}${v===100?\"%\":\"\"}</text>`);\n  let xl=\"\";for(let k=0;k<=4;k++){const t=t0+k*21600;xl+=`<text x=\"${Math.min(W-pr-12,Math.max(pl+10,X(t)))}\" y=\"${H-5}\" fill=\"#8fa6b8\" font-size=\"11\" text-anchor=\"middle\">${pad(k*6)}:00</text>`}\n  if(!off)xl+=`<line x1=\"${X(D.now)}\" x2=\"${X(D.now)}\" y1=\"${pt}\" y2=\"${H-pb}\" stroke=\"#e9f1f7\" stroke-dasharray=\"3 3\" opacity=\".6\"/>`;\n  svg.setAttribute(\"viewBox\",`0 0 ${W} ${H}`);\n  svg.innerHTML=`<defs><linearGradient id=\"g\" x1=\"0\" x2=\"0\" y1=\"0\" y2=\"1\"><stop offset=\"0\" stop-color=\"#4aa3ff\" stop-opacity=\".45\"/><stop offset=\"1\" stop-color=\"#4aa3ff\" stop-opacity=\"0\"/></linearGradient></defs>${grid}${shade}<path d=\"${area}\" fill=\"url(#g)\"/><path d=\"${line}\" fill=\"none\" stroke=\"#4aa3ff\" stroke-width=\"2.5\" stroke-linejoin=\"round\"/>${xl}<g id=\"cur\" visibility=\"hidden\"><line id=\"cl\" y1=\"${pt}\" y2=\"${H-pb}\" stroke=\"#e9f1f7\" stroke-width=\"1\"/><circle id=\"cc\" r=\"4.5\" fill=\"#4aa3ff\" stroke=\"#e9f1f7\" stroke-width=\"2\"/></g>`;\n  tipAt(pts[pts.length-1],false);\n}\nfunction tipAt(p,show){\n  if(!p)return;\n  const g=document.getElementById(\"cur\");\n  if(g){g.setAttribute(\"visibility\",show?\"visible\":\"hidden\");document.getElementById(\"cl\").setAttribute(\"x1\",p.x);document.getElementById(\"cl\").setAttribute(\"x2\",p.x);document.getElementById(\"cc\").setAttribute(\"cx\",p.x);document.getElementById(\"cc\").setAttribute(\"cy\",p.y)}\n  const w=p.w<-5?\"🔻 \"+Math.round(-p.w)+\" Вт\":p.w>5?\"🔺 \"+Math.round(p.w)+\" Вт\":\"без нагрузки на батарею\";\n  $(\"tip\").innerHTML=`<b>${hm(p.t)}</b> · ${p.s}% · ${w}${p.off?\" · <span class=off>света нет</span>\":\"\"}`;\n}\nfunction scrub(e){\n  if(!pts.length)return;\n  const r=$(\"ch\").getBoundingClientRect(),x=(e.clientX-r.left)*(($(\"ch\").viewBox.baseVal.width||r.width)/r.width);\n  let best=pts[0];for(const p of pts)if(Math.abs(p.x-x)<Math.abs(best.x-x))best=p;\n  tipAt(best,true);\n}\n$(\"ch\").addEventListener(\"pointermove\",scrub);\n$(\"ch\").addEventListener(\"pointerdown\",scrub);\n$(\"ch\").addEventListener(\"pointerleave\",()=>tipAt(pts[pts.length-1],false));\n\n// ---------- свет по часам ----------\nfunction strip(){\n  const now=D.now,todayK=dayKey(now),tomK=dayKey(now+86400),yk=dayKey(mid(-1)+3600),Y=sel===\"y\";\n  $(\"seg\").hidden=Y;\n  if(Y)day=\"yest\";else if(day===\"yest\")day=\"today\";\n  const k=Y?yk:day===\"today\"?todayK:tomK;\n  const dt=D.dtek||{days:{}},R=dt.days[k];\n  $(\"grp\").textContent=dt.group?\"группа \"+dt.group:\"группа\";\n  $(\"dTom\").disabled=!dt.days[tomK];$(\"dTom\").style.opacity=dt.days[tomK]?1:.4;\n  const nm=minOfDay(now);\n  const inR=(m,rs)=>(rs||[]).some(([a,b])=>a<=m&&m<b);\n  // факт по точкам за сегодня: получас = нет света, если в нём есть точка без света\n  const fact=new Array(48).fill(null);\n  if(day!==\"tom\")dayPts(Y?-1:0).forEach(p=>{const i=Math.floor(minOfDay(p[0])/30);fact[i]=(fact[i]||0)|p[3]});\n  const cellsHtml=f=>{let s=\"\";for(let h=0;h<24;h++){const a=f(h*60+15),b=f(h*60+45);s+=`<div class=c><i style=\"background:${a}\"></i><i style=\"background:${b}\"></i></div>`}return s};\n  const nowX=day===\"today\"?`<div class=now style=\"left:calc(${nm/1440*100}% - 1px)\"></div>`:\"\";\n  let html=\"\";\n  if(day!==\"tom\")html+=`<div class=row><span>факт</span><div class=cells>${cellsHtml(m=>{const i=Math.floor(m/30);if(!Y&&m>nm)return \"#22405a\";const v=fact[i];return v===null?\"#22405a\":v?\"var(--red)\":\"var(--grn)\"})}${nowX}</div></div>`;\n  html+=`<div class=row><span>ДТЭК</span><div class=cells>${R?cellsHtml(m=>inR(m,R)?(day!==\"tom\"?\"var(--dred)\":\"var(--red)\"):(day!==\"tom\"?\"var(--dgrn)\":\"var(--grn)\")):'<div style=\"grid-column:1/-1;color:#8fa6b8;font-size:13px\">графика нет</div>'}${R?nowX:\"\"}</div></div>`;\n  html+=`<div class=ticks><span></span><div>${[0,3,6,9,12,15,18,21,24].map(h=>`<span>${pad(h)}</span>`).join(\"\")}</div></div>`;\n  $(\"strip\").innerHTML=html;\n  $(\"chipsT\").textContent=R?(Y?\"По графику ДТЭК света не было:\":\"По графику ДТЭК света не будет:\"):\"\";\n  $(\"chips\").innerHTML=R?(R.length?R.map(([a,b])=>{const past=Y||(day===\"today\"&&b<=nm),cur=day===\"today\"&&a<=nm&&nm<b;return `<div class=\"chip${past?\" past\":cur?\" cur\":\"\"}\"><span>${hmm(a)} – ${hmm(b)}</span><em>${cur?\"сейчас · \":\"\"}${dur((b-a)*60)}</em></div>`}).join(\"\"):'<div class=\"chip none\">свет весь день</div>'):\"\";\n}\n$(\"dToday\").onclick=()=>{day=\"today\";$(\"dToday\").setAttribute(\"aria-pressed\",\"true\");$(\"dTom\").setAttribute(\"aria-pressed\",\"false\");strip()};\n$(\"dTom\").onclick=()=>{day=\"tom\";$(\"dTom\").setAttribute(\"aria-pressed\",\"true\");$(\"dToday\").setAttribute(\"aria-pressed\",\"false\");strip()};\n\n// ---------- отключения за сутки ----------\nfunction outs(){\n  const off=sel===\"y\"?-1:0,h=dayPts(off),L=[];let s=null;\n  $(\"outT\").textContent=off?\"вчера\":\"сегодня\";\n  h.forEach((p,i)=>{if(p[3]&&!s)s={t:p[0],soc:h[i-1]?h[i-1][1]:p[1]};if(s&&(!p[3]||i===h.length-1)){const end=p[3]&&i===h.length-1,live=end&&!off;L.push({a:s.t,b:live?null:end?mid(off)+86400:p[0],s0:s.soc,s1:p[1]});s=null}});\n  $(\"outs\").innerHTML=L.length?L.map(o=>`<div><span class=dot></span><b>${hm(o.a)} – ${o.b?(o.b>=mid(off)+86400?\"24:00\":hm(o.b)):\"сейчас\"}</b><em>${dur((o.b||D.now)-o.a)} · ${o.s0} → ${o.s1}%</em></div>`).join(\"\"):'<div><span class=dot style=\"background:var(--grn)\"></span><b>Отключений не было</b><em></em></div>';\n}\n\n// ---------- батарея ----------\nfunction batt(){\n  const b=D.batt;if(!b){$(\"kv\").innerHTML='<div><b>Нет данных от платы</b></div>';return}\n  $(\"bAge\").textContent=b.age!=null?\"данные \"+dur(b.age)+\" назад\":\"\";\n  const c=(b.cells||[]).filter(v=>v>0),mn=Math.min(...c),mx=Math.max(...c);\n  const kv=[[\"Напряжение\",f1(b.v)+\" В\"],[\"Ток\",(b.a>0?\"+\":\"\")+f1(b.a)+\" А\"],[\"Ёмкость\",Math.round(b.remain)+\" / \"+Math.round(b.cap)+\" А·ч\"],[\"Разброс банок\",c.length?(mx-mn).toFixed(3).replace(\".\",\",\")+\" В \"+(mx-mn>=0.05?\"⚠️\":\"✅\"):\"–\"],\n    [\"Температура\",[b.t1,b.t2].filter(x=>x!=null).map(x=>f1(x)+\"°\").join(\" / \")+(b.mos!=null?\"\\nBMS \"+f1(b.mos)+\"°\":\"\")],[\"BMS\",(b.chg?\"заряд ✅\":\"заряд ❌\")+\"\\n\"+(b.dis?\"разряд ✅\":\"разряд ❌\")],\n    [\"Циклов\",b.cycles??\"–\"],[\"Здоровье\",(b.soh!=null?\"SOH \"+Math.round(b.soh)+\"%\":\"–\")+(b.balancing?\" · баланс.\":\"\")]];\n  $(\"kv\").innerHTML=kv.map(([a,v])=>`<div><span>${a}</span><b>${esc(v)}</b></div>`).join(\"\")+((b.err||[]).length?`<div style=\"grid-column:1/-1;background:#4a2a2e\"><span>Ошибки BMS</span><b class=off>${esc(b.err.join(\", \"))}</b></div>`:\"\");\n  const iMn=mx>mn?c.indexOf(mn):-1,iMx=mx>mn?c.indexOf(mx):-1;\n  $(\"bank\").innerHTML=c.map((v,i)=>`<div class=\"${i===iMn?\"lo\":i===iMx?\"hi\":\"\"}\"><span>№${i+1}</span><b>${v.toFixed(3).replace(\".\",\",\")}</b></div>`).join(\"\");\n}\n\n// ---------- связь ----------\nfunction link(){\n  const l=D.link||{};\n  const q=r=>r==null?\"?\":r>=-67?\"отличный\":r>=-75?\"хороший\":r>=-85?\"слабый\":\"очень слабый\";\n  const rows=[[\"☁️ Облако SmartESS\",l.cloud?\"✅ отвечает\":\"❌ не отвечает\"],[\"🎛️ Инвертор → облако\",l.invLost?\"❌ молчит\":\"✅ данные \"+esc(l.inv||\"?\")],\n    [\"📟 Плата → Wi‑Fi\",l.boardAge!=null&&l.boardAge<600?\"✅ \"+l.rssi+\" dBm · \"+q(l.rssi):\"❌ молчит\"],[\"🔷 Плата → BMS\",l.paused?\"⏸ у приложения JK\":l.bms?\"✅ на связи\":\"❌ не видит\"],[\"💡 Свет определяется\",esc(l.src||\"\")]];\n  $(\"link\").innerHTML=rows.map(([a,v])=>`<div><span>${a}</span><b>${v}</b></div>`).join(\"\");\n}\n$(\"rel\").onclick=async()=>{\n  const btn=$(\"rel\");\n  if(D.demo){btn.textContent=\"✅ (черновик) плата отпустит BMS через ~1 мин\";return}\n  btn.disabled=true;\n  try{const r=await fetch(\"/app/release\",{method:\"POST\",headers:AUTH()});btn.textContent=r.ok?\"✅ Плата отпустит BMS через ~1 мин\":\"Не получилось, попробуй ещё раз\"}\n  catch(e){btn.textContent=\"Нет связи с ботом\"}\n  btn.disabled=false;\n};\n\n// ---------- прогноз до конца отключения ----------\nfunction avgLoad(){\n  const b=D.batt,h=(D.h24||[]).filter(p=>p[3]&&p[2]<-5&&p[0]>D.now-3*3600);\n  if(h.length>=3)return h.reduce((a,p)=>a-p[2],0)/h.length;\n  if(b&&b.avgW)return b.avgW;\n  return b&&b.a<-0.5?Math.abs(b.w):350;\n}\nfunction prog(){\n  const el=$(\"prog\"),b=D.batt,L=D.light,R=(D.dtek&&D.dtek.days)||{};\n  if(!b||!b.cap){el.hidden=true;return}\n  const capWh=b.cap*(b.v||25.6),W=avgLoad(),nm=minOfDay(D.now),todayR=R[dayKey(D.now)]||[],tomR=R[dayKey(D.now+86400)]||[];\n  const left=(soc,min)=>soc-W*min/60/capWh*100;\n  const dead=(soc,startTs)=>startTs+Math.max(0,soc-5)/100*capWh/W*3600;\n  let html=\"\",warn=false;\n  if(L.on===false){\n    const cur=todayR.find(([a,e])=>a<=nm&&nm<e);\n    if(cur){const m=cur[1]-nm,end=left(b.soc,m);\n      if(end>=5)html=`По графику включение в <b>${hmm(cur[1])}</b> · через ${dur(m*60)}<br>прогноз остатка батареи <b>~${Math.round(end)}%</b>`;\n      else{warn=true;html=`По графику включение в <b>${hmm(cur[1])}</b>, а батарея сядет около <b>${hm(dead(b.soc,D.now))}</b>`}\n    }else html=\"Отключение <b>вне графика ДТЭК</b> · когда вернут — неизвестно\";\n  }else if(L.on===true){\n    let nx=todayR.find(([a])=>a>nm),tom=false;\n    if(!nx&&tomR.length){nx=tomR[0];tom=true}\n    if(nx){const start=Math.max(b.soc,b.a>0.5?100:b.soc),m=nx[1]-nx[0],end=left(start,m),t=tom?\" завтра\":\"\";\n      if(end>=5)html=`Следующее отключение${t} <b>${hmm(nx[0])} – ${hmm(nx[1])}</b><br>прогноз остатка батареи к ${hmm(nx[1])} <b>~${Math.round(end)}%</b>`;\n      else{warn=true;html=`Следующее отключение${t} <b>${hmm(nx[0])} – ${hmm(nx[1])}</b><br>батарея сядет около <b>${hm(dead(start,D.now+((tom?1440:0)+nx[0]-nm)*60))}</b>`}\n    }else html=\"По графику ДТЭК отключений больше нет\";\n  }\n  el.hidden=!html;el.className=\"prog\"+(warn?\" warn\":\"\");\n  el.innerHTML=html;\n}\n\n// ---------- инвертор ----------\nfunction inv(){\n  const i=D.inv;\n  if(!i){$(\"inv\").innerHTML='<div style=\"grid-column:1/-1\"><b>SmartESS не отвечает</b></div>';$(\"invAge\").textContent=\"\";return}\n  $(\"invAge\").textContent=i.age!=null?\"SmartESS · \"+dur(i.age)+\" назад\":\"SmartESS\";\n  const kv=[[\"Нагрузка дома\",i.load!=null?Math.round(i.load)+\" Вт\"+(i.pct!=null?\" · \"+Math.round(i.pct)+\"%\":\"\"):\"–\"],[\"Сеть\",i.grid?Math.round(i.grid)+\" В\":\"нет\"],\n    [\"Выход\",i.outV!=null?Math.round(i.outV)+\" В\"+(i.outF?\" · \"+Math.round(i.outF)+\" Гц\":\"\"):\"–\"],[\"Режим\",i.mode||\"–\"]];\n  $(\"inv\").innerHTML=kv.map(([a,v])=>`<div><span>${a}</span><b>${esc(v)}</b></div>`).join(\"\");\n}\n\n// ---------- неделя ----------\nfunction week(){\n  const h=D.h7||[],svg=$(\"wch\");\n  const W=svg.clientWidth||340,H=170,pl=34,pr=6,pt=8,pb=22;\n  if(h.length<2){svg.innerHTML=`<text x=\"${W/2}\" y=\"85\" fill=\"#8fa6b8\" text-anchor=\"middle\" font-size=\"13\">Данные за неделю ещё копятся</text>`;$(\"days\").innerHTML=\"\";return}\n  const t0=h[0][0],t1=h[h.length-1][0]+3600,X=t=>pl+(t-t0)/(t1-t0)*(W-pl-pr),Y=v=>pt+(100-v)/100*(H-pt-pb);\n  const maxE=Math.max(400,...h.map(p=>p[2]));\n  let s=\"\",grid=\"\",xl=\"\";\n  [0,50,100].forEach(v=>grid+=`<line x1=\"${pl}\" x2=\"${W-pr}\" y1=\"${Y(v)}\" y2=\"${Y(v)}\" stroke=\"#2a4a66\"/><text x=\"${pl-6}\" y=\"${Y(v)+4}\" fill=\"#8fa6b8\" font-size=\"11\" text-anchor=\"end\">${v}${v===100?\"%\":\"\"}</text>`);\n  h.forEach(p=>{if(p[4])s+=`<rect x=\"${X(p[0])}\" y=\"${pt}\" width=\"${Math.max(1,X(p[0]+3600)-X(p[0]))}\" height=\"${H-pt-pb}\" fill=\"#ff5a5f\" opacity=\".13\"/>`;if(p[2]>0){const bh=p[2]/maxE*(H-pt-pb)*.45;s+=`<rect x=\"${X(p[0])}\" y=\"${Y(0)-bh}\" width=\"${Math.max(1,X(p[0]+3600)-X(p[0])-.5)}\" height=\"${bh}\" fill=\"#ff5a5f\" opacity=\".75\"/>`}});\n  const line=h.map((p,i)=>(i?\"L\":\"M\")+X(p[0]+1800).toFixed(1)+\" \"+Y(p[1]).toFixed(1)).join(\"\");\n  let k=null;h.forEach(p=>{const d=dayKey(p[0]);if(d!==k&&minOfDay(p[0])<60){k=d;const x=X(p[0]);if(x<W-30)xl+=`<line x1=\"${x}\" x2=\"${x}\" y1=\"${pt}\" y2=\"${H-pb}\" stroke=\"#2a4a66\"/><text x=\"${x+3}\" y=\"${H-5}\" fill=\"#8fa6b8\" font-size=\"11\">${dayTitle(d,{weekday:\"short\"})}</text>`}});\n  svg.setAttribute(\"viewBox\",`0 0 ${W} ${H}`);\n  svg.innerHTML=`${grid}${xl}${s}<path d=\"${line}\" fill=\"none\" stroke=\"#4aa3ff\" stroke-width=\"2\" stroke-linejoin=\"round\"/>`;\n  const days={};h.forEach(p=>{const d=dayKey(p[0]);days[d]=days[d]||{o:0,i:0,off:0};days[d].o+=p[2];days[d].i+=p[3];days[d].off+=p[4]});\n  $(\"days\").innerHTML=Object.entries(days).reverse().map(([d,v])=>`<div><b>${dayTitle(d,{weekday:\"short\",day:\"numeric\",month:\"short\"})}</b><span class=off>🔻 ${kwh(v.o)}</span><span class=on>🔺 ${kwh(v.i)}</span><span>${v.off?\"~\"+v.off+\" ч\":\"—\"}</span></div>`).join(\"\");\n}\nfunction tab(v){sel=v;$(\"vToday\").hidden=v===\"w\";$(\"vWeek\").hidden=v!==\"w\";[[\"t\",\"tToday\"],[\"y\",\"tYest\"],[\"w\",\"tWeek\"]].forEach(([k,id])=>$(id).setAttribute(\"aria-pressed\",k===v));\n  if(v===\"w\")week();else{tiles();chart();strip();outs()}}\n$(\"tToday\").onclick=()=>tab(\"t\");$(\"tYest\").onclick=()=>tab(\"y\");$(\"tWeek\").onclick=()=>tab(\"w\");\n\n// ---------- настройки оповещений ----------\nconst SETS=[[\"light\",\"Свет пропал / появился\",\"выключи, если пуши приходят в приложение «Свет дома»\"],[\"bmsErr\",\"Аварии BMS\",\"всегда — отключение заряда или разряда, ошибки\",true],\n  [\"soc\",\"Батарея садится\",\"пороги 60, 50, 40, 30, 20, 15, 10, 7%\"],[\"full\",\"Батарея заряжена\",\"с какого % и за сколько\"],\n  [\"dtek\",\"График ДТЭК\",\"новый график и изменения · тоже приходит пушем в приложение\"],[\"link\",\"Связь\",\"пропала плата или SmartESS\"],[\"health\",\"Здоровье батареи\",\"отчёт раз в месяц\"],\n  [\"night\",\"Тихо ночью\",\"23:00–07:00 без звука, кроме света и аварий\"]];\nfunction groups(){\n  if(!$(\"grpSel\"))return;\n  const dt=D.dtek||{},G=dt.groups||[];\n  if(!G.length){$(\"grpSel\").innerHTML=\"\";$(\"grpNote\").textContent=\"Список групп появится, когда бот получит график ДТЭК. Сейчас: \"+(dt.group||\"?\");return}\n  if(dt.lost)$(\"grpNote\").innerHTML=\"<b class=off>Группы \"+esc(dt.group)+\" больше нет в графике ДТЭК</b> — выбери свою новую\";\n  $(\"grpSel\").innerHTML=G.map(g=>`<button aria-pressed=\"${g===dt.group}\" data-g=\"${g}\">${g}</button>`).join(\"\");\n  $(\"grpSel\").querySelectorAll(\"button\").forEach(b=>b.onclick=async()=>{\n    const g=b.dataset.g;if(g===dt.group)return;\n    $(\"grpNote\").textContent=\"Переключаю на группу \"+g+\"…\";\n    if(D.demo){dt.group=g;groups();strip();prog();$(\"grpBox\").hidden=true;$(\"grp\").setAttribute(\"aria-expanded\",\"false\");return}\n    try{const r=await fetch(\"/app/group\",{method:\"POST\",headers:Object.assign({\"content-type\":\"application/json\"},AUTH()),body:JSON.stringify({group:g})});if(!r.ok)throw 0;await load();$(\"grpBox\").hidden=true;$(\"grp\").setAttribute(\"aria-expanded\",\"false\")}\n    catch(e){$(\"grpNote\").textContent=\"Не получилось, попробуй ещё раз\"}\n  });\n}\nfunction sets(){\n  groups();\n  const st=D.settings||{};\n  $(\"setFor\").textContent=D.demo?\"черновик\":\"только для тебя\";\n  $(\"sets\").innerHTML=SETS.map(([k,t,d,lock])=>`<div class=sw><div><b>${t}</b><span>${d}</span></div><button class=tg role=switch id=\"s_${k}\" aria-label=\"${t}\" aria-checked=\"${lock||st[k]!==false}\" ${lock?\"disabled\":\"\"}></button></div>`).join(\"\");\n  SETS.forEach(([k,,,lock])=>{if(lock)return;$(\"s_\"+k).onclick=async e=>{const btn=e.currentTarget,v=btn.getAttribute(\"aria-checked\")!==\"true\";btn.setAttribute(\"aria-checked\",v);D.settings=Object.assign({},D.settings,{[k]:v});\n    if(D.demo)return;try{const r=await fetch(\"/app/settings\",{method:\"POST\",headers:Object.assign({\"content-type\":\"application/json\"},AUTH()),body:JSON.stringify({[k]:v})});if(!r.ok)throw 0}catch(x){btn.setAttribute(\"aria-checked\",!v)}}});\n}\n\nif(tg){tg.ready();tg.expand();try{tg.setHeaderColor(\"#0f2233\");tg.setBackgroundColor(\"#0f2233\")}catch(e){}}\nconst ro=new ResizeObserver(()=>{if(D){chart();week()}});ro.observe($(\"ch\"));ro.observe($(\"wch\"));\n$(\"grp\").onclick=()=>{const o=$(\"grpBox\").hidden;$(\"grpBox\").hidden=!o;$(\"grp\").setAttribute(\"aria-expanded\",String(o))};\nconst goDtek=(tg&&tg.initDataUnsafe&&tg.initDataUnsafe.start_param===\"dtek\")||QS.get(\"go\")===\"dtek\"; // открыли с виджета: сразу к графику\nPromise.resolve(load()).then(()=>{if(goDtek)setTimeout(()=>$(\"dtekSec\").scrollIntoView({behavior:\"smooth\",block:\"start\"}),150)});\nsetInterval(load,30000);\n}\n\ndocument.querySelectorAll(\"details.sec\").forEach((d,i)=>{const k=\"fold\"+i;try{d.open=localStorage.getItem(k)===\"1\"}catch(e){}\n  d.addEventListener(\"toggle\",()=>{try{localStorage.setItem(k,d.open?\"1\":\"0\")}catch(e){}})});\n\n</script>\n</body>\n</html>\n";
async function hmac(key, data) {
  const k = await crypto.subtle.importKey("raw", typeof key === "string" ? new TextEncoder().encode(key) : key, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return new Uint8Array(await crypto.subtle.sign("HMAC", k, new TextEncoder().encode(data)));
}
const DEV_KEY = /^[A-Za-z0-9_-]{24,60}$/;
async function appUser(request, env) { // проверка, что страницу открыл кто-то из своих
  const dev = request.headers.get("X-Dev") || "";
  if (dev) { // приложение «Светлячок»: телефон привязан к человеку через бота (/start dev_…)
    if (!DEV_KEY.test(dev)) return null;
    const devs = (await env.STATE.get("devices", { type: "json", cacheTtl: 30 })) || {}, d = devs[dev]; // кэш не дольше 30 с — свежая привязка видна быстрее
    return d && chatIds(env).includes(String(d.uid)) ? { id: Number(d.uid) } : null;
  }
  const init = request.headers.get("X-Init") || "";
  const p = new URLSearchParams(init), hash = p.get("hash");
  if (!hash) return null;
  p.delete("hash");
  const dcs = [...p.entries()].sort(([a], [b]) => a < b ? -1 : 1).map(([k, v]) => `${k}=${v}`).join("\n");
  const secret = await hmac("WebAppData", env.TG_TOKEN);
  const sig = [...await hmac(secret, dcs)].map(b => b.toString(16).padStart(2, "0")).join("");
  if (sig !== hash) return null;
  if (nowSec() - Number(p.get("auth_date") || 0) > 7 * 86400) return null;
  let u = null; try { u = JSON.parse(p.get("user") || "null"); } catch (e) {}
  return u && chatIds(env).includes(String(u.id)) ? u : null;
}
async function appData(env, uid) {
  const now = nowSec(), st = (await getState(env)) || {}, b = await getBms(env);
  const link = (await env.STATE.get("link", "json")) || {}, dt = await env.STATE.get("dtek", "json");
  let batt = null;
  if (b && b.soc != null) {
    await enrich(env, b, st);
    const usable = Math.max(0, (b.remain_ah || 0) - (b.capacity_ah || 0) * RESERVE_SOC / 100);
    const runtime = b.current < -GRID_OFF_A ? (b.avgW > 30 && b.voltage ? usable * b.voltage / b.avgW * 3600 : usable / Math.abs(b.current) * 3600)
                  : b.current > 0.5 && b.capacity_ah && b.soc < 99 ? Math.max(0, b.capacity_ah - b.remain_ah) / b.current * 3600 : null;
    batt = { soc: b.soc, v: b.voltage, a: b.current, w: b.current != null ? b.current * (b.voltage || 0) : 0, remain: b.remain_ah, cap: b.capacity_ah,
      runtime, avgW: b.avgW || null, cells: b.cells, t1: b.t1, t2: b.t2, mos: b.mos_t, chg: b.chg, dis: b.dis, cycles: b.cycles, soh: b.soh,
      balancing: b.balancing, age: b.age, err: errList(b.err || 0) };
  }
  const today = kyivDay(), d = b && b.st && b.st.day === today ? b.st : {};
  let off = st.off_day === today ? (st.off_sec || 0) : 0;
  if (st.grid_on === false && st.since) off += now - st.since;
  return {
    now, light: { on: st.grid_on ?? null, since: st.since || now },
    batt, today: { in: d.in || 0, out: d.out || 0, off }, h24: (b && b.h24) || [],
    dtek: { group: (dt && dt.group) || DTEK_GROUP, groups: (dt && dt.groups) || [], lost: !!(dt && dt.lost), days: (dt && dt.days) || {} },
    h7: (b && b.h7) || [], yday: b && b.st && b.st.prev && b.st.prev.day === kyivDay((now - 86400) * 1000) ? b.st.prev : null,
    inv: await appInv(env), settings: ((await env.STATE.get("notif", "json")) || {})[String(uid)] || {},
    link: { cloud: !link.lost, inv: hhmm(link.ts), invLost: !!link.lost, boardAge: b ? b.age : null, rssi: b ? b.rssi : null,
      bms: b ? b.online !== false : false, paused: b ? !!b.paused : false, src: (await espIsPrimary(env, b)) ? "плата · ~30 сек" : "SmartESS · до 15 мин" },
  };
}
async function appInv(env) { // данные инвертора из SmartESS (для блока «Инвертор»)
  try {
    const pts = await readInverter(env);
    const volts = findGridVoltage(pts);
    return { load: num(pts, "AC output active power"), pct: num(pts, "Output load percent"), grid: volts !== null && volts >= MIN_VOLTAGE ? volts : null,
      outV: num(pts, "AC output voltage"), outF: num(pts, "AC output frequency"), mode: modeText(pts), age: null };
  } catch (e) { return null; }
}
async function handleApp(request, env, path) {
  const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { "content-type": "application/json", "cache-control": "no-store" } });
  if (path === "/app") return new Response(APP_HTML.replace("</head>", '<script src="https://telegram.org/js/telegram-web-app.js"></script></head>'),
    { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" } });
  const user = await appUser(request, env);
  if (!user) return json({ error: "forbidden" }, 403);
  if (path === "/app/data") return json(await appData(env, user.id));
  if (path === "/app/group" && request.method === "POST") { // смена группы ДТЭК (общая для дома): график перечитываем сразу, без оповещений
    const g = String(((await request.json().catch(() => ({}))).group) || "");
    if (!await setDtekGroup(env, g)) return json({ error: "bad group" }, 400);
    return json({ ok: true, group: g });
  }
  if (path === "/app/settings" && request.method === "POST") { // свои настройки оповещений у каждого
    const body = await request.json().catch(() => ({})), all = (await env.STATE.get("notif", "json")) || {}, me = all[String(user.id)] || {};
    for (const k of ["light", "soc", "full", "dtek", "link", "health", "night"]) if (typeof body[k] === "boolean") me[k] = body[k];
    all[String(user.id)] = me;
    await env.STATE.put("notif", JSON.stringify(all));
    return json({ ok: true, settings: me });
  }
  if (path === "/app/fw" && request.method === "POST") { // кнопка «Обновить плату» в настройках приложения
    const m = await env.STATE.get("fw_meta", "json"), b = await getBms(env);
    if (!m || !b || !b.fw || b.fw === m.ver) return json({ error: "нечего обновлять" }, 400);
    await env.STATE.put("fw_req", JSON.stringify({ ver: m.ver, at: nowSec() }));
    return json({ ok: true, ver: m.ver });
  }
  if (path === "/app/release" && request.method === "POST") {
    await env.STATE.put("app_pause_until", String(nowSec() + APP_PAUSE_MIN * 60));
    return json({ ok: true });
  }
  return json({ error: "not found" }, 404);
}

export default {
  async scheduled(event, env, ctx) {
    ctx.waitUntil((async () => {
      try { await ensureWebhook(env); } catch (e) { console.log("webhook: " + e.message); }
      try { await deferSends(env, check); } catch (e) { console.log("Ошибка: " + e.message); }
      try { await addrCheck(env); } catch (e) { console.log("addr: " + e.message); }
      try { await deferSends(env, checkBmsLink); } catch (e) { console.log("bms link: " + e.message); }
      try { await deferSends(env, liftSoon); } catch (e) { console.log("lift: " + e.message); }
      if (new Date().getUTCMinutes() % 10 === 0) try { await deferSends(env, dtekCheck); } catch (e) { console.log("dtek: " + e.message); }
      if (new Date().getUTCMinutes() % 10 === 5) try { await deferSends(env, appRelease); } catch (e) { console.log("apk: " + e.message); }
      if (new Date().getUTCMinutes() % 10 === 6) try { await deferSends(env, watchRelease); } catch (e) { console.log("watch apk: " + e.message); }
      try { if (kyivTime().startsWith("10:")) await healthDaily(env); } catch (e) { console.log("health: " + e.message); }
      // сторожевой пинг (Healthchecks.io): если бот перестанет работать, сервис сам пришлёт тревогу в Telegram
      if (env.HC_URL) try { await fetch(env.HC_URL); } catch (e) { console.log("hc: " + e.message); }
    })());
  },
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "POST" && url.pathname === "/tg") return handleTelegram(request, env);
    if (request.method === "POST" && url.pathname === "/bms") return deferSends(env, e => handleBms(request, e)).catch(err => { console.log("bms: " + err.message); return new Response("kv error", { status: 503 }); });
    if (request.method === "POST" && url.pathname === "/fw/upload") return fwUpload(request, env);
    if (request.method === "GET" && url.pathname === "/fw/bin") return fwServe(request, env, "bin");
    if (request.method === "GET" && url.pathname === "/fw/md5") return fwServe(request, env, "md5");
    if (url.pathname === "/app" || url.pathname.startsWith("/app/")) return handleApp(request, env, url.pathname);
    if (request.method === "POST" && url.pathname === "/push/register") return pushRegister(request, env);
    if (request.method === "POST" && url.pathname === "/push/test") return pushTest(request, env);
    if (request.method === "GET" && url.pathname === "/widget") return new Response(JSON.stringify(await widgetData(env)), { headers: { "content-type": "application/json", "cache-control": "no-store" } });
    return new Response("power-watch worker работает", { headers: { "content-type": "text/plain; charset=utf-8" } });
  },
};
