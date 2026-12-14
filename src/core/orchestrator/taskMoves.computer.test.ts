/**
 * A started task's moves to another computer as `TaskMoves` drives them
 * (docs/helper.md, "Moving a started task"): at a safe pause, with its key,
 * branch, working copy and record kept. A Move from a sign-in card is
 * taskMoves.test.ts's.
 * Each case drives a real CrewSupervisor through the crew harness
 * (tests/helpers/crewHarness.ts) and reads what it answers, the cards and the record.
 * The moves to another computer drive real git.
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { rm } from "node:fs/promises";
import { dirname, join } from "node:path";
import type { Card } from "@shared/cards";
import { HERE } from "@shared/deviceNames";
import * as m from "@shared/i18n/messages.generated";
import type { AwayCopy } from "@shared/placement";
import { computerMoveLine, leftBehindLine } from "@shared/recordBar";
import { RUNS_ON_THIS_MAC } from "@shared/repos";
import type { TaskBrowserFact } from "@shared/taskBrowser";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  type FakeCrewmate,
  fakeCrewmate,
  fakeCrewTimersEachTest,
  intentOf,
  reboot,
  setup,
  typedReview,
} from "../../../tests/helpers/crewHarness";
import { deferred } from "../../../tests/helpers/deferred";
import { noSurfaceProof } from "../../../tests/helpers/liveValidation";
import { scratchDir } from "../../../tests/helpers/scratchDirs";
import { seedDelivery } from "../../../tests/helpers/taskDelivery";
import { crewmateEvidenceDir } from "../paths";
import { PI_CONTROL_PROFILE } from "../pi/controlProfile";
import type { CrewMachines } from "../placed/crewMachines";
import type { SessionSpec } from "../session/session";
import type { TaskRecord } from "../storage/taskRecords";
import type { TaskService } from "../tasks/taskService";
import { git } from "../workspace/git";
import { packWork, unpackWork } from "../workspace/workMove";
import type {
  DependencyInstall,
  WorkspaceService as RealWorkspaceService,
} from "../workspace/workspaceService";
import { QUIT_SETTLE_MS } from "./crewRuntime";
import type { CrewSupervisor } from "./crewSupervisor";
import type { CrewSupervisorOptions } from "./crewSupervisorOptions";

// This file chains real git and is not about the utility-QoS clamp, so what
// the product spawns runs at this run's own priority (tests/helpers/unclampedQos.ts).
vi.mock("../utilityQos", async (importOriginal) =>
  (await import("../../../tests/helpers/unclampedQos")).unclampedQos(importOriginal),
);

fakeCrewTimersEachTest();

/**
 * INF-1713, the captain: "this task is only about moving a task from one
 * machine to another". A started task moves to another computer at a safe
 * pause and keeps its key, branch, uncommitted work and files; a move that
 * does not finish leaves it where it was.
 */
