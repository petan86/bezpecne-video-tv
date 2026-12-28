'use strict';
// Czech in a Czech browser, English elsewhere. Elements with data-en get their English text.
const CS = typeof navigator === 'undefined' || !navigator.language || /^cs\b/i.test(navigator.language);
function T(cs, en) { return CS ? cs : en; }
if (!CS && typeof document.querySelectorAll === 'function') {
    document.documentElement.lang = 'en';
    document.querySelectorAll('[data-en]').forEach(node => { node.innerHTML = node.getAttribute('data-en'); });
    document.querySelectorAll('[data-en-placeholder]').forEach(node => { node.placeholder = node.getAttribute('data-en-placeholder'); });
    document.querySelectorAll('[data-en-alt]').forEach(node => { node.alt = node.getAttribute('data-en-alt'); });
    if (document.title) document.title = document.querySelector('meta[name=title-en]')?.content || document.title;
}
// Opened by the one-action iPhone shortcut: /sdilet?url=<link shared from the YouTube app>.
const $ = id => document.getElementById(id);
let token = '';
function say(text, kind = '') { $('status').textContent = text; $('status').className = kind; }

/** Everything after "url=": a shortcut may insert the YouTube link without encoding it. */
function sharedLink(search) {
    const start = search.indexOf('url=');
    if (start < 0) return '';
    let raw = search.slice(start + 4);
    try { raw = decodeURIComponent(raw.replace(/\+/g, ' ')); } catch (_) { }
    const match = raw.match(/https?:\/\/\S+/);
    return match ? match[0] : raw.trim();
}
function savedCode() { try { return localStorage.getItem('pairCode') || ''; } catch (_) { return ''; } }

async function pair(code) {
    const response = await fetch('/api/pair', {method: 'POST', headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({code}), cache: 'no-store'});
    const result = await response.json();
    if (!response.ok) {
        if (response.status === 403) try { localStorage.removeItem('pairCode'); } catch (_) { }
        throw new Error(result.error || T('Kód nesouhlasí.', 'Wrong code.'));
    }
    token = result.token;
    try { localStorage.setItem('pairCode', code); } catch (_) { }
}

async function call(path, data, retried = false) {
    let response;
    try {
        response = await fetch(path, {method: 'POST', headers: {'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token},
            body: JSON.stringify(data), cache: 'no-store'});
    } catch (_) {
        throw new Error(T('TV neodpovídá. Je zapnutá a je iPhone na stejné Wi-Fi?', 'The app is not responding. Is it open, and is this phone on the same Wi-Fi?'));
    }
    const result = await response.json();
    if (response.status === 403 && !retried && savedCode()) {
        // The TV restarted or issued a new code: pair again once with the remembered code.
        try { await pair(savedCode()); return await call(path, data, true); } catch (_) { }
    }
    if (response.status === 403) { askCode(); throw new Error(T('Je potřeba kód z TV.', 'The code from the app is needed.')); }
    if (!response.ok) throw new Error(result.error || T('Nepodařilo se to.', 'That did not work.'));
    return result;
}

function askCode() {
    $('video').hidden = true; $('setup').hidden = true; $('android').hidden = true;
    $('pairing').hidden = false; $('code').focus();
}

/** Without a shared link: the page opened from the TV's QR code shows how to add the shortcut. */
function showSetup(userAgent) {
    $('pairing').hidden = true;
    if (/Android/i.test(userAgent || '')) {
        // Android: links are pasted on the main page (the code is already remembered in this browser).
        $('pairApp').href = location.origin + '/';
        $('android').hidden = false;
        say('');
        return;
    }
    $('shortcutUrl').value = location.origin + '/sdilet?url=';
    $('shortcutUrl').addEventListener('focus', () => { try { $('shortcutUrl').select(); } catch (_) { } });
    $('setup').hidden = false;
    say('');
}

async function show(link) {
    $('pairing').hidden = true;
    say(T('Načítám…', 'Loading…'));
    const video = await call('/api/preview', {url: link});
    const list = await call('/api/list', {});
    const channel = video.type === 'channel';
    $('thumbnail').hidden = channel;
    if (!channel) $('thumbnail').src = 'https://i.ytimg.com/vi/' + video.id + '/mqdefault.jpg';
    $('title').textContent = video.title || (channel ? 'Kanál YouTube' : T('Video YouTube', 'YouTube video'));
    $('note').textContent = channel ? '📺 Celý kanál – povolí se i jeho budoucí videa.' : (video.author || '');
    const box = $('profiles');
    box.textContent = '';
    for (const profile of list.profiles || []) {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = (profile.emoji ? profile.emoji + '  ' : '') + profile.name;
        button.addEventListener('click', () => add(video, profile));
        box.append(button);
    }
    $('video').hidden = false;
    say(video.unplayable ? video.warning : '', video.unplayable ? 'error' : '');
}

async function add(video, profile) {
    const buttons = Array.from($('profiles').querySelectorAll('button'));
    buttons.forEach(button => { button.disabled = true; });
    say(T('Posílám do TV…', 'Sending…'));
    try {
        await call('/api/add', {id: video.id, type: video.type === 'channel' ? 'channel' : 'video',
            title: video.title || '', profile: profile.id});
        say(T('✓ Přidáno – ', '✓ Added – ') + profile.name + T('\nVideo je v TV. Můžeš se vrátit do YouTube.', '\nThe video is in the app. You can go back to YouTube.'), 'success');
    } catch (error) {
        say(error.message, 'error');
        buttons.forEach(button => { button.disabled = false; });
    }
}

/** The TV's QR code carries the pairing code after "#kod=" (never sent over the network in the URL). */
function qrCode(hash) {
    const match = /(?:^#|&)kod=([0-9]{6})/.exec(hash || '');
    return match ? match[1] : '';
}

async function start() {
    const link = sharedLink(location.search);
    const fromQr = qrCode(location.hash);
    if (fromQr) {
        try { history.replaceState(null, '', location.pathname + location.search); } catch (_) { }
        try { await pair(fromQr); } catch (error) { say(error.message, 'error'); }
    }
    $('pairing').addEventListener('submit', async event => {
        event.preventDefault();
        try {
            await pair($('code').value.replace(/\s/g, ''));
            if (link) await show(link); else showSetup(navigator.userAgent);
        } catch (error) { say(error.message, 'error'); }
    });
    if (!token && savedCode()) { try { await pair(savedCode()); } catch (_) { } }
    if (!token) { askCode(); say(''); return; }
    if (!link) { showSetup(navigator.userAgent); return; }
    try { await show(link); } catch (error) { say(error.message, 'error'); }
}
if (typeof module !== 'undefined') module.exports = {sharedLink, qrCode};
else start();
