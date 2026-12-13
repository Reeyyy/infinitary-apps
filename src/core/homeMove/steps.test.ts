import { moveShare } from "@shared/homeMove";
import { describe, expect, it } from "vitest";
import { MoveSteps, RATE_AFTER_MS, stepShares } from "./steps";

const GB = 1024 ** 3;

// INF-13037's approved plan, part move-panel: "tasks, list, last copy and
// start take 5% each; projects and the record copy share 80% by measured
// bytes, at least 5% each".
describe("a move's step shares", () => {
  it("gives the record's copy what projects too small for their share leave", () => {
    // The captain's own move: 2.3 GB of projects beside a 154.6 GB record.
    expect(stepShares({ projects: 3, projectBytes: 2.3 * GB, recordBytes: 154.6 * GB })).toEqual({
      tasks: 5,
      projects: 5,
      list: 5,
      copy: 75,
      last: 5,
      start: 5,
    });
  });

  it("splits 80 by bytes when both are large", () => {
    expect(stepShares({ projects: 2, projectBytes: 30 * GB, recordBytes: 50 * GB })).toMatchObject({
      projects: 30,
      copy: 50,
    });
  });
});

// The captain: the window "showed 2/3 "moving first task" for a long time when it was not doing that".
describe("a move's steps", () => {
  it("reads every earlier step done once a later one begins, with its end time", () => {
    let clock = 1_000;
    const steps = new MoveSteps(() => clock, { projects: 3 });
    steps.tasks(2, 3);
    clock = 5_000;
    steps.projects(1, 3);
    const [tasks, projects] = steps.snapshot().steps;
    expect(tasks).toMatchObject({ state: "done", fill: 1, endedAt: 5_000, done: 2, total: 3 });
    expect(projects).toMatchObject({ state: "now", startedAt: 5_000, done: 1, total: 3 });
  });

  it("says the copy's rate only after a minute of copying, as bytes a minute over its last two minutes", () => {
    let clock = 0;
    const steps = new MoveSteps(() => clock, { projects: 0, recordBytes: 10 * GB });
    steps.copied(0, 10 * GB, false);
    clock = 30_000;
    steps.copied(GB / 2, 10 * GB, false);
    expect(steps.snapshot().rate).toBeUndefined();
    clock = RATE_AFTER_MS;
    steps.copied(GB, 10 * GB, false);
    // 1 GB in the minute since the copy began.
    expect(steps.snapshot().rate).toBe(GB);
    clock = 4 * 60_000;
    steps.copied(2 * GB, 10 * GB, false);
    clock = 5 * 60_000;
    steps.copied(3 * GB, 10 * GB, false);
    // The window starts at 3 minutes, where the last sample read 1 GB: 2 GB over 2 minutes.
    expect(steps.snapshot().rate).toBe(GB);
  });

  it("counts a wait for the destination inside the window as nothing crossed, not as a slow copy", () => {
    let clock = 0;
    const steps = new MoveSteps(() => clock, { projects: 0, recordBytes: 100 * GB });
    for (let minute = 0; minute <= 3; minute += 1) {
      clock = minute * 60_000;
      steps.copied(minute * GB, 100 * GB, false);
    }
    steps.waiting(true);
    // Ten minutes away, then back for 30 seconds that cross 0.5 GB.
    clock = 13 * 60_000;
    steps.waiting(false);
    clock = 13.5 * 60_000;
    steps.copied(3.5 * GB, 100 * GB, false);
    // The last two minutes crossed 0.5 GB.
    expect(steps.snapshot().rate).toBe(GB / 4);
  });

  it("knows nothing of the steps a relaunched move did before it quit: done, with no count or time", () => {
    const steps = new MoveSteps(() => 7_000, { projects: 0 }, { resumed: true });
    const snapshot = steps.snapshot();
    expect(snapshot.startedAt).toBeUndefined();
    expect(snapshot.steps.slice(0, 5).map((step) => [step.state, step.endedAt, step.done])).toEqual(
      Array(5).fill(["done", undefined, undefined]),
    );
    expect(snapshot.steps[5]).toMatchObject({
      id: "start",
      state: "now",
      startedAt: 7_000,
      fill: 0,
    });
  });

  it("carries that the Secrets stay here on every snapshot", () => {
    const steps = new MoveSteps(() => 0, { projects: 0 }, { secretsStay: true });
    expect(steps.snapshot().secretsStay).toBe(true);
    expect(new MoveSteps(() => 0, { projects: 0 }).snapshot().secretsStay).toBeUndefined();
  });

  it("holds the bar where it was when a wait says the copy again with an older count", () => {
    const steps = new MoveSteps(() => 0, { projects: 0, recordBytes: 4 * GB });
    steps.copied(2 * GB, 4 * GB, false);
    const before = moveShare(steps.snapshot().steps);
    steps.waiting(true);
    steps.copied(GB, 4 * GB, false);
    expect(steps.snapshot().steps[3]).toMatchObject({ state: "waiting", bytes: 2 * GB });
    expect(moveShare(steps.snapshot().steps)).toBe(before);
  });

  it("marks the pause when the last copy begins and fills the start only once moved", () => {
    let clock = 0;
    const steps = new MoveSteps(() => clock, { projects: 0 });
    clock = 9_000;
    steps.listed(0, true);
    expect(steps.snapshot().pausedAt).toBe(9_000);
    steps.copied(100, 100, true);
    steps.begin("start");
    expect(moveShare(steps.snapshot().steps)).toBe(0.95);
    steps.moved();
    expect(moveShare(steps.snapshot().steps)).toBe(1);
  });
});
