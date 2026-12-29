'use strict';

const REFRESH_MS = 1000;
const TYPES = {
  1: 'A', 2: 'NS', 5: 'CNAME', 6: 'SOA', 12: 'PTR', 15: 'MX', 16: 'TXT',
  28: 'AAAA', 33: 'SRV', 64: 'SVCB', 65: 'HTTPS', 255: 'ANY',
};
const OUTCOMES = { BLOCKED: 'zablokowane', CACHE: 'z cache', FORWARDED: 'przekazane', ERROR: 'brak odpowiedzi' };

const byId = (id) => document.getElementById(id);
const number = new Intl.NumberFormat('pl-PL');
const percent = new Intl.NumberFormat('pl-PL', { style: 'percent', maximumFractionDigits: 0 });
const clock = new Intl.DateTimeFormat('pl-PL', { timeStyle: 'medium' });

let lastUpdate = null;
let shownTotal = -1;
let bypassChecked = false;

function setText(id, text) {
  byId(id).textContent = text;
}

// Nazwy domen pochodzą z sieci, więc trafiają na stronę tylko przez textContent, nigdy jako HTML.
function element(tag, text, className) {
  const node = document.createElement(tag);
  node.textContent = text;
  if (className) node.className = className;
  return node;
}

function duration(micros) {
  const ms = micros / 1000;
  return `${ms.toLocaleString('pl-PL', { maximumFractionDigits: ms < 10 ? 2 : 0 })} ms`;
}

function uptime(seconds) {
  const parts = [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60];
  return parts.map((part) => String(part).padStart(2, '0')).join(':');
}

function share(part, total) {
  return total === 0 ? '–' : percent.format(part / total);
}

function show(stats) {
  setText('uptime', `czas działania ${uptime(stats.uptimeSeconds)}`);
  byId('test-mode').hidden = stats.systemDns;
  if (stats.systemDns && !bypassChecked) {
    bypassChecked = true;
    checkBypass();
  }

  setText('total', number.format(stats.total));
  const problems = [];
  if (stats.errors > 0) problems.push(`bez odpowiedzi: ${number.format(stats.errors)}`);
  if (stats.dropped > 0) problems.push(`odrzucone: ${number.format(stats.dropped)}`);
  setText('problems', problems.join(', '));
  setText('blocked', share(stats.blocked, stats.total));
  setText('blocked-count', number.format(stats.blocked));
  setText('cache', share(stats.cache, stats.total));
  setText('cache-count', number.format(stats.cache));
  setText('median', stats.total === 0 ? '–' : duration(stats.medianMicros));
  setText('p99', stats.total === 0 ? '–' : duration(stats.p99Micros));

  // Tabelę budujemy od nowa tylko wtedy, gdy przybyło zapytań.
  if (stats.total !== shownTotal) {
    shownTotal = stats.total;
    showRecent(stats.recent);
    showTop(stats.topBlocked);
  }
}

function showRecent(entries) {
  byId('recent-empty').hidden = entries.length > 0;
  byId('recent').replaceChildren(...entries.map((entry) => {
    const row = document.createElement('tr');
    row.append(
      element('td', clock.format(new Date(entry.time))),
      element('td', entry.domain || '(domena główna)'),
      element('td', TYPES[entry.type] ?? String(entry.type)),
      element('td', OUTCOMES[entry.outcome], `outcome ${entry.outcome}`),
      element('td', duration(entry.micros), 'number'),
    );
    return row;
  }));
}

function showTop(domains) {
  byId('top-empty').hidden = domains.length > 0;
  byId('top').replaceChildren(...domains.map(({ domain, count }) => {
    const item = document.createElement('li');
    const bar = element('span', '', 'bar');
    bar.style.width = `${(count / domains[0].count) * 100}%`;
    item.append(element('span', domain, 'domain'), element('span', number.format(count), 'count'), bar);
    return item;
  }));
}

async function getJson(path) {
  const response = await fetch(path, { signal: AbortSignal.timeout(5000) });
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  return response.json();
}

async function refresh() {
  try {
    show(await getJson('/api/stats'));
    lastUpdate = new Date();
    byId('offline').hidden = true;
  } catch {
    byId('offline').hidden = false;
    setText('offline', lastUpdate
      ? `Bloker nie działa. Liczby pochodzą z ${clock.format(lastUpdate)}.`
      : 'Bloker nie działa.');
  } finally {
    // Kolejne odświeżenie planujemy dopiero po odpowiedzi, więc zapytania się nie nakładają.
    setTimeout(refresh, REFRESH_MS);
  }
}

/** Prosi przeglądarkę o jednorazową nazwę i pyta bloker, czy zobaczył zapytanie DNS. */
async function checkBypass() {
  const button = byId('bypass-again');
  byId('bypass').hidden = false;
  byId('bypass').classList.remove('critical');
  button.disabled = true;
  setText('bypass-text', 'Sprawdzam, czy przeglądarka korzysta z blokera…');
  try {
    const { token } = await getJson('/api/check/new');
    try {
      await fetch(`http://${token}.check.dnsblocker.test/`, { mode: 'no-cors', signal: AbortSignal.timeout(5000) });
    } catch {
      // Zawsze kończy się błędem: ta nazwa nie istnieje. Liczy się samo zapytanie DNS.
    }
    const { seen } = await getJson(`/api/check/${token}`);
    byId('bypass').classList.toggle('critical', !seen);
    setText('bypass-text', seen
      ? 'Zapytania tej przeglądarki docierają do blokera.' + (navigator.userAgent.includes('Firefox')
        ? ' Firefox z włączonym „DNS przez HTTPS” może jednak omijać go dla zwykłych stron, więc sprawdź tę opcję w ustawieniach prywatności.'
        : '')
      : 'Uwaga: ta przeglądarka omija bloker. Najpewniej używa szyfrowanego DNS. Wyłącz w jej ustawieniach prywatności „bezpieczny DNS” (w Firefoksie „DNS przez HTTPS”) i sprawdź ponownie.');
  } catch {
    setText('bypass-text', 'Nie udało się sprawdzić, czy przeglądarka korzysta z blokera.');
  } finally {
    button.disabled = false;
  }
}

byId('bypass-again').addEventListener('click', checkBypass);
refresh();
