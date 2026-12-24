import { describe, expect, it, vi } from "vitest";

vi.mock("@react-native-async-storage/async-storage", () => ({
  default: { getItem: vi.fn(async () => null), setItem: vi.fn(async () => undefined) },
}));

const { applyVoiceVolume, cycleVoiceVolume } = await import("./playback-volume");

const pcm = (value: number) => new Uint8Array(new Int16Array([value, -value]).buffer);
const samples = (bytes: Uint8Array) => [...new Int16Array(bytes.slice().buffer)];

describe("voice volume", () => {
  it("leaves the audio alone by default, gets louder without clipping, then wraps to quiet", () => {
    expect(samples(applyVoiceVolume(pcm(8000)))).toEqual([8000, -8000]);
    cycleVoiceVolume();
    cycleVoiceVolume();
    const [loudest] = samples(applyVoiceVolume(pcm(8000)));
    expect(loudest).toBeGreaterThan(15000);
    expect(samples(applyVoiceVolume(pcm(32000)))[0]).toBeLessThanOrEqual(32767);
    cycleVoiceVolume();
    expect(samples(applyVoiceVolume(pcm(8000)))[0]).toBeLessThan(3000);
  });
});
