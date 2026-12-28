const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync('app/src/main/assets/player.js', 'utf8');
function setup() {
  let events, id = '', position = 0, duration = 600, paused = 0, now = 1000, fraction = 1, plays = 0, muted = false;
  const loads = [], timers = [], cued = [];
  const fake = {
    loadVideoById(args) { loads.push(args); id = args.videoId; position = args.startSeconds; },
    stopVideo() { paused++; }, cueVideoById(args) { cued.push(args); id = args.videoId; }, pauseVideo() { paused++; }, playVideo() { plays++; },
    mute() { muted = true; }, unMute() { muted = false; }, getVideoLoadedFraction() { return fraction; },
    getVideoData() { return {video_id: id}; },
    getCurrentTime() { return position; }, getDuration() { return duration; }
  };
  const context = vm.createContext({Date: {now: () => now}, setTimeout: fn => timers.push(fn), YT: {Player: function(_, config) { events = config.events; return fake; }}});
  vm.runInContext(script, context);
  context.onYouTubeIframeAPIReady();
  return {context, loads, ready: () => events.onReady(), playing: () => events.onStateChange({data: 1}),
    buffering: () => events.onStateChange({data: 3}), advance: ms => now += ms,
    ended: () => events.onStateChange({data: 0}), position: v => position = v, id: v => id = v,
    paused: () => paused, plays: () => plays, muted: () => muted, fraction: v => fraction = v, cued,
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
  const t = setup();
  t.context.selectVideo('16LuvR2CARA', 0, 1); t.ready(); t.playing();
  t.position(120); t.context.playbackSnapshot(false);
  const loads = t.loads.length;
  t.id('anotherId01'); t.playing();
  assert.equal(t.loads.at(-1).videoId, '16LuvR2CARA', 'a suggested video is replaced by the allowed one');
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
{
  const t = setup(), calls = [];
  t.context.BVPlayer = {ended: session => calls.push(session)};
  t.context.selectVideo('16LuvR2CARA', 0, 7); t.ready(); t.ended();
  assert.deepEqual(calls, [], 'nothing is reported before the video played');
  t.playing(); t.ended();
  assert.deepEqual(calls, [7], 'the app learns that this session ended');
  t.context.selectVideo('anotherId01', 0, 8);
  assert.equal(t.loads.at(-1).videoId, 'anotherId01', 'the next video loads at once');
  t.playing(); t.ended();
  assert.deepEqual(calls, [7, 8]);
}
console.log('Player tests passed: resume, duplicate initialization, identity, delayed ready, pause, session isolation, completion, smooth start, foreign videos blocked.');
