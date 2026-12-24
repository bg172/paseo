import AsyncStorage from "@react-native-async-storage/async-storage";
import { useCallback, useEffect, useState } from "react";
import { setDuckOtherAudio, setPauseOnCall } from "@/voice/audio-output";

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

export function useMusicLowering() {
  return useStoredSwitch("voice.musicLowering", setDuckOtherAudio);
}
