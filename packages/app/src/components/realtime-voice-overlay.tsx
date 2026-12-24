import { LoadingSpinner } from "@/components/ui/loading-spinner";
import { useEffect, useMemo } from "react";
import { useTranslation } from "react-i18next";
import { Pressable, Text, View } from "react-native";
import { StyleSheet, useUnistyles } from "react-native-unistyles";
import Mic from "lucide-react-native/icons/mic";
import MicOff from "lucide-react-native/icons/mic-off";
import Square from "lucide-react-native/icons/square";
import Volume2 from "lucide-react-native/icons/volume-2";
import { FOOTER_HEIGHT, useIsCompactFormFactor, VOICE_ROW_HEIGHT } from "@/constants/layout";
import { useVoiceTelemetry } from "@/contexts/voice-context";
import { canChooseAudioOutput } from "@/voice/audio-output";
import { cycleVoiceVolume, restoreVoiceVolume, useVoiceVolume } from "@/voice/playback-volume";
import { VolumeMeter } from "./volume-meter";
import { VoiceOutputMenu } from "./voice-output-menu";

interface RealtimeVoiceOverlayProps {
  isMuted: boolean;
  isSwitching: boolean;
  onToggleMute: () => void;
  onStop: () => void;
}

const OVERLAY_BUTTON_SIZE = 44;
const OVERLAY_VERTICAL_PADDING = (FOOTER_HEIGHT - OVERLAY_BUTTON_SIZE) / 2;
const COMPACT_BUTTON_SIZE = 32;

export function RealtimeVoiceOverlay({
  isMuted,
  isSwitching,
  onToggleMute,
  onStop,
}: RealtimeVoiceOverlayProps) {
  const isCompact = useIsCompactFormFactor();
  const { theme } = useUnistyles();
  const { t } = useTranslation();
  const { volume, isSpeaking } = useVoiceTelemetry();
  const volumeLevel = useVoiceVolume();
  useEffect(() => {
    void restoreVoiceVolume().catch(() => undefined);
  }, []);
  const volumeButtonStyle = useMemo(() => [styles.actionButton, styles.muteButton], []);
  const muteButtonStyle = useMemo(
    () => [
      styles.actionButton,
      styles.muteButton,
      isMuted ? styles.muteButtonMuted : undefined,
      isSwitching ? styles.buttonDisabled : undefined,
    ],
    [isMuted, isSwitching],
  );
  const stopButtonStyle = useMemo(
    () => [styles.actionButton, styles.stopButton, isSwitching ? styles.buttonDisabled : undefined],
    [isSwitching],
  );
  return (
    <View style={styles.container}>
      <View style={styles.meterContainer}>
        <VolumeMeter
          volume={volume}
          isMuted={isMuted}
          isSpeaking={isSpeaking}
          orientation="horizontal"
          variant="compact"
        />
      </View>

      <View style={styles.actionsContainer}>
        {canChooseAudioOutput ? (
          <VoiceOutputMenu size={isCompact ? COMPACT_BUTTON_SIZE : OVERLAY_BUTTON_SIZE} />
        ) : null}

        {canChooseAudioOutput ? null : (
          // Without an output menu to hold it, the volume step is a button of its own.
          <Pressable
            onPress={cycleVoiceVolume}
            accessibilityRole="button"
            accessibilityLabel={t("realtimeVoice.actions.volume", { level: volumeLevel })}
            style={volumeButtonStyle}
          >
            <Volume2 size={theme.iconSize.sm} color={theme.colors.foreground} strokeWidth={2.5} />
            <Text style={styles.volumeLevel}>{volumeLevel}</Text>
          </Pressable>
        )}

        <Pressable
          onPress={onToggleMute}
          disabled={isSwitching}
          accessibilityRole="button"
          accessibilityLabel={
            isMuted ? t("realtimeVoice.actions.unmute") : t("realtimeVoice.actions.mute")
          }
          style={muteButtonStyle}
        >
          {isMuted ? (
            <MicOff size={theme.iconSize.lg} color={theme.colors.palette.white} strokeWidth={2.5} />
          ) : (
            <Mic size={theme.iconSize.lg} color={theme.colors.foreground} strokeWidth={2.5} />
          )}
        </Pressable>

        <Pressable
          onPress={onStop}
          disabled={isSwitching}
          accessibilityRole="button"
          accessibilityLabel={t("realtimeVoice.actions.stop")}
          style={stopButtonStyle}
        >
          {isSwitching ? (
            <LoadingSpinner size="small" color={theme.colors.palette.white} />
          ) : (
            <Square
              size={theme.iconSize.lg}
              color={theme.colors.palette.white}
              fill={theme.colors.palette.white}
              strokeWidth={2.5}
            />
          )}
        </Pressable>
      </View>
    </View>
  );
}

const styles = StyleSheet.create((theme) => ({
  container: {
    flexDirection: "row",
    alignItems: "center",
    width: "100%",
    height: { xs: VOICE_ROW_HEIGHT, md: FOOTER_HEIGHT },
    borderRadius: theme.borderRadius["2xl"],
    justifyContent: "space-between",
    paddingHorizontal: theme.spacing[2],
    paddingVertical: { xs: 0, md: OVERLAY_VERTICAL_PADDING },
    backgroundColor: theme.colors.surface1,
    borderWidth: theme.borderWidth[1],
    borderColor: theme.colors.border,
  },
  meterContainer: {
    flex: 1,
    // Three dots must stay whole, however narrow the panel is beside the text field.
    minWidth: 32,
    alignSelf: "stretch",
    alignItems: "center",
    justifyContent: "center",
  },
  actionsContainer: {
    flexDirection: "row",
    alignItems: "center",
    gap: theme.spacing[1],
  },
  actionButton: {
    width: { xs: COMPACT_BUTTON_SIZE, md: OVERLAY_BUTTON_SIZE },
    height: { xs: COMPACT_BUTTON_SIZE, md: OVERLAY_BUTTON_SIZE },
    borderRadius: theme.borderRadius.full,
    alignItems: "center",
    justifyContent: "center",
  },
  muteButton: {
    backgroundColor: theme.colors.surface0,
    borderWidth: theme.borderWidth[1],
    borderColor: theme.colors.border,
  },
  muteButtonMuted: {
    backgroundColor: theme.colors.palette.red[600],
    borderColor: theme.colors.palette.red[800],
  },
  stopButton: {
    backgroundColor: theme.colors.palette.red[600],
    borderWidth: theme.borderWidth[1],
    borderColor: theme.colors.palette.red[800],
  },
  volumeLevel: {
    color: theme.colors.foreground,
    fontSize: theme.fontSize.sm,
    lineHeight: theme.fontSize.sm + 2,
  },
  buttonDisabled: {
    opacity: 0.5,
  },
}));
