const assert = require("node:assert/strict");
const { EventEmitter } = require("node:events");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");

const script = readFileSync(path.join(__dirname, "../web/viewer-runtime.js"), "utf8");

function setup() {
  const timers = new Map();
  let sequence = 0;
  const window = {};
  vm.runInNewContext(script, {
    window,
    PIXI: { live2d: { MotionPriority: { FORCE: 3 } } },
    setTimeout(run, delay) {
      timers.set(++sequence, { run, delay });
      return sequence;
    },
    clearTimeout(id) { timers.delete(id); },
  });

  let frameValue = 0.6;
  let savedValue;
  const core = {
    getParameterCount: () => 1,
    getParameterIndex: () => 0,
    getPartCount: () => 0,
    setParameterValueByIndex(index, value) { frameValue = value; },
    saveParameters() { savedValue = frameValue; },
  };
  const motion = {
    isLoop: () => true,
    _motionData: {
      duration: 2,
      curveCount: 1,
      curves: [{ type: 1, id: "Animated", segmentCount: 1, baseSegmentIndex: 0 }],
      segments: [{ segmentType: 0, basePointIndex: 0 }],
      points: [{ value: 1 }, { value: 0 }],
    },
  };
  const manager = Object.assign(new EventEmitter(), {
    groups: { idle: "Idle" },
    loadMotion: async () => motion,
    async startMotion(group) { this.emit("motionStart", group); return true; },
    stopAllMotions() {},
  });
  const internalModel = Object.assign(new EventEmitter(), { coreModel: core, motionManager: manager });
  const player = window.viewerRuntime.motionLayers({ internalModel }, {});
  return {
    player,
    readPose: () => ({ frameValue, savedValue }),
    async runDeadline(duration) {
      // Leave the SDK on an intermediate frame when the configured wall-clock timer fires.
      await new Promise(setImmediate);
      const timer = [...timers].find(([, entry]) => entry.delay === duration);
      assert.ok(timer, "the configured deadline was scheduled");
      timers.delete(timer[0]);
      timer[1].run();
    },
  };
}

test("an exact-duration follow-up sees the terminal pose even when rendering misses the last frame", async () => {
  const { player, runDeadline, readPose } = setup();
  const result = player.play({ motion: "transition", viewerGroup: "transition", followUpDelay: 2000 }, { holdEnd: true });
  await runDeadline(2000);
  assert.equal(await result, true);
  assert.deepEqual(readPose(), { frameValue: 0, savedValue: 0 });
});

test("timed playback commits the same terminal sample before it stops", async () => {
  const { player, runDeadline, readPose } = setup();
  const result = player.play({ motion: "transition", viewerGroup: "transition", motionDuration: 2000, waitForCompletion: true },
    { holdEnd: true });
  await runDeadline(2000);
  assert.equal(await result, true);
  assert.deepEqual(readPose(), { frameValue: 0, savedValue: 0 });
});

test("a deliberately shortened clip keeps its current pose", async () => {
  const { player, runDeadline, readPose } = setup();
  const result = player.play({ motion: "transition", viewerGroup: "transition", followUpDelay: 800 }, { holdEnd: true });
  await runDeadline(800);
  assert.equal(await result, true);
  assert.deepEqual(readPose(), { frameValue: 0.6, savedValue: undefined });
});

test("an explicitly interrupted clip does not overwrite the pose when its follow-up runs", async () => {
  const { player, runDeadline, readPose } = setup();
  const result = player.play({ motion: "transition", viewerGroup: "transition", followUpDelay: 2000 }, { holdEnd: true });
  await new Promise(setImmediate);
  player.stop(0);
  await runDeadline(2000);
  assert.equal(await result, true);
  assert.deepEqual(readPose(), { frameValue: 0.6, savedValue: undefined });
});
