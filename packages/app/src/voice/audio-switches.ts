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

/** By how much music is lowered while a reply plays, and one step either way. */
export function useMusicLowering() {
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
  const step = useCallback(
    (delta: 1 | -1) => {
      // Louder music means less lowering: further along the list.
      const index = LOWERING_STEPS.indexOf(decibels) + delta;
      const value = LOWERING_STEPS[index];
      if (value === undefined) return;
      setDecibels(value);
      setDuckDecibels(value);
      void AsyncStorage.setItem("voice.musicLoweringDb", String(value)).catch(() => undefined);
    },
    [decibels],
  );
  return {
    // 1 (music lowered most) to `levels` (music left as it is).
    level: LOWERING_STEPS.indexOf(decibels) + 1,
    levels: LOWERING_STEPS.length,
    step,
    isQuietest: decibels === LOWERING_STEPS[0],
    isLoudest: decibels === LOWERING_STEPS[LOWERING_STEPS.length - 1],
  };
}
