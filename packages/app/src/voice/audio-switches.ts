import AsyncStorage from "@react-native-async-storage/async-storage";
import { useCallback, useEffect, useState } from "react";
import { setDuckDecibels, setPauseOnCall } from "@/voice/audio-output";

/** A device setting of the voice engine that is on unless switched off. */
function useStoredSwitch(key: string, apply: (on: boolean) => void): [boolean, () => void] {
  const [on, setOn] = useState(true);
  useEffect(() => {
    void AsyncStorage.getItem(key)
      .then((stored) => {
        const value = stored !== "false";
        setOn(value);
        apply(value);
        return null;
      })
      .catch(() => undefined);
  }, [key, apply]);
  const toggle = useCallback(() => {
    const next = !on;
    setOn(next);
    apply(next);
    void AsyncStorage.setItem(key, String(next)).catch(() => undefined);
  }, [key, apply, on]);
  return [on, toggle];
}

export function usePauseOnCall() {
  return useStoredSwitch("voice.pauseOnCall", setPauseOnCall);
}

// Offered amounts of music lowering in dB; the first is Android's own and the default.
const LOWERING_STEPS = [14, 10, 6, 3, 0];

/** By how much music is lowered while a reply plays, and a tap to the next amount. */
export function useMusicLowering(): [number, () => void] {
  const [decibels, setDecibels] = useState(LOWERING_STEPS[0]);
  useEffect(() => {
    void AsyncStorage.getItem("voice.musicLoweringDb")
      .then((stored) => {
        const value = stored === null ? LOWERING_STEPS[0] : Number(stored);
        if (LOWERING_STEPS.includes(value)) {
          setDecibels(value);
          setDuckDecibels(value);
        }
        return null;
      })
      .catch(() => undefined);
  }, []);
  const next = useCallback(() => {
    const value = LOWERING_STEPS[(LOWERING_STEPS.indexOf(decibels) + 1) % LOWERING_STEPS.length];
    setDecibels(value);
    setDuckDecibels(value);
    void AsyncStorage.setItem("voice.musicLoweringDb", String(value)).catch(() => undefined);
  }, [decibels]);
  return [decibels, next];
}
