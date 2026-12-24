import AsyncStorage from "@react-native-async-storage/async-storage";
import { useCallback, useEffect, useState } from "react";
import { setPauseOnCall } from "@/voice/audio-output";

const STORAGE_KEY = "voice.pauseOnCall";

/** Whether a phone call pauses the conversation on this device. On unless switched off. */
export function usePauseOnCall(): [boolean, () => void] {
  const [pause, setPause] = useState(true);
  useEffect(() => {
    void AsyncStorage.getItem(STORAGE_KEY)
      .then((stored) => {
        const value = stored !== "false";
        setPause(value);
        setPauseOnCall(value);
        return null;
      })
      .catch(() => undefined);
  }, []);
  const toggle = useCallback(() => {
    const next = !pause;
    setPause(next);
    setPauseOnCall(next);
    void AsyncStorage.setItem(STORAGE_KEY, String(next)).catch(() => undefined);
  }, [pause]);
  return [pause, toggle];
}
