import { useCallback, useState, type ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { Text, View } from "react-native";
import { StyleSheet, withUnistyles } from "react-native-unistyles";
import Minus from "lucide-react-native/icons/minus";
import Plus from "lucide-react-native/icons/plus";
import Music from "lucide-react-native/icons/music";
import Volume2 from "lucide-react-native/icons/volume-2";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { ToolbarButton } from "@/components/ui/pane-content-toolbar";
import { useMusicLowering, usePauseOnCall } from "@/voice/audio-switches";
import { stepVoiceVolume, useVoiceVolume, VOICE_VOLUME_LEVELS } from "@/voice/playback-volume";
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
const MinusIcon = withUnistyles(Minus, (theme) => ({
  size: theme.iconSize.md,
  color: theme.colors.foreground,
}));
const PlusIcon = withUnistyles(Plus, (theme) => ({
  size: theme.iconSize.md,
  color: theme.colors.foreground,
}));
const musicIcon = <MusicIcon />;
const volumeIcon = <VolumeRowIcon />;
const minusIcon = <MinusIcon />;
const plusIcon = <PlusIcon />;

// Not a menu item: it has two buttons, and the menu stays open while they are tried.
function StepRow(props: {
  icon: ReactNode;
  title: string;
  level: number;
  levels: number;
  atMin: boolean;
  atMax: boolean;
  onStep: (delta: 1 | -1) => void;
}) {
  const { t } = useTranslation();
  const { onStep } = props;
  const down = useCallback(() => onStep(-1), [onStep]);
  const up = useCallback(() => onStep(1), [onStep]);
  return (
    <View style={styles.row}>
      {props.icon}
      <Text style={styles.rowTitle} numberOfLines={1}>
        {props.title}
      </Text>
      <ToolbarButton
        round
        label={`${props.title}: ${t("realtimeVoice.actions.quieter")}`}
        disabled={props.atMin}
        onPress={down}
      >
        {minusIcon}
      </ToolbarButton>
      <Text style={styles.rowValue}>{`${props.level}/${props.levels}`}</Text>
      <ToolbarButton
        round
        label={`${props.title}: ${t("realtimeVoice.actions.louder")}`}
        disabled={props.atMax}
        onPress={up}
      >
        {plusIcon}
      </ToolbarButton>
    </View>
  );
}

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

// Wide enough for a volume row and its two buttons on one line.
const MENU_WIDTH = 320;

export function VoiceOutputMenu({ size }: { size: number }) {
  const { t } = useTranslation();
  const [outputs, setOutputs] = useState<AudioOutput[]>([]);
  const volumeLevel = useVoiceVolume();
  const music = useMusicLowering();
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
        width={MENU_WIDTH}
        sheetTitle={t("realtimeVoice.actions.audioOutput")}
      >
        {outputs.map((output) => (
          <OutputItem key={output.id} output={output} />
        ))}
        <DropdownMenuSeparator />
        <StepRow
          icon={volumeIcon}
          title={t("realtimeVoice.actions.voiceVolume")}
          level={volumeLevel}
          levels={VOICE_VOLUME_LEVELS}
          atMin={volumeLevel === 1}
          atMax={volumeLevel === VOICE_VOLUME_LEVELS}
          onStep={stepVoiceVolume}
        />
        <StepRow
          icon={musicIcon}
          title={t("realtimeVoice.actions.musicLowering")}
          level={music.level}
          levels={music.levels}
          atMin={music.isQuietest}
          atMax={music.isLoudest}
          onStep={music.step}
        />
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
  row: {
    flexDirection: "row",
    alignItems: "center",
    gap: theme.spacing[1],
    paddingLeft: theme.spacing[3],
    paddingRight: theme.spacing[1],
    paddingVertical: theme.spacing[1],
  },
  rowTitle: {
    flex: 1,
    marginLeft: theme.spacing[1],
    color: theme.colors.foreground,
    fontSize: theme.fontSize.sm,
  },
  rowValue: {
    minWidth: 24,
    textAlign: "center",
    color: theme.colors.foreground,
    fontSize: theme.fontSize.sm,
  },
}));
