import { useCallback, useState } from "react";
import { useTranslation } from "react-i18next";
import { StyleSheet, withUnistyles } from "react-native-unistyles";
import Music from "lucide-react-native/icons/music";
import Volume2 from "lucide-react-native/icons/volume-2";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { useMusicLowering, usePauseOnCall } from "@/voice/audio-switches";
import { cycleVoiceVolume, useVoiceVolume } from "@/voice/playback-volume";
import { getAudioOutputs, setAudioOutput, type AudioOutput } from "@/voice/audio-output";

const OutputIcon = withUnistyles(Volume2, (theme) => ({
  size: theme.iconSize.lg,
  color: theme.colors.foreground,
}));

const MusicIcon = withUnistyles(Music, (theme) => ({
  size: theme.iconSize.md,
  color: theme.colors.foreground,
}));
const VolumeRowIcon = withUnistyles(Volume2, (theme) => ({
  size: theme.iconSize.md,
  color: theme.colors.foreground,
}));
const musicIcon = <MusicIcon />;
const volumeIcon = <VolumeRowIcon />;

function OutputItem({ output }: { output: AudioOutput }) {
  const { t } = useTranslation();
  const select = useCallback(() => setAudioOutput(output.id), [output.id]);
  const kind = t(`realtimeVoice.outputs.${output.type}`);
  // Built-in outputs carry the phone's model as their name, which says nothing.
  const external = output.type !== "earpiece" && output.type !== "speaker";
  return (
    <DropdownMenuItem selected={output.selected} showSelectedCheck onSelect={select}>
      {external && output.name ? `${kind}: ${output.name}` : kind}
    </DropdownMenuItem>
  );
}

export function VoiceOutputMenu({ size }: { size: number }) {
  const { t } = useTranslation();
  const [outputs, setOutputs] = useState<AudioOutput[]>([]);
  const volumeLevel = useVoiceVolume();
  const [musicLowering, toggleMusicLowering] = useMusicLowering();
  // Also applies the stored choice to the engine when the panel appears.
  const [pauseOnCall, togglePauseOnCall] = usePauseOnCall();
  // Read on every opening: headsets come and go.
  const refresh = useCallback((open: boolean) => {
    if (open) setOutputs(getAudioOutputs());
  }, []);
  const buttonStyle = [styles.button, { width: size, height: size }];
  return (
    <DropdownMenu onOpenChange={refresh}>
      <DropdownMenuTrigger
        accessibilityRole="button"
        accessibilityLabel={t("realtimeVoice.actions.audioOutput")}
        style={buttonStyle}
      >
        <OutputIcon strokeWidth={2.5} />
      </DropdownMenuTrigger>
      <DropdownMenuContent
        side="top"
        align="end"
        sheetTitle={t("realtimeVoice.actions.audioOutput")}
      >
        {outputs.map((output) => (
          <OutputItem key={output.id} output={output} />
        ))}
        <DropdownMenuSeparator />
        {/* Stays open, so several steps can be tried in a row. */}
        <DropdownMenuItem leading={volumeIcon} closeOnSelect={false} onSelect={cycleVoiceVolume}>
          {t("realtimeVoice.actions.volume", { level: volumeLevel })}
        </DropdownMenuItem>
        {/* Android lowers other audio by a fixed amount (to a fifth, -14 dB); an app can only ask or not. */}
        <DropdownMenuItem leading={musicIcon} closeOnSelect={false} onSelect={toggleMusicLowering}>
          {t("realtimeVoice.actions.musicLowering", { value: musicLowering ? "−14 dB" : "0" })}
        </DropdownMenuItem>
        <DropdownMenuItem selected={pauseOnCall} showSelectedCheck onSelect={togglePauseOnCall}>
          {t("realtimeVoice.actions.pauseOnCall")}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

const styles = StyleSheet.create((theme) => ({
  button: {
    borderRadius: theme.borderRadius.full,
    alignItems: "center",
    justifyContent: "center",
    backgroundColor: theme.colors.surface0,
    borderWidth: theme.borderWidth[1],
    borderColor: theme.colors.border,
  },
}));
