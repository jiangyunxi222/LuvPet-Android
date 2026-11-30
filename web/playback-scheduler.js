"use strict";

const loopIntervals = Object.freeze({ costume: 35000, voice: 15000, expression: 8000, action: 1600 });

function createPlaybackScheduler(canRun, run) {
  const active = new Set();
  const deadlines = new Map();
  const guardedExecutions = new WeakMap();
  const priority = Object.keys(loopIntervals);
  const source = Math.random().toString(36).slice(2) + ":";
  let timer, inFlight, costumeChange;
  let sequence = 0, generation = 0;

  function arm() {
    clearTimeout(timer);
    if (costumeChange || inFlight || !deadlines.size || !canRun()) return;
    timer = setTimeout(tick, Math.max(0, Math.min(...deadlines.values()) - performance.now()));
  }

  function tick() {
    if (costumeChange || inFlight || !canRun()) return;
    const now = performance.now();
    // A wardrobe change takes precedence when tracks are due together.
    const track = priority.find(kind => deadlines.get(kind) <= now + 40);
    if (track) run(track, now);
    else arm();
  }

  function schedule(track, delay = loopIntervals[track]) {
    if (!active.has(track)) return;
    deadlines.set(track, performance.now() + delay);
    arm();
  }

  return {
    active,
    arm,
    schedule,
    get generation() { return generation; },
    get costumeChange() { return costumeChange; },
    toggle(track, enabled) {
      if (enabled) {
        active.add(track);
        schedule(track, 250);
      } else {
        active.delete(track);
        deadlines.delete(track);
        arm();
      }
    },
    dispatch(track, send) {
      deadlines.delete(track);
      inFlight = { track, token: source + (++sequence) };
      send(inFlight);
    },
    accepts(step) {
      if (!step?.token?.startsWith(source)) return true;
      if (inFlight?.token !== step.token) return false;
      if (active.has(step.track)) return true;
      inFlight = undefined;
      arm();
      return false;
    },
    complete(step, track, delay, current) {
      if (step && inFlight?.token === step.token) inFlight = undefined;
      if (current && (delay !== undefined || (step && !deadlines.has(step.track)))) {
        schedule(step?.track ?? track, delay);
      }
      arm();
    },
    async changeCostume(runChange) {
      const started = generation;
      const previous = costumeChange || Promise.resolve();
      const change = previous.catch(() => {}).then(() => {
        if (generation === started) return runChange();
      });
      costumeChange = change;
      try { await change; }
      finally { if (costumeChange === change) costumeChange = undefined; }
    },
    guard(execution = {}) {
      const previous = guardedExecutions.get(execution);
      if (previous) return previous;
      const started = generation;
      const guarded = Object.create(execution);
      guarded.current = () => generation === started && execution.current?.() !== false;
      guardedExecutions.set(execution, guarded);
      guardedExecutions.set(guarded, guarded);
      return guarded;
    },
    reset() {
      ++generation;
      clearTimeout(timer);
      inFlight = undefined;
      deadlines.clear();
      active.clear();
    },
  };
}
