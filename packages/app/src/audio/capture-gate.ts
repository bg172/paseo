/**
 * Half-duplex gate for conversation capture: while the assistant's reply is playing (and for a
 * short tail afterwards) microphone frames are not forwarded, so the speaker output that the
 * browser echo canceller does not remove is never transcribed as if the user had said it.
 *
 * `bargeInRms` lets a frame through anyway when the microphone is that loud (the user talking
 * over the reply). The default `Infinity` is a hard gate.
 */
export interface CaptureGateOptions {
  holdMs: number;
  bargeInRms: number;
}

export const DEFAULT_CAPTURE_GATE: CaptureGateOptions = { holdMs: 400, bargeInRms: Infinity };

export interface CaptureGate {
  shouldDrop(input: { playing: boolean; rms: number; nowMs: number }): boolean;
}

export function createCaptureGate(options: CaptureGateOptions = DEFAULT_CAPTURE_GATE): CaptureGate {
  let wasPlaying = false;
  let playEndedAtMs = Number.NEGATIVE_INFINITY;
  return {
    shouldDrop({ playing, rms, nowMs }) {
      if (playing) {
        wasPlaying = true;
      } else if (wasPlaying) {
        wasPlaying = false;
        playEndedAtMs = nowMs;
      }
      const blocked = playing || nowMs - playEndedAtMs < options.holdMs;
      return blocked && !(rms >= options.bargeInRms);
    },
  };
}
