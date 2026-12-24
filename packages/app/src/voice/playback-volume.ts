import AsyncStorage from "@react-native-async-storage/async-storage";
import { useSyncExternalStore } from "react";
import { setPlaybackGain } from "@/voice/audio-output";

// How loud the assistant speaks on this device. Level 3 plays the audio as it arrives, so the
// default changes nothing; above it the peaks are rounded off instead of clipping.
const GAINS = [0.35, 0.6, 1, 1.5, 2.2];
const DEFAULT_LEVEL = 3;
const STORAGE_KEY = "voice.playbackVolumeLevel";
const KNEE = 0.7;

let level = DEFAULT_LEVEL;
let chosen = false;
const listeners = new Set<() => void>();

function setLevel(next: number): void {
  level = next;
  setPlaybackGain(GAINS[next - 1]);
  for (const listener of listeners) listener();
}

export async function restoreVoiceVolume(): Promise<void> {
  const stored = Number(await AsyncStorage.getItem(STORAGE_KEY));
  if (!chosen && Number.isInteger(stored) && stored >= 1 && stored <= GAINS.length)
    setLevel(stored);
}

export const VOICE_VOLUME_LEVELS = GAINS.length;

function choose(next: number): void {
  chosen = true;
  setLevel(next);
  void AsyncStorage.setItem(STORAGE_KEY, String(level)).catch(() => undefined);
}

/** One step louder; from the loudest it starts again at the quietest. */
export function cycleVoiceVolume(): void {
  choose((level % GAINS.length) + 1);
}

/** One step louder or quieter; stays at the ends. */
export function stepVoiceVolume(delta: 1 | -1): void {
  choose(Math.min(GAINS.length, Math.max(1, level + delta)));
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function getLevel(): number {
  return level;
}

export function useVoiceVolume(): number {
  return useSyncExternalStore(subscribe, getLevel, getLevel);
}

/** Scale little-endian PCM16 by the chosen level (web; Android scales while playing). */
export function applyVoiceVolume(pcm: Uint8Array): Uint8Array {
  const gain = GAINS[level - 1];
  if (gain === 1) return pcm;
  const source = new DataView(pcm.buffer, pcm.byteOffset, pcm.byteLength);
  const scaled = new Uint8Array(pcm.byteLength);
  const target = new DataView(scaled.buffer);
  for (let offset = 0; offset + 1 < pcm.byteLength; offset += 2) {
    let sample = (source.getInt16(offset, true) / 32768) * gain;
    const size = Math.abs(sample);
    if (size > KNEE) {
      sample = Math.sign(sample) * (KNEE + (1 - KNEE) * Math.tanh((size - KNEE) / (1 - KNEE)));
    }
    target.setInt16(offset, Math.round(sample * 32767), true);
  }
  return scaled;
}
