import { addExpoTwoWayAudioEventListener } from "@getpaseo/expo-two-way-audio";
import { AppRegistry } from "react-native";

// Runs for as long as voice mode is on (the native module ends it), so that timers such as the reconnect keep firing
// with the screen off.
AppRegistry.registerHeadlessTask("PaseoVoiceCall", () => () => new Promise<void>(() => {}));

export { startVoiceCall, stopVoiceCall } from "@getpaseo/expo-two-way-audio";
export {
  confirmVoiceCall,
  openVoiceOverlaySettings,
  setVoiceCallMuted,
  takeVoiceOverlayPrompt,
} from "@getpaseo/expo-two-way-audio";

/** The Mute and Hang up buttons shown while the app is not visible. */
export function onVoiceCallAction(handler: (action: "hangUp" | "toggleMute") => void): () => void {
  const subscription = addExpoTwoWayAudioEventListener("onVoiceCallAction", (event) =>
    handler(event.data),
  );
  return () => subscription.remove();
}
