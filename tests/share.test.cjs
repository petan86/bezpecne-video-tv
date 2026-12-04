const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync('app/src/main/assets/share.js', 'utf8');
const html = fs.readFileSync('app/src/main/assets/share.html', 'utf8');
const {sharedLink, qrCode} = require('../app/src/main/assets/share.js');
assert.equal(qrCode('#kod=759993'), '759993');
assert.equal(qrCode('#x=1&kod=759993'), '759993');
assert.equal(qrCode('#kod=12'), '');
assert.equal(qrCode(''), '');

assert.equal(sharedLink('?url=https://youtu.be/16LuvR2CARA?si=abc'), 'https://youtu.be/16LuvR2CARA?si=abc');
assert.equal(sharedLink('?url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D16LuvR2CARA%26t%3D5'),
    'https://www.youtube.com/watch?v=16LuvR2CARA&t=5');
assert.equal(sharedLink('?url=https://www.youtube.com/watch?v=16LuvR2CARA&t=5'), 'https://www.youtube.com/watch?v=16LuvR2CARA&t=5',
    'an unencoded link from the shortcut keeps everything after url=');
assert.equal(sharedLink('?url=Super video https://youtu.be/16LuvR2CARA'), 'https://youtu.be/16LuvR2CARA');
assert.equal(sharedLink(''), '');

function element(id) {
    return {id, hidden: ['pairing', 'video', 'setup', 'android'].includes(id), textContent: '', className: '', value: '', disabled: false,
        events: {}, children: [],
        addEventListener(event, fn) { this.events[event] = fn; },
        append(...nodes) { this.children.push(...nodes); },
        querySelectorAll() { return this.children; }, focus() {}};
}
function setup(search, code, hash = '', userAgent = 'iPhone') {
    const nodes = new Map([...html.matchAll(/id="([^"]+)"/g)].map(m => [m[1], element(m[1])]));
    nodes.get('profiles').children = [];
    const requests = [], kept = new Map(code ? [['pairCode', code]] : []);
    const context = vm.createContext({
        document: {getElementById: id => nodes.get(id), createElement: () => element('')},
        location: {search, hash, pathname: '/sdilet', origin: 'http://192.168.68.108:32796'},
        history: {replaceState() {}}, navigator: {userAgent}, localStorage: {getItem: k => kept.get(k), setItem: (k, v) => kept.set(k, v), removeItem: k => kept.delete(k)},
        fetch: async (path, options) => {
            requests.push({path, ...options});
            const body = path === '/api/pair' ? {token: 't'.repeat(32)}
                : path === '/api/preview' ? {id: '16LuvR2CARA', title: 'Tlapková patrola', author: 'Kanál'}
                : path === '/api/list' ? {profiles: [{id: 'matysek', name: 'Matýsek', emoji: '🦊'}, {id: 'filipek', name: 'Filípek', emoji: '🐸'}]}
                : {ok: true};
            return {ok: true, status: 200, json: async () => body};
        }
    });
    vm.runInContext(script, context);
    return {nodes, requests, kept};
}
const tick = () => new Promise(resolve => setTimeout(resolve, 0));
(async () => {
    const paired = setup('?url=https://youtu.be/16LuvR2CARA?si=x', '759993');
    for (let i = 0; i < 5; i++) await tick();
    assert.equal(JSON.parse(paired.requests[0].body).code, '759993', 'the remembered code pairs automatically');
    assert.equal(paired.nodes.get('video').hidden, false);
    assert.equal(paired.nodes.get('title').textContent, 'Tlapková patrola');
    const buttons = paired.nodes.get('profiles').children;
    assert.deepEqual(buttons.map(b => b.textContent), ['🦊  Matýsek', '🐸  Filípek']);
    await buttons[1].events.click();
    const add = paired.requests.find(r => r.path === '/api/add');
    assert.deepEqual(JSON.parse(add.body), {id: '16LuvR2CARA', type: 'video', title: 'Tlapková patrola', profile: 'filipek'});
    assert.equal(add.headers.Authorization, 'Bearer ' + 't'.repeat(32));
    assert.match(paired.nodes.get('status').textContent, /Přidáno – Filípek/);

    const first = setup('?url=https://youtu.be/16LuvR2CARA', '');
    await tick();
    assert.equal(first.nodes.get('pairing').hidden, false, 'first visit asks for the TV code');
    first.nodes.get('code').value = '759 993';
    await first.nodes.get('pairing').events.submit({preventDefault() {}});
    assert.equal(first.kept.get('pairCode'), '759993');
    assert.equal(first.nodes.get('video').hidden, false);
    const qr = setup('', '', '#kod=759993');
    for (let i = 0; i < 5; i++) await tick();
    assert.equal(JSON.parse(qr.requests[0].body).code, '759993', 'the QR code from the TV pairs Safari');
    assert.equal(qr.kept.get('pairCode'), '759993');
    assert.equal(qr.nodes.get('setup').hidden, false, 'after the QR the page explains the shortcut');
    assert.equal(qr.nodes.get('shortcutUrl').value, 'http://192.168.68.108:32796/sdilet?url=');
    const android = setup('', '', '#kod=759993', 'Mozilla/5.0 (Linux; Android 14)');
    for (let i = 0; i < 5; i++) await tick();
    assert.equal(android.nodes.get('android').hidden, false, 'Android gets the app instructions');
    assert.equal(android.nodes.get('setup').hidden, true);
    assert.equal(android.nodes.get('pairApp').href,
        'bezpecnevideo://pair?tv=' + encodeURIComponent('http://192.168.68.108:32796') + '&code=759993');
    console.log('Share page tests passed: QR pairing (iPhone, Android), link parsing, remembered code, profile buttons, add, first pairing.');
})().catch(error => { console.error(error); process.exitCode = 1; });
