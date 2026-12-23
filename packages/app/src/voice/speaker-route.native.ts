import { setSpeakerPreferred } from "@getpaseo/expo-two-way-audio";
import { Platform } from "react-native";

export const canChooseSpeaker = Platform.OS === "android";

export { setSpeakerPreferred };
