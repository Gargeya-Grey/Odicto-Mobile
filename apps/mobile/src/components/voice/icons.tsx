import type { LucideIcon, LucideProps } from 'lucide-react';
import {
  ArrowLeft as ArrowLeftIcon,
  Check as CheckIcon,
  ChevronDown as ChevronDownIcon,
  ChevronRight as ChevronRightIcon,
  AudioLines as AudioLinesIcon,
  KeyRound as KeyRoundIcon,
  Keyboard as KeyboardIcon,
  Radio as RadioIcon,
  Smartphone as SmartphoneIcon,
  Sparkles as SparklesIcon,
  SunMoon as SunMoonIcon,
  WandSparkles as WandSparklesIcon,
  CircleAlert as CircleAlertIcon,
  Copy as CopyIcon,
  History as HistoryIcon,
  House as HouseIcon,
  Info as InfoIcon,
  Lock as LockIcon,
  Mic as MicIcon,
  Moon as MoonIcon,
  Search as SearchIcon,
  Settings as SettingsIcon,
  Settings2 as Settings2Icon,
  Sun as SunIcon,
  Trash2 as Trash2Icon,
  X as XIcon,
} from 'lucide-react';

/** One line weight for every icon in the Android screens. */
const ICON_STROKE = 1.75;

function thin(Icon: LucideIcon) {
  function ThinIcon(props: LucideProps) {
    return <Icon strokeWidth={ICON_STROKE} aria-hidden="true" {...props} />;
  }
  return ThinIcon;
}

export const ArrowLeft = thin(ArrowLeftIcon);
export const Check = thin(CheckIcon);
export const ChevronDown = thin(ChevronDownIcon);
export const ChevronRight = thin(ChevronRightIcon);
export const AudioLines = thin(AudioLinesIcon);
export const KeyRound = thin(KeyRoundIcon);
export const Keyboard = thin(KeyboardIcon);
export const Radio = thin(RadioIcon);
export const Smartphone = thin(SmartphoneIcon);
export const Sparkles = thin(SparklesIcon);
export const SunMoon = thin(SunMoonIcon);
export const WandSparkles = thin(WandSparklesIcon);
export const CircleAlert = thin(CircleAlertIcon);
export const Copy = thin(CopyIcon);
export const History = thin(HistoryIcon);
export const Home = thin(HouseIcon);
export const Info = thin(InfoIcon);
export const Lock = thin(LockIcon);
export const Mic = thin(MicIcon);
export const Moon = thin(MoonIcon);
export const Search = thin(SearchIcon);
export const Settings = thin(SettingsIcon);
export const Settings2 = thin(Settings2Icon);
export const Sun = thin(SunIcon);
export const Trash2 = thin(Trash2Icon);
export const X = thin(XIcon);
