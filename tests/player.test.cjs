const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync('app/src/main/assets/player.js', 'utf8');
function setup(bridge) {
  let events, id = '', position = 0, duration = 600, paused = 0, now = 1000, fraction = 1, plays = 0, muted = false, state = -1;
  const loads = [], timers = [], seeks = [], cued = [];
  const fake = {
    loadVideoById(args) { loads.push(args); id = args.videoId; position = args.startSeconds; },
    stopVideo() { paused++; }, cueVideoById(args) { cued.push(args); id = args.videoId; }, pauseVideo() { paused++; }, playVideo() { plays++; },
    mute() { muted = true; }, unMute() { muted = false; }, getVideoLoadedFraction() { return fraction; },
    getPlayerState() { return state; }, seekTo(seconds) { seeks.push(seconds); },
    getVideoData() { return {video_id: id}; },
    getCurrentTime() { return position; }, getDuration() { return duration; }
  };
  const globals = {Date: {now: () => now}, setTimeout: fn => timers.push(fn), YT: {Player: function(_, config) { events = config.events; return fake; }}};
  if (bridge) globals.BVPlayer = bridge;
  const context = vm.createContext(globals);
  vm.runInContext(script, context);
  context.onYouTubeIframeAPIReady();
  return {context, loads, ready: () => events.onReady(), playing: () => events.onStateChange({data: 1}),
    buffering: () => events.onStateChange({data: 3}), advance: ms => now += ms,
    ended: () => events.onStateChange({data: 0}), position: v => position = v, id: v => id = v,
    paused: () => paused, plays: () => plays, muted: () => muted, fraction: v => fraction = v, state: v => state = v, seeks, cued, error: code => events.onError({data: code}),
    tick: () => { const pending = timers.splice(0); pending.forEach(fn => fn()); return pending.length; }};
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 40, 1); t.ready(); t.playing();
  t.position(80); t.buffering(); t.advance(14999);
  assert.equal(t.context.recoverStalledPlayback(15999), false);
  t.advance(2);
  assert.equal(t.context.recoverStalledPlayback(16001), true);
  assert.equal(t.loads.at(-1).startSeconds, 78, 'stalled stream resumes slightly before last position');
  t.buffering(); t.advance(20000);
  assert.equal(t.context.recoverStalledPlayback(36001), false, 'only one automatic retry per video session');
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 123, 1);
  assert.equal(t.loads.length, 0);
  t.ready();
  assert.equal(t.loads[0].startSeconds, 123);
  t.context.selectVideo('16LuvR2CARA', 123, 1);
  assert.equal(t.loads.length, 1, 'page-finished must not restart playback');
  assert.equal(t.context.playbackSnapshot(false), null, 'do not overwrite history before playback');
  t.playing(); t.position(200);
  assert.equal(t.context.playbackSnapshot(false).position, 200);
  t.id('anotherId01');
  assert.equal(t.context.playbackSnapshot(false), null, 'ignore recommendation/ad identity');
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 100, 1);
  t.context.playbackSnapshot(true);
  t.ready();
  assert.equal(t.loads.length, 0, 'closing before player ready must not start hidden playback');
  t.context.selectVideo('16LuvR2CARA', 250, 2);
  t.playing(); t.position(300);
  assert.equal(t.paused(), 1, 'first frame is held for buffering');
  assert.equal(t.plays(), 1, 'fully buffered video continues at once');
  const snapshot = t.context.playbackSnapshot(true);
  assert.equal(snapshot.session, 2);
  assert.equal(snapshot.position, 300);
  assert.equal(t.paused(), 2);
  t.playing();
  assert.equal(t.paused(), 3, 'late playing event stays paused in background');
  t.context.resumeTracking(); t.playing();
  assert.equal(t.paused(), 3);
  t.ended();
  assert.equal(t.context.playbackSnapshot(false).ended, true);
  t.context.selectVideo('16LuvR2CARA', 0, 3);
  assert.equal(t.context.playbackSnapshot(false), null, 'new profile/session has no old completion state');
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 0, 1); t.ready();
  assert.equal(t.muted(), true, 'fresh load starts muted');
  t.fraction(0.001); t.playing();
  assert.equal(t.paused(), 1, 'first frame is held');
  assert.equal(t.plays(), 0);
  t.tick();
  assert.equal(t.plays(), 0, 'still waiting for buffer');
  t.fraction(0.01); t.tick();
  assert.equal(t.plays(), 1, 'plays once 6 s are buffered ahead');
  assert.equal(t.muted(), false, 'sound returns with playback');
  t.playing();
  assert.equal(t.paused(), 1, 'later playing events are not held again');
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 0, 1); t.ready();
  t.fraction(0); t.playing(); t.advance(4000); t.tick();
  assert.equal(t.plays(), 1, 'slow network does not hold the start longer than 4 s');
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 0, 1); t.ready();
  t.fraction(0); t.playing(); t.context.togglePlayback();
  assert.equal(t.plays(), 1, 'OK skips the wait');
  assert.equal(t.tick(), 1); assert.equal(t.plays(), 1, 'pending check does not play twice');
}
{
  const calls = [];
  const t = setup({ended: (session, value) => calls.push(['ended', session, value]),
    error: (session, value) => calls.push(['error', session, value])});
  t.context.togglePlayback();
  assert.equal(t.plays() + t.paused(), 0, 'remote keys are ignored before the player is ready');
  t.context.selectVideo('16LuvR2CARA', 0, 7); t.ready();
  t.playing(); // fully buffered: the held first frame continues at once
  const paused = t.paused(), plays = t.plays();
  t.state(1); t.context.togglePlayback(); assert.equal(t.paused(), paused + 1, 'OK pauses a playing video');
  t.state(2); t.context.togglePlayback(); assert.equal(t.plays(), plays + 1, 'OK resumes a paused video');
  t.position(5); t.context.seekBy(-10); assert.equal(t.seeks.at(-1), 0, 'rewind stops at the start');
  t.position(595); t.context.seekBy(10); assert.equal(t.seeks.at(-1), 599, 'forward stops before the end');
  t.ended();
  t.error(150);
  assert.deepEqual(calls, [['ended', 7, 0], ['error', 7, 150]], 'the app hears end and errors of this session');
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 0, 1); t.ready(); t.playing();
  t.position(120); t.context.playbackSnapshot(false);
  const loads = t.loads.length;
  t.id('anotherId01'); t.playing();
  assert.equal(t.loads.length, loads + 1, 'a suggested video is replaced at once');
  assert.equal(t.loads.at(-1).videoId, '16LuvR2CARA', 'back to the allowed video');
  assert.equal(t.loads.at(-1).startSeconds, 120, 'where the child was');
  for (let i = 0; i < 10; i++) { t.id('anotherId01'); t.playing(); }
  assert.ok(t.loads.length <= loads + 5, 'endless switching stops instead of looping');
}
{
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 0, 1); t.ready(); t.playing(); t.ended();
  const loads = t.loads.length;
  t.id('anotherId01'); t.playing();
  assert.equal(t.loads.length, loads, 'after the end a tapped suggestion does not play');
  assert.equal(t.cued.at(-1).videoId, '16LuvR2CARA', 'the allowed video is shown again, paused');
}
console.log('Player tests passed: resume, duplicate initialization, identity, delayed ready, pause, session isolation, completion, smooth start, remote control, app callbacks, foreign videos blocked.');
