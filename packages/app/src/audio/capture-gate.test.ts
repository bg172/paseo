import { describe, expect, it } from "vitest";
import { createCaptureGate } from "./capture-gate";

describe("capture gate", () => {
  it("passes frames when nothing is playing", () => {
    const gate = createCaptureGate({ holdMs: 400, bargeInRms: Infinity });
    expect(gate.shouldDrop({ playing: false, rms: 0.2, nowMs: 1000 })).toBe(false);
  });

  it("drops frames while playing and for the hold time afterwards", () => {
    const gate = createCaptureGate({ holdMs: 400, bargeInRms: Infinity });
    expect(gate.shouldDrop({ playing: true, rms: 0.3, nowMs: 1000 })).toBe(true);
    expect(gate.shouldDrop({ playing: false, rms: 0.3, nowMs: 1100 })).toBe(true);
    expect(gate.shouldDrop({ playing: false, rms: 0.3, nowMs: 1499 })).toBe(true);
    expect(gate.shouldDrop({ playing: false, rms: 0.3, nowMs: 1501 })).toBe(false);
  });

  it("lets a loud frame through while playing when barge-in is enabled", () => {
    const gate = createCaptureGate({ holdMs: 400, bargeInRms: 0.2 });
    expect(gate.shouldDrop({ playing: true, rms: 0.05, nowMs: 0 })).toBe(true);
    expect(gate.shouldDrop({ playing: true, rms: 0.25, nowMs: 10 })).toBe(false);
  });
});
