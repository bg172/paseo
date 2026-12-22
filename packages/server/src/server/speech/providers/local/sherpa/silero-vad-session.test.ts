import { describe, expect, it } from "vitest";
import { SherpaSileroVadSession } from "./silero-vad-session.js";

function createSession(config: { maxTurnMs?: number; silenceMs?: number; confirmMs?: number }) {
  let detected = true;
  const loadNative = (() => ({
    Vad: class {
      acceptWaveform() {}
      isDetected() {
        return detected;
      }
      flush() {}
      reset() {}
    },
    CircularBuffer: class {
      private n = 0;
      push(samples: Float32Array) {
        this.n += samples.length;
      }
      size() {
        return this.n;
      }
      head() {
        return 0;
      }
      get(_h: number, len: number) {
        return new Float32Array(len);
      }
      pop(len: number) {
        this.n -= len;
      }
      reset() {
        this.n = 0;
      }
    },
  })) as never;
  const session = new SherpaSileroVadSession({
    logger: { debug: () => {} },
    config: { ...config, loadNative },
  });
  const events: string[] = [];
  session.on("speech_started", () => events.push("start"));
  session.on("speech_stopped", () => events.push("stop"));
  return {
    session,
    events,
    setDetected: (v: boolean) => {
      detected = v;
    },
  };
}

const ONE_SECOND = Buffer.alloc(16000 * 2);

describe("silero vad session end-of-turn tuning", () => {
  it("keeps one long turn open when no cap is set", async () => {
    const { session, events } = createSession({ confirmMs: 100 });
    await session.connect();
    for (let i = 0; i < 30; i += 1) session.appendPcm16(ONE_SECOND);
    expect(events).toEqual(["start"]);
  });

  it("cuts a continuous turn at maxTurnMs and starts a new one", async () => {
    const { session, events } = createSession({ confirmMs: 100, maxTurnMs: 5000 });
    await session.connect();
    for (let i = 0; i < 12; i += 1) session.appendPcm16(ONE_SECOND);
    expect(events.filter((e) => e === "stop").length).toBeGreaterThanOrEqual(2);
    expect(events.filter((e) => e === "start").length).toBeGreaterThanOrEqual(2);
  });

  it("ends the turn after the configured silence", async () => {
    const { session, events, setDetected } = createSession({ confirmMs: 100, silenceMs: 300 });
    await session.connect();
    session.appendPcm16(ONE_SECOND);
    setDetected(false);
    session.appendPcm16(ONE_SECOND);
    expect(events).toEqual(["start", "stop"]);
  });
});