// Integration budget (docs/test-cohorts.md): real git, the slowest test
// (worker to worker, two moves) 2.112 s on the Mac mini.
describe("a started task moves to another computer (INF-1713, real git)", {
  timeout: 10_000,
}, () => {
  const movingFixtures: {
    supervisor: CrewSupervisor;
    workspace: RealWorkspaceService;
    tasks: TaskService;
  }[] = [];
  afterEach(async () => {
    for (const { supervisor, workspace, tasks } of movingFixtures.splice(0)) {
      await supervisor.disposeAll();
      // Quit is bounded. Drain actual move work before its pool, but do not
      // ask this stopped launch to reopen a durably deferred conversation.
      await movesFinished(tasks, supervisor);
      await workspace.poolSettled();
      await workspace.deletionsSettled();
    }
  });
  function movesFinished(tasks: TaskService, supervisor: CrewSupervisor): Promise<void> {
    return vi.waitFor(() => {
      const unfinished = tasks.list().filter((task) => {
        const move = task.shape?.computer_move;
        if (!move || move.phase === "waiting") return false;
        // A committed move cannot retire its source until it reopens. Once
        // this launch's operation ends, that record belongs to the next one.
        // An install still in flight remains busy, even after bounded quit.
        if (
          move.phase === "retiring" &&
          (move.restartFrom !== undefined || move.preparing) &&
          !supervisor.sessions.conversationBusy(task.id)
        )
          return false;
        return true;
      });
      expect(unfinished.map((task) => task.id)).toEqual([]);
    }, REAL_GIT_WAIT);
  }
  beforeEach(() => {
    vi.useRealTimers();
  });
  const REAL_GIT_WAIT = { timeout: 8_000, interval: 25 };
  const MINI = "mini-device";
  const author = ["-c", "user.name=T", "-c", "user.email=t@l"];

  const AIR = "air-device";
  const NAMES: Record<string, string> = { [MINI]: "Kun's Mac mini", [AIR]: "Kun's MacBook Air" };

  /**
   * A project with an origin, a task started here, and two computers that
   * take moves: the Mac mini and the MacBook Air. `moveIn` says how a
   * computer takes the work: it fails before copying, fails after it
   * copied (its answer lost on the way), or waits until `arrive` lets it,
   * `copied` once its copy is whole.
   */
  async function startedHere(
    options: {
      moveIn?: "fail" | "fail-after-copy" | "wait";
      bootFails?: boolean;
      /** Runs while a conversation opens there, before that computer answers. */
      opening?: () => void;
      install?: () => Promise<DependencyInstall>;
      retire?: () => Promise<void>;
      browser?: { current: TaskBrowserFact | undefined; withCaptain?: boolean };
      crewmates?: FakeCrewmate[];
      /** Whether a command the task started still runs, as the home's job list and lines read it. */
      jobs?: { running: boolean };
      /** The home telling a computer's line its moving list changed. */
      moveChangedLine?: CrewSupervisorOptions["moveChangedLine"];
    } = {},
  ) {
    const crewmate = fakeCrewmate();
    const boots = [MINI, AIR, MINI].map((machine, n) =>
      fakeCrewmate({
        sessionId: `s-${machine}-${n}`,
        resume: { backend: "pi", sessionFile: `/${machine}/s-${n}.jsonl` },
      }),
    );
    const boot = boots[0] as FakeCrewmate;
    const root = scratchDir("infinitary-move-there-");
    const thereOf = (machine: string) => join(root, machine);
    const there = thereOf(MINI);
    const opened: SessionSpec[] = [];
    let bootFails = options.bootFails === true;
    const factory = {
      backend: "pi" as const,
      controlProfile: PI_CONTROL_PROFILE,
      open: async (spec: SessionSpec) => {
        if (bootFails) {
          bootFails = false;
          throw new Error("Kun's Mac mini did not answer in time");
        }
        opened.push(spec);
        const boot = boots[opened.length - 1] as FakeCrewmate;
        options.opening?.();
        return boot;
      },
    };
    const arrive = deferred<void>();
    const copied = deferred<void>();
    const moveIn = vi.fn(
      async (
        machine: string,
        _taskId: string,
        _attempt: string,
        input: { repoId: string | null; head: string; branch: string; pack: string },
      ) => {
        if (options.moveIn === "fail") throw new Error("the Mac mini's disk is full");
        // The computer's own side: a copy of the project at the moved
        // commit, with the pack unpacked into it and its task folders.
        const work = join(thereOf(machine), "work");
        await git(root, ["clone", "--quiet", h.repo.path, work]);
        await git(work, ["checkout", "--quiet", "-B", input.branch, input.head]);
        await unpackWork(work, input.pack, { evidence: join(thereOf(machine), "evidence") });
        copied.resolve();
        // A computer that holds the work but has not answered yet.
        if (options.moveIn === "wait") await arrive.promise;
        if (options.moveIn === "fail-after-copy")
          throw new Error("the answer from Kun's Mac mini was lost on the way");
        return { cwd: work, branch: input.branch };
      },
    );
    // A computer's own side of packing: its copy and folders, as it holds them.
    const moveOut = vi.fn(
      async (machine: string, _taskId: string, _attempt: string, pack: string) => {
        const { manifest } = await packWork(
          join(thereOf(machine), "work"),
          h.branch,
          { evidence: join(thereOf(machine), "evidence") },
          pack,
        );
        // Its branch comes home first, as the real one's bundle brings it.
        await git(h.repo.path, [
          "fetch",
          "--quiet",
          join(thereOf(machine), "work"),
          `${h.branch}:refs/heads/${h.branch}`,
        ]);
        return { head: manifest.head, branch: manifest.branch, repoDir: h.repo.path };
      },
    );
    // That computer's side of letting a copy go: its working copy and the
    // task's folders there are removed for good (the real owners' removal is
    // placedWorkingCopies.test.ts's move journey).
    const retireMoved = vi.fn(async (machine: string) => {
      await options.retire?.();
      await rm(thereOf(machine), { recursive: true, force: true });
    });
    const install = vi.fn(
      options.install ?? (async (): Promise<DependencyInstall> => ({ outcome: "skipped" })),
    );
    const reach: Record<string, boolean> = { mini: true, air: true };
    /** When the Mac mini came back and began catching up, while it has not yet. */
    const catchingUp: { mini?: number } = {};
    const machines = {
      computers: () => [MINI, AIR],
      ready: (id: string) => (id === AIR ? reach.air : reach.mini),
      catchingUpSince: (id: string) => (id === MINI ? catchingUp.mini : undefined),
      takesMoves: () => true,
      nameOf: (id: string) => NAMES[id],
      placeOf: (id: string) => ({ label: NAMES[id], where: `on ${NAMES[id]}` }),
      signInWait: () => undefined,
      folders: (id: string) => ({
        work: join(thereOf(id), "work"),
        sessions: join(thereOf(id), "sessions"),
      }),
      factories: () => ({ pi: factory, claude: { ...factory, backend: "claude" as const } }),
      served: async () => ({ accounts: { has: () => true }, modelAccounts: { has: () => true } }),
      servingAccount: () => undefined,
      accountOf: () => undefined,
      signInsOf: async () => null,
      cutOffOf: () => undefined,
      knows: () => false,
      install,
      moveIn,
      moveOut,
      retireMoved,
      // What this Mac holds of the task's branch (the real read is
      // placedWorkingCopies.test.ts's): the commit its repository names.
      homeCopy: async (taskId: string) => {
        const branch = h.tasks.get(taskId)?.branch ?? "";
        const head = await git(h.repo.path, [
          "rev-parse",
          "--verify",
          "--quiet",
          `refs/heads/${branch}`,
        ]).catch(() => "");
        const known = h.tasks.get(taskId)?.shape?.home_copy;
        return head
          ? {
              head,
              ...(known?.sha === head ? { at: known.at } : {}),
              branch,
              repoDir: h.repo.path,
            }
          : undefined;
      },
    } as unknown as CrewMachines;
    const browser = options.browser;
    const h0 = setup(crewmate, {
      realWorkspace: true,
      machines,
      ...(options.crewmates ? { crewmates: options.crewmates } : {}),
      ...(options.jobs ? { hasRunningJobs: () => options.jobs?.running === true } : {}),
      ...(options.moveChangedLine ? { moveChangedLine: options.moveChangedLine } : {}),
      ...(browser
        ? {
            browsers: {
              forTask: () => undefined,
              fact: () => browser.current,
              withCaptain: () => browser.withCaptain === true,
              requestHelp: async () => ({ ok: false, text: "no browser" }),
              takeControl: async () => ({ ok: false, text: "no browser" }),
            } as unknown as CrewSupervisorOptions["browsers"],
          }
        : {}),
    });
    movingFixtures.push({
      supervisor: h0.supervisor,
      workspace: h0.realWorkspace as RealWorkspaceService,
      tasks: h0.tasks,
    });
    const { repo } = await h0.repos.setup({ kind: "init", name: "meter" });
    writeFileSync(join(repo.path, "meter.ts"), "export const unit = 'kWh';\n");
    await git(repo.path, ["add", "meter.ts"]);
    await git(repo.path, [...author, "commit", "--quiet", "-m", "chore: start"]);
    const remote = join(scratchDir("infinitary-move-origin-"), "origin.git");
    await git(dirname(remote), ["init", "--bare", "--initial-branch=main", remote]);
    h0.repos.configure(repo.id, { origin: remote, delivery: "direct-pr" });
    const h = {
      ...h0,
      crewmate,
      boot,
      boots,
      opened,
      moveIn,
      moveOut,
      retireMoved,
      install,
      arrive,
      copied,
      machines,
      repo,
      there,
      thereOf,
      reach,
      catchingUp,
      taskId: "",
      /** The branch its start named, which every move keeps. */
      branch: "",
    };
    const { taskId } = await h.supervisor.intake.commission({
      title: "Fix the meter",
      intent: intentOf("Fix the meter's unit."),
      repoId: repo.id,
    });
    h.taskId = taskId;
    await vi.waitFor(() => expect(crewmate.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    const cwd = h.tasks.get(taskId)?.worktreeDir ?? "";
    h.branch = h.tasks.get(taskId)?.branch ?? "";
    writeFileSync(join(cwd, "meter.ts"), "export const unit = 'Wh';\n");
    await git(cwd, [...author, "commit", "--quiet", "-am", "fix: meter unit"]);
    writeFileSync(join(cwd, "staged.ts"), "export const staged = true;\n");
    await git(cwd, ["add", "staged.ts"]);
    writeFileSync(join(cwd, "meter.ts"), "export const unit = 'mWh';\n");
    writeFileSync(join(cwd, "notes.md"), "untracked notes\n");
    mkdirSync(crewmateEvidenceDir(h.paths, taskId), { recursive: true });
    writeFileSync(join(crewmateEvidenceDir(h.paths, taskId), "before.txt"), "evidence\n");
    return { ...h, taskId, cwd };
  }

  it("waits for the turn to end, keeps working here while it waits, and carries the work to the Mac mini", async () => {
    const h = await startedHere();
    const asked = await h.supervisor.moves.requestComputerMove(
      h.taskId,
      "Kun's Mac mini",
      "captain",
    );
    expect(asked.ok).toBe(true);
    expect(asked.text).toContain("once its crewmate's current turn ends");
    expect(h.supervisor.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord)).toEqual({
      computerMove: {
        from: HERE.this,
        to: "Kun's Mac mini",
        state: "waiting",
        waitingFor: ["its crewmate's current turn ends"],
        messages: "reach",
      },
    });
    // The Mac mini goes out of reach: the turn ends on its own, and the
    // task does not move until it is back. A waiting move holds no turn
    // (INF-7437): a steer meanwhile starts its next turn here, and the move
    // then waits for that turn too.
    h.reach.mini = false;
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.crewmate.promptCalls).toHaveLength(2), REAL_GIT_WAIT);
    expect(h.crewmate.promptCalls[1]).toContain("Check the header too.");
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.supervisor.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord)).toEqual({
      computerMove: {
        from: HERE.this,
        to: "Kun's Mac mini",
        state: "waiting",
        waitingFor: ["its crewmate's current turn ends", "Kun's Mac mini is in reach"],
        messages: "reach",
      },
    });
    h.reach.mini = true;
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.moveIn).not.toHaveBeenCalled();
    h.crewmate.finishPrompt();

    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect(h.crewmate.promptCalls).toHaveLength(2);
    const work = join(h.there, "work");
    expect(await git(work, ["log", "-1", "--format=%s"])).toBe("fix: meter unit");
    expect(await git(work, ["diff", "--cached", "--name-only"])).toBe("staged.ts");
    expect(readFileSync(join(work, "meter.ts"), "utf8")).toBe("export const unit = 'mWh';\n");
    expect(readFileSync(join(work, "notes.md"), "utf8")).toBe("untracked notes\n");
    expect(readFileSync(join(h.there, "evidence", "before.txt"), "utf8")).toBe("evidence\n");
    expect(h.tasks.get(h.taskId)).toMatchObject({
      status: "active",
      worktreeDir: "",
      branch: h.branch,
    });
    expect(existsSync(h.cwd)).toBe(false);
    expect(h.opened).toHaveLength(1);
    expect(h.opened[0]).toMatchObject({ machine: MINI });
    // Never the conversation it left here.
    expect(JSON.stringify(h.opened[0])).not.toContain("s1.jsonl");
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the footer too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[0]).toContain("your task moved to Kun's Mac mini");
    expect(h.boot.promptCalls[0]).toContain("Check the footer too.");
    const notes = h.tasks.timeline(h.taskId).map((event) => event.text);
    expect(notes).toContain(
      `the captain moved it from ${HERE.this} to Kun's Mac mini; it keeps its key, branch, working copy and files`,
    );
    expect(notes).toContain(`the working copy it left on ${HERE.this} was removed`);
    await h.supervisor.disposeAll();
  });

  it("moves at the turn's end before a job result that came in during that turn, which reaches the new conversation", async () => {
    // INF-7437: the move still claims the safe pause; a message waiting at
    // that boundary never starts a new turn here ahead of it.
    const h = await startedHere();
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.supervisor.watch.deliverJobResult(h.taskId, {
      facts: {
        kind: "job-exit",
        to: "crewmate",
        jobId: "j1",
        command: "pnpm test meter",
        exitCode: 0,
        durationMs: 1000,
      },
    });
    h.crewmate.finishPrompt();
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[0]).toContain("pnpm test meter");
    expect(h.crewmate.promptCalls).toHaveLength(1);
    await h.supervisor.disposeAll();
  });

  it("moves before a job's exit reaches an idle crewmate, which hears it on the new computer", async () => {
    // The captain's approved plan for long heavy-run line waits, part 3: a heavy run
    // the line refused for the move ends its command, and that exit must not wake
    // the crewmate to run it again on the computer it leaves.
    const jobs = { running: true };
    const h = await startedHere({ jobs });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    expect(h.tasks.get(h.taskId)?.shape?.computer_move?.phase).toBe("waiting");
    jobs.running = false;
    h.supervisor.watch.deliverJobResult(h.taskId, {
      facts: {
        kind: "job-exit",
        to: "crewmate",
        jobId: "j1",
        command: "infinitary-load-axi run --processors 6 --memory-mib 10240 -- pnpm test",
        exitCode: 1,
        durationMs: 2000,
      },
    });
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[0]).toContain("infinitary-load-axi run");
    expect(h.crewmate.promptCalls).toHaveLength(1);
    await h.supervisor.disposeAll();
  });

  it("cancels a move that has not started crossing, and the task carries on where it is", async () => {
    const h = await startedHere();
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    expect(await h.supervisor.moves.cancelComputerMove(h.taskId, "captain")).toEqual({
      ok: true,
      text: `${h.tasks.get(h.taskId)?.key} "Fix the meter" stays on ${HERE.this}.`,
    });
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    expect(h.crewmate.promptCalls.at(-1)).toContain("Check the header too.");
    expect(h.moveIn).not.toHaveBeenCalled();
    expect(h.tasks.get(h.taskId)).toMatchObject({ deviceId: null, worktreeDir: h.cwd });
    await h.supervisor.disposeAll();
  });

  // The captain's approved plan for long heavy-run line waits, part 3: the line the task
  // leaves hears of the move and of its cancel at once, not at its next load round.
  it("tells the line the task leaves at once when its move is asked and when it is cancelled", async () => {
    const moveChangedLine = vi.fn((_computerId: string) => ({
      confirmed: Promise.resolve(true),
      applied: Promise.resolve(),
    }));
    const h = await startedHere({ moveChangedLine });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    expect(moveChangedLine.mock.calls).toEqual([[RUNS_ON_THIS_MAC]]);
    expect((await h.supervisor.moves.cancelComputerMove(h.taskId, "captain")).ok).toBe(true);
    expect(moveChangedLine.mock.calls).toEqual([[RUNS_ON_THIS_MAC], [RUNS_ON_THIS_MAC]]);
    // Confirmed at once, the cancel keeps nothing waiting on the task.
    expect(h.tasks.get(h.taskId)?.shape?.move_cancel).toBeUndefined();
    expect(
      h.supervisor.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord).computerMove,
    ).toBeUndefined();
    h.crewmate.finishPrompt();
    await h.supervisor.disposeAll();
  });

  // The captain's choice on the review of this part: a move or its cancel counts only
  // once the line it leaves confirmed it; until then the answer says so, the move does
  // not look for its pause, and what waits for the crewmate stays.
  it("holds a move its source line has not answered yet on every look, and moves once that line answers", async () => {
    const confirmed = deferred<boolean>();
    const applied = deferred<void>();
    const moveChangedLine = vi.fn((_computerId: string) => ({
      confirmed: confirmed.promise,
      applied: applied.promise,
    }));
    const h = await startedHere({ moveChangedLine });
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    const handle = `${record().key} "Fix the meter"`;
    const asked = h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain");
    // Before the line's first reply: the record already holds the move back.
    await vi.waitFor(() => expect(moveChangedLine).toHaveBeenCalled());
    expect(record().shape?.computer_move).toMatchObject({ phase: "waiting", unconfirmed: true });
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    await h.supervisor.moves.driveComputerMoves();
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(h.moveIn).not.toHaveBeenCalled();
    const view = h.supervisor.moves.computerMoveFacts(record()).computerMove;
    expect(view?.waitingFor).toEqual([`${HERE.this} confirms the move`]);
    confirmed.resolve(false);
    expect(await asked).toEqual({
      ok: true,
      text: `Asked to move ${handle} to Kun's Mac mini; ${HERE.this} has not confirmed it yet, so it has not moved and its heavy runs there keep their places until ${HERE.this} answers.`,
    });
    expect(h.moveIn).not.toHaveBeenCalled();
    applied.resolve();
    await vi.waitFor(() => expect(record().deviceId).toBe(MINI), REAL_GIT_WAIT);
    await h.supervisor.disposeAll();
  });

  it("asks the line again after a restart for a move it never confirmed, and moves only once it answers", async () => {
    const unanswered = vi.fn((_computerId: string) => ({
      confirmed: Promise.resolve(false),
      applied: new Promise<void>(() => {}),
    }));
    const h = await startedHere({ moveChangedLine: unanswered });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await h.supervisor.disposeAll();

    const applied = deferred<void>();
    const moveChangedLine = vi.fn((_computerId: string) => ({
      confirmed: Promise.resolve(false),
      applied: applied.promise,
    }));
    const { fresh } = relaunched(h, { moveChangedLine });
    await fresh.moves.driveComputerMoves();
    expect(moveChangedLine.mock.calls).toEqual([[RUNS_ON_THIS_MAC]]);
    await fresh.moves.driveComputerMoves();
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(moveChangedLine).toHaveBeenCalledTimes(1);
    expect(h.moveIn).not.toHaveBeenCalled();
    expect(h.tasks.get(h.taskId)?.shape?.computer_move).toMatchObject({ unconfirmed: true });
    applied.resolve();
    await vi.waitFor(() => expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI), REAL_GIT_WAIT);
    await fresh.disposeAll();
  });

  it("holds what waits for the crewmate while the line it stays on has not confirmed the cancel", async () => {
    const cancelApplied = deferred<void>();
    const moveChangedLine = vi.fn((_computerId: string) =>
      moveChangedLine.mock.calls.length === 1
        ? { confirmed: Promise.resolve(true), applied: Promise.resolve() }
        : { confirmed: Promise.resolve(false), applied: cancelApplied.promise },
    );
    const h = await startedHere({ moveChangedLine });
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    const handle = `${record().key} "Fix the meter"`;
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    expect(await h.supervisor.moves.cancelComputerMove(h.taskId, "captain")).toEqual({
      ok: true,
      text: `Asked to cancel ${handle}'s move; ${HERE.this} has not confirmed the cancel yet, so its heavy runs there are refused and messages to it wait until ${HERE.this} answers.`,
    });
    const said = () =>
      h.tasks
        .timeline(h.taskId)
        .map((event) => (event.data as { said?: { m: string } } | undefined)?.said?.m);
    expect(said()).toContain("crewmateMoveCancelAsked");
    expect(said()).not.toContain("crewmateMoveCancelled");
    const view = h.supervisor.moves.computerMoveFacts(record()).computerMove;
    expect(view).toEqual({
      from: HERE.this,
      to: "Kun's Mac mini",
      state: "waiting",
      waitingFor: [],
      cancelling: true,
      messages: "wait",
    });
    expect(view && computerMoveLine(view)).toBe(m.recordMoveCancelling({ computer: HERE.this }));
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "recorded-held",
    );
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.crewmate.promptCalls).toHaveLength(1);
    cancelApplied.resolve();
    await vi.waitFor(() => expect(h.crewmate.promptCalls).toHaveLength(2));
    expect(h.crewmate.promptCalls[1]).toContain("Check the header too.");
    expect(record().shape?.move_cancel).toBeUndefined();
    expect(said()).toContain("crewmateMoveCancelConfirmed");
    expect(h.supervisor.moves.computerMoveFacts(record()).computerMove).toBeUndefined();
    expect(h.moveIn).not.toHaveBeenCalled();
    await h.supervisor.disposeAll();
  });

  it("lets a cancel's late answer settle nothing once the move is asked again", async () => {
    const cancelConfirmed = deferred<boolean>();
    const cancelApplied = deferred<void>();
    const againApplied = deferred<void>();
    const answers = [
      { confirmed: Promise.resolve(true), applied: Promise.resolve() },
      { confirmed: cancelConfirmed.promise, applied: cancelApplied.promise },
      { confirmed: Promise.resolve(false), applied: againApplied.promise },
    ];
    const moveChangedLine = vi.fn(
      (_computerId: string) =>
        answers[moveChangedLine.mock.calls.length - 1] as (typeof answers)[0],
    );
    const h = await startedHere({ moveChangedLine });
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    const cancelled = h.supervisor.moves.cancelComputerMove(h.taskId, "captain");
    await vi.waitFor(() => expect(moveChangedLine).toHaveBeenCalledTimes(2));
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    expect(record().shape?.move_cancel).toBeUndefined();
    // The cancel's own first reply comes only now, after the move was asked again.
    cancelConfirmed.resolve(true);
    expect(await cancelled).toEqual({
      ok: true,
      text: `${record().key} "Fix the meter"'s move was asked for again before ${HERE.this} confirmed the cancel, so that move stands.`,
    });
    const lane = vi.spyOn(h.supervisor.watch, "deliverLane");
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    // The reply that carries the move asked again answers the cancel's order too.
    cancelApplied.resolve();
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(lane).not.toHaveBeenCalled();
    expect(record().shape?.computer_move).toMatchObject({ phase: "waiting", unconfirmed: true });
    expect(h.moveIn).not.toHaveBeenCalled();
    againApplied.resolve();
    await vi.waitFor(() => expect(record().deviceId).toBe(MINI), REAL_GIT_WAIT);
    await h.supervisor.disposeAll();
  });

  it("leaves the task and its work where they were when the destination cannot take it", async () => {
    const h = await startedHere({ moveIn: "fail" });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "firstmate")).ok).toBe(
      true,
    );
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined(),
      REAL_GIT_WAIT,
    );
    expect(h.retireMoved).toHaveBeenCalledWith(MINI, h.taskId);
    expect(h.tasks.get(h.taskId)).toMatchObject({ deviceId: null, worktreeDir: h.cwd });
    expect(readFileSync(join(h.cwd, "meter.ts"), "utf8")).toBe("export const unit = 'mWh';\n");
    expect(h.tasks.timeline(h.taskId).map((event) => event.text)).toContain(
      `its move to Kun's Mac mini did not finish: the Mac mini's disk is full. It stays on ${HERE.this}`,
    );
    await h.supervisor.steer.steerCrewmate(h.taskId, "carry on");
    await vi.waitFor(
      () => expect(h.crewmate.promptCalls.at(-1)).toContain("carry on"),
      REAL_GIT_WAIT,
    );
    expect(h.opened).toHaveLength(0);
    await h.supervisor.disposeAll();
  });

  /** The next launch: a new supervisor over the same record, inbox and computers. */
  function relaunched(
    h: Awaited<ReturnType<typeof startedHere>>,
    extra: Partial<CrewSupervisorOptions> = {},
  ) {
    const reopened = fakeCrewmate();
    const fresh = reboot(
      h,
      vi.fn(async () => reopened),
      {
        workspace: h.realWorkspace as RealWorkspaceService,
        machines: h.machines,
        ...extra,
      },
    );
    fresh.setFirstmateHooks({ notifyOp: vi.fn(), retryConverse: vi.fn() });
    return { fresh, reopened };
  }

  // Review INF-1772 R11, the captain: "Add the missing tests". The checks below
  // are the ones it named: worker to worker, a quit, a lost answer, a stale
  // message, a move that waits across a quit, a waiting card, and a failure
  // after the work started copying; R3, R4, R5 and R9 are the review's fixes.

  it("moves from one computer that runs work to another, and removes the copy it left", async () => {
    const h = await startedHere();
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "firstmate")).ok).toBe(
      true,
    );
    await h.supervisor.watch.sweepGates(Date.now());
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(AIR);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect(h.moveOut).toHaveBeenCalledWith(
      MINI,
      h.taskId,
      expect.any(String),
      expect.any(String),
      undefined,
    );
    const work = join(h.thereOf(AIR), "work");
    expect(await git(work, ["log", "-1", "--format=%s"])).toBe("fix: meter unit");
    expect(await git(work, ["diff", "--cached", "--name-only"])).toBe("staged.ts");
    expect(readFileSync(join(work, "meter.ts"), "utf8")).toBe("export const unit = 'mWh';\n");
    expect(readFileSync(join(work, "notes.md"), "utf8")).toBe("untracked notes\n");
    expect(readFileSync(join(h.thereOf(AIR), "evidence", "before.txt"), "utf8")).toBe("evidence\n");
    expect(h.retireMoved).toHaveBeenLastCalledWith(MINI, h.taskId);
    expect(existsSync(h.thereOf(MINI))).toBe(false);
    expect(h.opened.map((spec) => spec.machine)).toEqual([MINI, AIR]);
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.boots[1]?.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boots[1]?.promptCalls[0]).toContain("your task moved to Kun's MacBook Air");
    expect(h.boot.promptCalls).toHaveLength(0);
    await h.supervisor.disposeAll();
  });

  /**
   * The task on the Mac mini, with what this Mac brought home of its branch
   * and work only the Mac mini holds since: a later commit and an edit.
   */
  async function onMiniWithWorkThere(options: Parameters<typeof startedHere>[0] = {}) {
    const h = await startedHere(options);
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    const work = join(h.thereOf(MINI), "work");
    // A turn's end brought its branch home (`bringBranchHome`, which records it).
    await git(h.repo.path, ["fetch", "--quiet", work, `${h.branch}:refs/heads/${h.branch}`]);
    const held = await git(h.repo.path, ["rev-parse", `refs/heads/${h.branch}`]);
    const broughtAt = Date.now() - 3 * 60 * 60 * 1000;
    h.tasks.placement.recordHomeCopy(h.taskId, { sha: held, at: broughtAt });
    writeFileSync(join(work, "header.ts"), "export const header = 'Meter';\n");
    await git(work, ["add", "header.ts"]);
    await git(work, [...author, "commit", "--quiet", "-m", "feat: only on the mini"]);
    writeFileSync(join(work, "meter.ts"), "export const unit = 'only on the mini';\n");
    return { ...h, held, broughtAt };
  }

  it("moves a task off a computer out of reach from the commit this Mac holds, only after saying what stays behind", async () => {
    // INF-4835, the captain: "Continue the same task there from what your
    // main Mac holds, after saying what stays behind".
    const h = await onMiniWithWorkThere();
    h.reach.mini = false;
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    const line = leftBehindLine(
      "Kun's Mac mini",
      h.held,
      { at: h.broughtAt, now: Date.now() },
      HERE.this,
    );
    expect(line).toContain("brought here 3 hours ago");
    // The record offers the move, and the crew line says how it would go.
    expect(h.supervisor.moves.computerMoveFacts(record())).toEqual({ movable: true });
    expect(h.supervisor.moves.awayFact(record())).toContain(
      `On the captain's yes, move_task with leave_behind continues it`,
    );
    const options = await h.supervisor.moves.moveOptions(h.taskId);
    expect(options).toMatchObject({ ok: true, from: "Kun's Mac mini", leftBehind: line });
    const refused = await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "firstmate");
    expect(refused.ok).toBe(false);
    expect(refused.text).toContain(line);
    expect(record().shape?.computer_move).toBeUndefined();

    const asked = await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "captain", [], true);
    expect(asked).toMatchObject({ ok: true });
    expect(asked.text).toContain(`from commit ${h.held.slice(0, 7)}`);
    await h.supervisor.watch.sweepGates(Date.now());
    await vi.waitFor(() => {
      expect(record().deviceId).toBe(AIR);
      expect(record().shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    // The new copy starts at what this Mac held; the Mac mini's later work stays there.
    const air = join(h.thereOf(AIR), "work");
    expect(await git(air, ["rev-parse", "HEAD"])).toBe(h.held);
    expect(await git(air, ["status", "--porcelain"])).toBe("");
    expect(existsSync(join(air, "header.ts"))).toBe(false);
    expect(h.moveOut).not.toHaveBeenCalled();
    expect(h.retireMoved).not.toHaveBeenCalledWith(MINI, h.taskId);
    expect(existsSync(join(h.thereOf(MINI), "work", "header.ts"))).toBe(true);
    expect(record().shape?.away_copies).toEqual([
      { from: MINI, head: h.held, at: expect.any(Number) },
    ]);
    expect(h.tasks.timeline(h.taskId).map((event) => event.text)).toContain(
      `the captain moved it from Kun's Mac mini, out of reach, to Kun's MacBook Air; it continues from commit ${h.held.slice(0, 7)}, which ${HERE.this} held, and keeps its key, cards and branch; what only Kun's Mac mini held stays there`,
    );
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.boots[1]?.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boots[1]?.promptCalls[0]).toContain(
      "your task moved to Kun's MacBook Air while Kun's Mac mini, where it ran, was out of reach",
    );
    expect(h.boots[1]?.promptCalls[0]).toContain(`starts at commit ${h.held.slice(0, 7)}`);
    h.boots[1]?.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    // The Mac mini is back and its copy was kept: its crewmate is told once.
    const [copy] = record().shape?.away_copies ?? [];
    const kept = { sha: "a".repeat(40), ref: `refs/infinitary/away-copy/${h.taskId}/1`, at: 1 };
    h.tasks.placement.setAwayCopies(h.taskId, [{ ...(copy as AwayCopy), kept }]);
    h.supervisor.moves.tellAwayCopies(h.taskId);
    h.supervisor.moves.tellAwayCopies(h.taskId);
    expect(record().shape?.away_copies?.[0]?.told).toBe(true);
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Carry on.")).toBe("mid-turn");
    await vi.waitFor(() => expect(h.boots[1]?.promptCalls).toHaveLength(2), REAL_GIT_WAIT);
    const told = h.boots[1]?.promptCalls[1] ?? "";
    expect(told.split("which your task moved off while it was out of reach, is back")).toHaveLength(
      2,
    );
    expect(told).toContain(`kept at ${kept.ref}`);
    await h.supervisor.disposeAll();
  });

  it("offers a move waiting on a computer that went out of reach to go without it", async () => {
    const h = await onMiniWithWorkThere();
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "captain")).ok).toBe(true);
    expect(h.supervisor.moves.computerMoveFacts(record()).computerMove?.leftBehind).toBeUndefined();
    h.reach.mini = false;
    expect(h.supervisor.moves.computerMoveFacts(record())).toEqual({
      computerMove: {
        from: "Kun's Mac mini",
        to: "Kun's MacBook Air",
        state: "waiting",
        waitingFor: ["its crewmate's current turn ends", "Kun's Mac mini is in reach"],
        leftBehind: leftBehindLine(
          "Kun's Mac mini",
          h.held,
          { at: h.broughtAt, now: Date.now() },
          HERE.this,
        ),
        toId: AIR,
      },
    });
    expect(
      (await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "captain", [], true)).ok,
    ).toBe(true);
    await vi.waitFor(() => {
      expect(record().deviceId).toBe(AIR);
      expect(record().shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect(await git(join(h.thereOf(AIR), "work"), ["rev-parse", "HEAD"])).toBe(h.held);
    expect(h.moveOut).not.toHaveBeenCalled();
    await h.supervisor.disposeAll();
  });

  it("says nothing of messages reaching a task whose computer is back but still catching up", async () => {
    // INF-7437 review F5: the lane is held while the computer it leaves
    // catches up, so the footer never says it keeps working then.
    const h = await onMiniWithWorkThere();
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "captain")).ok).toBe(true);
    expect(h.supervisor.moves.computerMoveFacts(record()).computerMove?.messages).toBe("reach");
    h.reach.mini = false;
    h.catchingUp.mini = Date.now();
    const view = h.supervisor.moves.computerMoveFacts(record()).computerMove;
    if (!view) throw new Error("The move has no view while the Mac mini catches up.");
    expect(view.messages).toBeUndefined();
    expect(computerMoveLine(view)).toBe(
      "Moves to Kun's MacBook Air once its crewmate's current turn ends and Kun's Mac mini is in reach.",
    );
    await h.supervisor.disposeAll();
  });

  it("keeps the branch this Mac holds when a move off a computer out of reach ends unfinished here", async () => {
    // Review of INF-4842: the commit an away move continues from is the only
    // copy in reach, so undoing an unfinished move removes only the tree it made.
    const h = await onMiniWithWorkThere();
    h.reach.mini = false;
    const cwd = join(h.paths.worktreesDir, h.taskId);
    await git(h.repo.path, ["worktree", "add", "--quiet", cwd, h.branch]);
    // Infinitary stopped while the work moved here.
    h.tasks.placement.setComputerMove(h.taskId, {
      from: MINI,
      to: RUNS_ON_THIS_MAC,
      by: "captain",
      at: Date.now(),
      phase: "moving",
      away: { head: h.held, at: h.broughtAt },
    });
    await h.supervisor.moves.driveComputerMoves();
    await vi.waitFor(
      () => expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined(),
      REAL_GIT_WAIT,
    );
    expect(existsSync(cwd)).toBe(false);
    expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
    expect(await git(h.repo.path, ["rev-parse", `refs/heads/${h.branch}`])).toBe(h.held);
    expect(await h.supervisor.moves.moveOptions(h.taskId)).toMatchObject({ ok: true });
    await h.supervisor.disposeAll();
  });

  it("moves with everything when the computer is back before a move without it crossed", async () => {
    const h = await onMiniWithWorkThere();
    // A move without the Mac mini, kept waiting across a quit; at the next
    // tick the Mac mini is back, so nothing needs to stay behind.
    h.tasks.placement.setComputerMove(h.taskId, {
      from: MINI,
      to: AIR,
      by: "captain",
      at: Date.now(),
      phase: "waiting",
      away: { head: h.held, at: h.broughtAt },
    });
    await h.supervisor.moves.driveComputerMoves();
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(AIR);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect(h.moveOut).toHaveBeenCalledTimes(1);
    const air = join(h.thereOf(AIR), "work");
    expect(await git(air, ["log", "-1", "--format=%s"])).toBe("feat: only on the mini");
    expect(h.tasks.get(h.taskId)?.shape?.away_copies).toBeUndefined();
    expect(h.tasks.timeline(h.taskId).map((event) => event.text)).toContain(
      "Kun's Mac mini is back before it moved, so it moves with everything it holds there",
    );
    await h.supervisor.disposeAll();
  });

  it("asks the computer that came back before a move without it crosses with everything", async () => {
    // Review of this part at 8dc408b: leaving a computer out of reach as it
    // is needs no answer, but once it is back the move takes its runs too.
    const applied = deferred<void>();
    const moveChangedLine = vi.fn((_computerId: string) =>
      moveChangedLine.mock.calls.length === 1
        ? { confirmed: Promise.resolve(true), applied: Promise.resolve() }
        : { confirmed: Promise.resolve(false), applied: applied.promise },
    );
    const h = await onMiniWithWorkThere({ moveChangedLine });
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    h.tasks.placement.setComputerMove(h.taskId, {
      from: MINI,
      to: AIR,
      by: "captain",
      at: Date.now(),
      phase: "waiting",
      away: { head: h.held, at: h.broughtAt },
    });
    // Leaving the Mac mini as it is, the move is on no list the Mac mini reads.
    expect(h.tasks.movingOffComputer(MINI)).toEqual([]);
    await h.supervisor.moves.driveComputerMoves();
    await vi.waitFor(() =>
      expect(moveChangedLine.mock.calls).toEqual([[RUNS_ON_THIS_MAC], [MINI]]),
    );
    expect(h.tasks.movingOffComputer(MINI)).toEqual([h.taskId]);
    expect(record().shape?.computer_move).toMatchObject({ phase: "waiting", unconfirmed: true });
    expect(record().shape?.computer_move?.away).toBeUndefined();
    await h.supervisor.moves.driveComputerMoves();
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(h.moveOut).not.toHaveBeenCalled();
    applied.resolve();
    await vi.waitFor(() => expect(record().deviceId).toBe(AIR), REAL_GIT_WAIT);
    expect(h.moveOut).toHaveBeenCalledTimes(1);
    await h.supervisor.disposeAll();
  });

  it("keeps a cancel pending through a disconnect of the computer the move would leave", async () => {
    // Review of this part at c9c6818: the Mac mini may already hold the move, so its
    // cancel counts only once the Mac mini confirms it, even after it went out of reach.
    const applied = deferred<void>();
    const answers = [
      { confirmed: Promise.resolve(true), applied: Promise.resolve() },
      { confirmed: Promise.resolve(false), applied: new Promise<void>(() => {}) },
      { confirmed: Promise.resolve(false), applied: applied.promise },
    ];
    const moveChangedLine = vi.fn(
      (_computerId: string) =>
        answers[moveChangedLine.mock.calls.length - 1] as (typeof answers)[0],
    );
    const h = await onMiniWithWorkThere({ moveChangedLine });
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    const handle = `${record().key} "Fix the meter"`;
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "captain")).ok).toBe(true);
    h.reach.mini = false;
    expect(await h.supervisor.moves.cancelComputerMove(h.taskId, "captain")).toEqual({
      ok: true,
      text: `Asked to cancel ${handle}'s move; Kun's Mac mini has not confirmed the cancel yet, so its heavy runs there are refused and messages to it wait until Kun's Mac mini answers.`,
    });
    expect(record().shape?.move_cancel).toMatchObject({ from: MINI, to: AIR });
    const lane = vi.spyOn(h.supervisor.watch, "deliverLane");
    h.reach.mini = true;
    applied.resolve();
    await vi.waitFor(() => expect(lane).toHaveBeenCalledWith(h.taskId));
    expect(record().shape?.move_cancel).toBeUndefined();
    expect(h.moveOut).not.toHaveBeenCalled();
    await h.supervisor.disposeAll();
  });

  it("keeps a cancel pending when a move leaving that computer as it is replaced one it may still list", async () => {
    // Review of this part at 909a452: a leave-behind move that replaces a move or
    // cancel the Mac mini may still list keeps its cancel waiting for the Mac mini.
    const applied = deferred<void>();
    // This Mac confirms the move onto the Mac mini, and the Mac mini the move's
    // first order; every later one only once the Mac mini is back.
    const toMini = () => moveChangedLine.mock.calls.filter(([computer]) => computer === MINI);
    const moveChangedLine = vi.fn((computerId: string) =>
      computerId !== MINI || toMini().length === 1
        ? { confirmed: Promise.resolve(true), applied: Promise.resolve() }
        : { confirmed: Promise.resolve(false), applied: applied.promise },
    );
    const h = await onMiniWithWorkThere({ moveChangedLine });
    const record = () => h.tasks.get(h.taskId) as TaskRecord;
    const handle = `${record().key} "Fix the meter"`;
    const pending = `Asked to cancel ${handle}'s move; Kun's Mac mini has not confirmed the cancel yet, so its heavy runs there are refused and messages to it wait until Kun's Mac mini answers.`;
    // Mid-turn, the ordinary move does not cross before it is replaced.
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "captain")).ok).toBe(true);
    h.reach.mini = false;
    // The MacBook Air takes the request but is not ready when a leave-behind move would cross,
    // so each is still waiting when it is cancelled.
    const ready = h.machines.ready;
    h.machines.ready = (id: string, taskId: string) =>
      id === AIR && h.tasks.get(taskId)?.shape?.computer_move?.away ? false : ready(id, taskId);
    const leaveBehind = () =>
      h.supervisor.moves.requestComputerMove(h.taskId, AIR, "captain", [], true);
    // Replacing the move the Mac mini confirmed.
    expect((await leaveBehind()).ok).toBe(true);
    expect(record().shape?.computer_move).toMatchObject({ listed: true, away: { head: h.held } });
    expect(await h.supervisor.moves.cancelComputerMove(h.taskId, "captain")).toEqual({
      ok: true,
      text: pending,
    });
    // Replacing that cancel, which the Mac mini has not confirmed.
    expect((await leaveBehind()).ok).toBe(true);
    expect(record().shape?.computer_move?.listed).toBe(true);
    expect(record().shape?.move_cancel).toBeUndefined();
    expect(await h.supervisor.moves.cancelComputerMove(h.taskId, "captain")).toEqual({
      ok: true,
      text: pending,
    });
    expect(record().shape?.move_cancel).toMatchObject({ from: MINI, to: AIR });
    const lane = vi.spyOn(h.supervisor.watch, "deliverLane");
    h.reach.mini = true;
    applied.resolve();
    await vi.waitFor(() => expect(lane).toHaveBeenCalledWith(h.taskId));
    expect(record().shape?.move_cancel).toBeUndefined();
    // The move and both cancels, and nothing for either leave-behind move.
    expect(toMini()).toHaveLength(3);
    expect(h.moveOut).not.toHaveBeenCalled();
    await h.supervisor.disposeAll();
  });

  it("reopens there in the conversation it is opening when that computer's first word asks for it meanwhile", async () => {
    // INF-2292: task-move.spec.ts stayed retiring with "The task closed
    // while its transcript was being located." The Mac mini's first record
    // reached here before its open answered, and `adoptPlaced` opened a
    // second conversation over the one the move was opening.
    let adopting: Promise<void> | undefined;
    const h = await startedHere({
      opening: () => {
        adopting ??= h.supervisor.adoptPlaced(h.taskId);
      },
    });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    await adopting;
    expect(h.opened.map((spec) => spec.machine)).toEqual([MINI]);
    expect(existsSync(h.cwd)).toBe(false);
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "mid-turn",
    );
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[0]).toContain("your task moved to Kun's Mac mini");
    await h.supervisor.disposeAll();
  });

  it("opens a new conversation there after a quit right after the commit, never the old one, and installs before the waiting steer", async () => {
    // R3: the conversation it left is written with the commit; R9: dependencies before the lane's turn.
    const installing = deferred<DependencyInstall>();
    const h = await startedHere({ bootFails: true, install: () => installing.promise });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () =>
        expect(h.tasks.get(h.taskId)?.shape?.computer_move?.problem).toBe(
          "it moved, but could not reopen yet: Kun's Mac mini did not answer in time",
        ),
      REAL_GIT_WAIT,
    );
    expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
    // The copy it left stays until a new conversation opened there.
    expect(existsSync(h.cwd)).toBe(true);
    await h.supervisor.disposeAll();

    const { fresh } = relaunched(h);
    expect(await fresh.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "recorded-held",
    );
    await fresh.watch.sweepGates(Date.now());
    await vi.waitFor(() => expect(h.opened).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.opened[0]).toMatchObject({ machine: MINI });
    expect(JSON.stringify(h.opened[0])).not.toContain("s1.jsonl");
    await vi.waitFor(() => expect(h.install).toHaveBeenCalledWith(MINI, h.taskId), REAL_GIT_WAIT);
    await fresh.watch.sweepGates(Date.now());
    expect(h.boot.promptCalls).toHaveLength(0);
    installing.resolve({ outcome: "online", ms: 900 });
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[0]).toContain("your task moved to Kun's Mac mini");
    expect(h.boot.promptCalls[0]).toContain("Check the header too.");
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
      expect(existsSync(h.cwd)).toBe(false);
    }, REAL_GIT_WAIT);
    expect(h.crewmate.promptCalls).toHaveLength(1);
    await fresh.disposeAll();
  });

  it("installs again at the next launch when a quit cut its install off, before the steer that waited", async () => {
    // Review INF-1772 round 2 R9: the record holds its lane until the install is over.
    const installs = [deferred<DependencyInstall>(), deferred<DependencyInstall>()];
    let installing = 0;
    const h = await startedHere({
      install: () => {
        const next = installs[installing++];
        if (!next) throw new Error("A third install was asked for.");
        return next.promise;
      },
    });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(() => expect(h.install).toHaveBeenCalledTimes(1), REAL_GIT_WAIT);
    expect(h.tasks.get(h.taskId)?.shape?.computer_move).toMatchObject({ preparing: true });
    expect(h.tasks.get(h.taskId)?.shape?.computer_move?.restartFrom).toBeUndefined();
    // The quit, mid-install: this launch never hears it end.
    await h.supervisor.disposeAll();

    const { fresh } = relaunched(h);
    expect(await fresh.steer.steerCrewmate(h.taskId, "Check the header too.")).toBe(
      "recorded-held",
    );
    await fresh.watch.sweepGates(Date.now());
    await vi.waitFor(() => expect(h.install).toHaveBeenCalledTimes(2), REAL_GIT_WAIT);
    await fresh.watch.sweepGates(Date.now());
    expect(h.boots.flatMap((boot) => boot.promptCalls)).toHaveLength(0);
    // Moved, but still holding the steer until its install is over: the record says so.
    const reopening = fresh.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord);
    if (!reopening.computerMove) throw new Error("The move has no view while it reopens.");
    expect(computerMoveLine(reopening.computerMove)).toBe(
      `Moved to Kun's Mac mini. Removing the working copy it left on ${HERE.this}. ${m.recordMoveMessagesWait()}`,
    );
    installs[1]?.resolve({ outcome: "online", ms: 900 });
    await vi.waitFor(() => expect(h.boots[1]?.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boots[1]?.promptCalls[0]).toContain("Check the header too.");
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
      expect(existsSync(h.cwd)).toBe(false);
    }, REAL_GIT_WAIT);
    installs[0]?.resolve({ outcome: "online", ms: 900 });
    await fresh.disposeAll();
  });

  it("keeps a move that waits for a safe pause across a quit, and moves at the next launch", async () => {
    const h = await startedHere();
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    await h.supervisor.disposeAll();
    expect(h.tasks.get(h.taskId)?.shape?.computer_move).toMatchObject({
      to: MINI,
      phase: "waiting",
    });

    const { fresh, reopened } = relaunched(h);
    await fresh.watch.sweepGates(Date.now());
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect(h.opened).toEqual([expect.objectContaining({ machine: MINI })]);
    expect(existsSync(h.cwd)).toBe(false);
    expect(readFileSync(join(h.there, "work", "meter.ts"), "utf8")).toBe(
      "export const unit = 'mWh';\n",
    );
    expect(reopened.promptCalls).toHaveLength(0);
    await fresh.disposeAll();
  });

  it("leaves the task here when the work crossed but the Mac mini's answer was lost", async () => {
    const h = await startedHere({ moveIn: "fail-after-copy" });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined(),
      REAL_GIT_WAIT,
    );
    expect(h.retireMoved).toHaveBeenCalledWith(MINI, h.taskId);
    expect(existsSync(h.there)).toBe(false);
    expect(h.tasks.get(h.taskId)).toMatchObject({ deviceId: null, worktreeDir: h.cwd });
    expect(readFileSync(join(h.cwd, "meter.ts"), "utf8")).toBe("export const unit = 'mWh';\n");
    expect(await git(h.cwd, ["diff", "--cached", "--name-only"])).toBe("staged.ts");
    expect(h.tasks.timeline(h.taskId).map((event) => event.text)).toContain(
      `its move to Kun's Mac mini did not finish: the answer from Kun's Mac mini was lost on the way. It stays on ${HERE.this}`,
    );
    expect(h.opened).toHaveLength(0);
    await h.supervisor.disposeAll();
  });

  it("ends a move a quit cut off while its work crossed, and the task stays here", async () => {
    const h = await startedHere({ moveIn: "wait" });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    // Review INF-1772 round 3 R11: the Mac mini already made its copy when
    // the quit comes, and nothing more of it is still being written there.
    await h.copied.promise;
    expect(existsSync(join(h.there, "work", "meter.ts"))).toBe(true);
    expect(h.tasks.get(h.taskId)?.shape?.computer_move?.phase).toBe("moving");
    // The quit: this launch never hears the Mac mini's answer. Round 4 R11:
    // `arrive` stays unresolved, as a quit leaves the call, so the quit
    // launch's move can never go on to commit after it.
    await h.supervisor.disposeAll();
    const { fresh } = relaunched(h);
    await fresh.watch.sweepGates(Date.now());
    await vi.waitFor(
      () => expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined(),
      REAL_GIT_WAIT,
    );
    expect(h.retireMoved).toHaveBeenCalledWith(MINI, h.taskId);
    expect(existsSync(h.there)).toBe(false);
    expect(h.tasks.get(h.taskId)).toMatchObject({ deviceId: null, worktreeDir: h.cwd });
    expect(readFileSync(join(h.cwd, "meter.ts"), "utf8")).toBe("export const unit = 'mWh';\n");
    expect(h.tasks.timeline(h.taskId).map((event) => event.text)).toContain(
      `its move to Kun's Mac mini did not finish: Infinitary stopped while its work moved. It stays on ${HERE.this}`,
    );
    await fresh.disposeAll();
  });

  it("holds a steer sent while the work crosses for the new conversation, never the old one", async () => {
    const h = await startedHere({ moveIn: "wait" });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(() => expect(h.moveIn).toHaveBeenCalled(), REAL_GIT_WAIT);
    // The record says what the hold does, from the rule the lane reads.
    const crossing = h.supervisor.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord);
    if (!crossing.computerMove) throw new Error("The move has no view while its work crosses.");
    expect(computerMoveLine(crossing.computerMove)).toBe(
      `Moving to Kun's Mac mini now. ${m.recordMoveMessagesWait()}`,
    );
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Use watt-hours.")).toBe(
      "recorded-held",
    );
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.crewmate.promptCalls).toHaveLength(1);
    h.arrive.resolve();
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[0]).toContain("Use watt-hours.");
    expect(h.crewmate.promptCalls).toHaveLength(1);
    await h.supervisor.disposeAll();
  });

  it("keeps a card waiting on the captain with its thread and the reported wait, and the captain's reply and choice reach the conversation there", async () => {
    // Review INF-1772 round 3 R11: the card, its thread, the crewmate's
    // reported wait and a reply the captain sends while it moves all survive.
    const installing = deferred<DependencyInstall>();
    const h = await startedHere({ install: () => installing.promise });
    const cardId = await h.specs[0]?.onCard?.({
      title: "Which unit should the meter show?",
      body: "<p>The meter can show watt-hours or kilowatt-hours.</p>",
      actions: [
        { id: "wh", label: "Watt-hours", default: true },
        { id: "kwh", label: "Kilowatt-hours" },
      ],
    });
    const card = h.cardStore.get(String(cardId)) as Card;
    expect(card).toMatchObject({ status: "ready", taskId: h.taskId });
    h.specs[0]?.onReport?.("Asked the captain which unit the meter shows.", undefined, {
      wait: { reason: "Which unit the meter shows", cardId: card.id },
    });
    h.supervisor.cards.addMessage(card.id, "captain", "Which one do the other meters show?");
    h.supervisor.cards.addMessage(card.id, "crewmate", "The other meters show kilowatt-hours.");
    const thread = h.supervisor.cards
      .thread(card.id)
      .messages.map(({ who, text }) => ({ who, text }));
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(() => expect(h.install).toHaveBeenCalledWith(MINI, h.taskId), REAL_GIT_WAIT);
    expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
    expect(h.cardStore.get(card.id)).toMatchObject({ status: "ready", taskId: h.taskId });
    expect(
      h.supervisor.cards.thread(card.id).messages.map(({ who, text }) => ({ who, text })),
    ).toEqual(thread);
    expect(h.tasks.get(h.taskId)?.delivery?.captainWait).toMatchObject({
      reason: "Which unit the meter shows",
      cardId: card.id,
    });
    h.supervisor.cardActions.replyToCard(card.id, "Use watt-hours for the small screen.");
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.boot.promptCalls).toHaveLength(0);
    installing.resolve({ outcome: "online", ms: 900 });
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[0]).toContain("your task moved to Kun's Mac mini");
    expect(h.boot.promptCalls[0]).toContain("Use watt-hours for the small screen.");
    expect(h.cardStore.get(card.id)).toMatchObject({ status: "ready", taskId: h.taskId });
    h.boot.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    h.supervisor.cardActions.act(card.id, "wh");
    await vi.waitFor(() => expect(h.boot.promptCalls).toHaveLength(2), REAL_GIT_WAIT);
    expect(h.boot.promptCalls[1]).toContain("Watt-hours");
    expect(h.crewmate.promptCalls).toHaveLength(1);
    await h.supervisor.disposeAll();
  });

  it("removes what an unfinished move made there once, however many sweeps run meanwhile", async () => {
    // R4: one removal at a time, and its end clears only the move it removed.
    const removing = deferred<void>();
    const h = await startedHere({ moveIn: "fail", retire: () => removing.promise });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(() => expect(h.retireMoved).toHaveBeenCalledTimes(1), REAL_GIT_WAIT);
    await h.supervisor.watch.sweepGates(Date.now());
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.retireMoved).toHaveBeenCalledTimes(1);
    expect(h.tasks.get(h.taskId)?.shape?.computer_move?.phase).toBe("undoing");
    removing.resolve();
    await vi.waitFor(
      () => expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined(),
      REAL_GIT_WAIT,
    );
    expect(h.retireMoved).toHaveBeenCalledTimes(1);
    await h.supervisor.disposeAll();
  });

  it("hands the builder its review's findings and steers while the move waits for that review, then moves once it passes", async () => {
    // INF-7437: a move that waits for the task's review never holds what
    // the builder needs to finish it; only the work crossing holds turns.
    const reviewer = fakeCrewmate();
    const h = await startedHere({ crewmates: [reviewer] });
    const endBuilderTurn = async (text: string) => {
      h.crewmate.emit({ type: "assistant_delta", taskId: h.taskId, text });
      h.crewmate.emit({ type: "turn_end", taskId: h.taskId });
      h.crewmate.finishPrompt();
      await vi.waitFor(
        () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
        REAL_GIT_WAIT,
      );
    };
    await endBuilderTurn("Intent: fix the unit. What changed: meter.ts. Risk: low.");
    const { taskId: reviewId } = await h.supervisor.intake.commission({
      title: "Review",
      intent: intentOf("Fix the meter's unit."),
      shape: { review_of: h.taskId },
    });
    await vi.waitFor(() => expect(reviewer.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.supervisor.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord)).toEqual({
      computerMove: {
        from: HERE.this,
        to: "Kun's Mac mini",
        state: "waiting",
        waitingFor: ["its independent review finishes"],
        messages: "reach",
      },
    });

    // The review finds a fix to make: the host hands it to the builder here.
    const reviewerReport = h.specs[1]?.onReport;
    if (!reviewerReport) throw new Error("The reviewer has no report tool.");
    await reviewerReport("The unit is wrong.", undefined, {
      validation: typedReview(h.tasks, reviewId, {
        code: "findings",
        findings: [
          {
            id: "F1",
            severity: "error",
            file: "meter.ts",
            line: 1,
            text: "the unit reads mWh",
            action: "auto-fix",
          },
        ],
        risk: { level: "low", why: "one line." },
      }),
    });
    reviewer.emit({ type: "assistant_delta", taskId: reviewId, text: "The unit is wrong." });
    reviewer.emit({ type: "turn_end", taskId: reviewId });
    reviewer.finishPrompt();
    await vi.waitFor(() => expect(h.crewmate.promptCalls).toHaveLength(2), REAL_GIT_WAIT);
    expect(h.crewmate.promptCalls[1]).toContain("the unit reads mWh");
    expect(await h.supervisor.steer.steerCrewmate(h.taskId, "Address the review's findings.")).toBe(
      "mid-turn",
    );
    expect(
      vi
        .mocked(h.crewmate.steer)
        .mock.calls.map(([text]) => text)
        .join("\n"),
    ).toContain("Address the review's findings.");
    await endBuilderTurn("Intent: fix the unit. What changed: meter.ts. Risk: low.");
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.moveIn).not.toHaveBeenCalled();
    expect(h.tasks.get(h.taskId)?.deviceId).toBeNull();

    // The review closes as a pass closes it (`Reviews`): the idle builder
    // moves at once, never behind a new turn.
    await h.supervisor.settling.closing.closeTask(reviewId, {
      status: "done",
      reason: "finished",
      actor: "host",
      text: "review passed - Fix the meter",
      feed: false,
    });
    await h.supervisor.watch.sweepGates(Date.now());
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect(h.crewmate.promptCalls).toHaveLength(2);
    await h.supervisor.disposeAll();
  });

  it("names a passed review's live validation read as what the move waits for, and goes once the first mate closes its clean copy", async () => {
    // #1112: the code pass keeps the reviewer for the proof read, and its copy
    // starts on the builder's commit, which is the builder's work, not its own.
    const reviewer = fakeCrewmate();
    const h = await startedHere({ crewmates: [reviewer] });
    const endTurn = async (crewmate: FakeCrewmate, taskId: string) => {
      crewmate.emit({ type: "turn_end", taskId });
      crewmate.finishPrompt();
      await vi.waitFor(
        () => expect(h.supervisor.sessions.conversationBusy(taskId)).toBe(false),
        REAL_GIT_WAIT,
      );
    };
    await endTurn(h.crewmate, h.taskId);
    const planned = noSurfaceProof(await git(h.cwd, ["rev-parse", "HEAD"]));
    seedDelivery(h.tasks, h.taskId, { liveValidation: { ...planned, runs: [], reviews: [] } });
    const { taskId: reviewId } = await h.supervisor.intake.commission({
      title: "Review",
      intent: intentOf("Fix the meter's unit."),
      shape: { review_of: h.taskId },
    });
    await vi.waitFor(() => expect(reviewer.promptCalls).toHaveLength(1), REAL_GIT_WAIT);
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    await h.specs[1]?.onReport?.("The code is clean.", undefined, {
      validation: typedReview(h.tasks, reviewId, {
        code: "clear",
        coverageReason: "The scenario set covers the captain's words.",
        verdict: "inconclusive",
        reason: "Proof runs after the code passes.",
        risk: { level: "low", why: "one line." },
      }),
    });
    await endTurn(reviewer, reviewId);
    // The pass hands the builder its live validation to run.
    await vi.waitFor(() => expect(h.crewmate.promptCalls).toHaveLength(2), REAL_GIT_WAIT);
    await endTurn(h.crewmate, h.taskId);
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.tasks.get(reviewId)?.status).toBe("active");
    expect(h.supervisor.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord)).toEqual({
      computerMove: {
        from: HERE.this,
        to: "Kun's Mac mini",
        state: "waiting",
        waitingFor: ["its independent review reads its live validation"],
        messages: "reach",
      },
    });

    const closed = await h.supervisor.settling.done.close(reviewId, {
      why: "finished",
      evidence: "The review passed at the builder's head.",
    });
    expect(closed.ok, closed.text).toBe(true);
    await h.supervisor.watch.sweepGates(Date.now());
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    await h.supervisor.disposeAll();
  });

  it("waits while its browser is open or in the captain's hands, and moves once it is closed", async () => {
    // R5: a live page, or one in the captain's hands, never moves or closes under the captain.
    const browser = {
      current: { state: "open" } as unknown as TaskBrowserFact | undefined,
      withCaptain: false,
    };
    const h = await startedHere({ browser });
    expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(true);
    h.crewmate.finishPrompt();
    await vi.waitFor(
      () => expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false),
      REAL_GIT_WAIT,
    );
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.supervisor.moves.computerMoveFacts(h.tasks.get(h.taskId) as TaskRecord)).toEqual({
      computerMove: {
        from: HERE.this,
        to: "Kun's Mac mini",
        state: "waiting",
        waitingFor: ["its browser is closed"],
        messages: "reach",
      },
    });
    expect(h.moveIn).not.toHaveBeenCalled();
    // Stopped, but handed to the captain for a sign-in: still waiting.
    browser.current = undefined;
    browser.withCaptain = true;
    await h.supervisor.watch.sweepGates(Date.now());
    expect(h.moveIn).not.toHaveBeenCalled();
    browser.withCaptain = false;
    await h.supervisor.watch.sweepGates(Date.now());
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    await h.supervisor.disposeAll();
  });

  it.each(["reopening", "retiring"] as const)(
    "disposal waits for a move that is %s before the fixture settles its pool",
    async (phase) => {
      // INF-1935: disposal must own source retirement even before it queues pool work.
      const entered = deferred<void>();
      const release = deferred<void>();
      const h = await startedHere({
        ...(phase === "reopening"
          ? {
              install: async () => {
                entered.resolve();
                await release.promise;
                return { outcome: "skipped" as const };
              },
            }
          : {}),
      });
      const workspace = h.realWorkspace as RealWorkspaceService;
      const remove = workspace.removeTaskWorktree.bind(workspace);
      const retirement = vi
        .spyOn(workspace, "removeTaskWorktree")
        .mockImplementation(async (work) => {
          if (phase === "retiring") {
            entered.resolve();
            await release.promise;
          }
          await remove(work);
        });
      expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(
        true,
      );
      h.crewmate.finishPrompt();
      await entered.promise;
      // The quit's bound is wall-clock time, and the real git the released
      // move still runs can outlast it on a loaded runner (INF-2649). Its
      // expiry is the next test's subject, so this one holds the bound
      // still: disposal ends only when the move does.
      vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
      let disposal: Promise<void>;
      try {
        disposal = h.supervisor.disposeAll();
      } finally {
        vi.useRealTimers();
      }
      let retiredAtDisposal = false;
      try {
        // A microtask checkpoint, not a timing window: the blocked operation
        // cannot finish until this test releases it.
        const state = await Promise.race([
          disposal.then(() => "disposed"),
          Promise.resolve()
            .then(() => {})
            .then(() => "pending"),
        ]);
        expect(state).toBe("pending");
      } finally {
        release.resolve();
        await disposal;
        retiredAtDisposal = !existsSync(h.cwd) && !h.tasks.get(h.taskId)?.shape?.computer_move;
        // Also settle on a failing baseline so the regression never leaks its fixture.
        await vi.waitFor(
          () => expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined(),
          REAL_GIT_WAIT,
        );
        await workspace.poolSettled();
        retirement.mockRestore();
      }
      expect(existsSync(h.cwd)).toBe(false);
      expect(retiredAtDisposal).toBe(true);
      expect(workspace.pooledTrees()).toHaveLength(1);
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
    },
  );

  it.each(["reopening", "retiring"] as const)(
    "settles %s before fixture cleanup even after the bounded quit expires",
    async (phase) => {
      // INF-1935 / INF-2386: a bounded quit is not the fixture's completion barrier.
      const entered = deferred<void>();
      const release = deferred<void>();
      const h = await startedHere({
        ...(phase === "reopening"
          ? {
              install: async () => {
                entered.resolve();
                await release.promise;
                return { outcome: "skipped" as const };
              },
            }
          : {}),
      });
      const workspace = h.realWorkspace as RealWorkspaceService;
      const remove = workspace.removeTaskWorktree.bind(workspace);
      const retirement = vi
        .spyOn(workspace, "removeTaskWorktree")
        .mockImplementation(async (work) => {
          if (phase === "retiring") {
            entered.resolve();
            await release.promise;
          }
          await remove(work);
        });
      expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(
        true,
      );
      h.crewmate.finishPrompt();
      await entered.promise;
      vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
      try {
        const disposal = h.supervisor.disposeAll();
        await vi.advanceTimersByTimeAsync(QUIT_SETTLE_MS);
        await disposal;
      } finally {
        vi.useRealTimers();
      }
      let finished = false;
      const completion = movesFinished(h.tasks, h.supervisor).then(() => {
        finished = true;
      });
      try {
        expect(h.tasks.get(h.taskId)?.shape?.computer_move?.phase).toBe("retiring");
        if (phase === "reopening") {
          expect(h.tasks.get(h.taskId)?.shape?.computer_move?.preparing).toBe(true);
          expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(true);
        }
        await Promise.resolve();
        expect(finished).toBe(false);
      } finally {
        release.resolve();
        await completion;
        await workspace.poolSettled();
        await workspace.deletionsSettled();
        retirement.mockRestore();
      }
      expect(existsSync(h.cwd)).toBe(false);
      expect(workspace.pooledTrees()).toHaveLength(1);
    },
  );

  it("settles fixture cleanup after quitting at the destination commit, then reopens only at the next launch", async () => {
    // INF-2380: the real commit notification permits quit before reopening.
    // The operation can end while its durable move waits for the next launch.
    const h = await startedHere();
    let disposal: Promise<void> | undefined;
    const stopWatching = h.tasks.onChange(() => {
      if (h.tasks.get(h.taskId)?.deviceId !== MINI) return;
      stopWatching();
      disposal = h.supervisor.disposeAll();
    });
    try {
      expect((await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "captain")).ok).toBe(
        true,
      );
      h.crewmate.finishPrompt();
      await vi.waitFor(() => expect(disposal).toBeDefined(), REAL_GIT_WAIT);
      await disposal;
      expect(h.opened).toHaveLength(0);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toMatchObject({
        phase: "retiring",
        preparing: true,
        restartFrom: "s1",
      });
      expect(h.supervisor.sessions.conversationBusy(h.taskId)).toBe(false);
      expect(existsSync(h.cwd)).toBe(true);
      // Exercise the same barrier as afterEach before any next-launch work.
      await movesFinished(h.tasks, h.supervisor);
      await (h.realWorkspace as RealWorkspaceService).poolSettled();
      await (h.realWorkspace as RealWorkspaceService).deletionsSettled();
      expect(h.opened).toHaveLength(0);

      const { fresh } = relaunched(h);
      try {
        await fresh.watch.sweepGates(Date.now());
        await vi.waitFor(() => {
          expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
          expect(existsSync(h.cwd)).toBe(false);
        }, REAL_GIT_WAIT);
        expect(h.opened).toEqual([expect.objectContaining({ machine: MINI })]);
        expect(JSON.stringify(h.opened[0])).not.toContain("s1.jsonl");
        expect(readFileSync(join(h.there, "work", "meter.ts"), "utf8")).toBe(
          "export const unit = 'mWh';\n",
        );
      } finally {
        await fresh.disposeAll();
      }
    } finally {
      stopWatching();
    }
  });

  it("carries the ignored files the move names to keep", async () => {
    // R7, the captain: "Build the planned way to name ignored files that must move".
    const h = await startedHere();
    writeFileSync(join(h.cwd, ".gitignore"), ".env.local\nbuild/\n");
    writeFileSync(join(h.cwd, ".env.local"), "METER_KEY=local\n");
    mkdirSync(join(h.cwd, "build"));
    writeFileSync(join(h.cwd, "build", "meter.js"), "built\n");
    expect(
      (await h.supervisor.moves.requestComputerMove(h.taskId, MINI, "firstmate", [".env.local"]))
        .ok,
    ).toBe(true);
    expect(h.tasks.get(h.taskId)?.shape?.computer_move?.keep).toEqual([".env.local"]);
    expect(
      (await h.supervisor.moves.requestComputerMove(h.taskId, AIR, "firstmate", ["../elsewhere"]))
        .text,
    ).toContain("is already moving");
    h.crewmate.finishPrompt();
    await vi.waitFor(() => {
      expect(h.tasks.get(h.taskId)?.deviceId).toBe(MINI);
      expect(h.tasks.get(h.taskId)?.shape?.computer_move).toBeUndefined();
    }, REAL_GIT_WAIT);
    expect(readFileSync(join(h.there, "work", ".env.local"), "utf8")).toBe("METER_KEY=local\n");
    expect(existsSync(join(h.there, "work", "build", "meter.js"))).toBe(false);
    await h.supervisor.disposeAll();
  });
});
