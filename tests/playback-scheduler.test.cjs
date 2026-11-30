const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const { runInNewContext } = require("node:vm");

const source = readFileSync(path.join(__dirname, "../web/playback-scheduler.js"), "utf8");

function setup() {
  let now = 0, sequence = 0, visible = true;
  const timers = new Map();
  const commands = [];
  const createScheduler = runInNewContext(source + "\ncreatePlaybackScheduler;", {
    performance: { now: () => now },
    setTimeout(callback, delay) {
      timers.set(++sequence, { callback, time: now + delay });
      return sequence;
    },
    clearTimeout(id) { timers.delete(id); },
  });
  const scheduler = createScheduler(() => visible, (track) => {
    scheduler.dispatch(track, command => commands.push(command));
  });
  return {
    scheduler, commands,
    setVisible(value) {
      visible = value;
      scheduler.arm();
    },
    advance(ms) {
      const target = now + ms;
      let next;
      while ((next = [...timers].find(([, timer]) => timer.time <= target))) {
        const [id, timer] = next;
        timers.delete(id);
        now = timer.time;
        timer.callback();
      }
      now = target;
    },
  };
}

test("coincident loops play in priority order, one at a time", () => {
  const { scheduler, commands, advance } = setup();
  for (const track of ["action", "expression", "voice", "costume"]) scheduler.toggle(track, true);
  advance(250);
  advance(200);
  assert.deepEqual(commands.map(command => command.track), ["costume"]);
  for (const track of ["costume", "voice", "expression"]) {
    const command = commands.at(-1);
    assert.equal(command.track, track);
    assert.ok(scheduler.accepts(command));
    scheduler.complete(command, track, undefined, true);
    advance(0);
  }
  assert.deepEqual(commands.map(command => command.track), ["costume", "voice", "expression", "action"]);
});

test("a reset invalidates old replies without stalling the new loop", () => {
  const { scheduler, commands, advance } = setup();
  scheduler.toggle("action", true);
  advance(250);
  const previous = commands[0];
  scheduler.reset();
  scheduler.toggle("action", true);
  advance(250);
  const current = commands[1];
  assert.ok(!scheduler.accepts(previous));
  assert.ok(scheduler.accepts(current));
  scheduler.complete(previous, "action", undefined, false);
  advance(2000);
  assert.equal(commands.length, 2);
  scheduler.complete(current, "action", undefined, true);
  advance(1600);
  assert.equal(commands.length, 3);
});

test("a hidden player pauses scheduling and resumes at its next overdue track", () => {
  const { scheduler, commands, advance, setVisible } = setup();
  scheduler.toggle("voice", true);
  setVisible(false);
  advance(1000);
  assert.equal(commands.length, 0);
  setVisible(true);
  advance(0);
  assert.equal(commands[0].track, "voice");
});

test("reset drops queued outfit changes and allows a newer change to run", async () => {
  const { scheduler } = setup();
  let finish;
  const gate = new Promise(resolve => { finish = resolve; });
  const calls = [];
  const first = scheduler.changeCostume(() => {
    calls.push("first");
    return gate;
  });
  await Promise.resolve();
  await Promise.resolve();
  const old = scheduler.changeCostume(() => calls.push("old"));
  scheduler.reset();
  const latest = scheduler.changeCostume(() => calls.push("latest"));
  finish();
  await Promise.all([first, old, latest]);
  assert.deepEqual(calls, ["first", "latest"]);
  assert.equal(scheduler.costumeChange, undefined);
});

test("nested workshop actions reuse their execution identity and expire after reset", () => {
  const { scheduler } = setup();
  let current = true;
  const request = { manual: true, current: () => current };
  const root = scheduler.guard(request);
  assert.equal(scheduler.guard(request), root);
  assert.equal(scheduler.guard(root), root);
  assert.equal(root.manual, true);
  assert.equal(root.current(), true);
  current = false;
  assert.equal(root.current(), false);
  current = true;
  scheduler.reset();
  assert.equal(root.current(), false);
  assert.equal(scheduler.guard({}).current(), true);
});
