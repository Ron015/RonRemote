import JSZip from 'jszip';

export interface ProjectFile {
  path: string; // Relative path inside RonRemote/ (e.g., app/src/main/java/...)
  name: string;
  extension: string;
  category:
    | 'Gradle & Config'
    | 'Manifest & XML'
    | 'Java Source'
    | 'Firebase Rules'
    | 'CI / GitHub'
    | 'Documentation';
  packageOrFolder: string;
  content: string;
  lines: number;
}

export interface AndroidScreenSpec {
  id: string;
  index: number;
  title: string;
  shortLabel: string;
  javaPath: string;
  xmlPath: string;
  summary: string;
  apiNote: string;
}

// Import every real Android Studio project file (including .github workflow & .gitignore) directly from disk
const rawModules = import.meta.glob(
  [
    '/android/RonRemote/**/*',
    '/android/RonRemote/.github/**/*',
    '/android/RonRemote/.gitignore',
  ],
  {
    query: '?raw',
    import: 'default',
    eager: true,
  }
) as Record<string, string>;

function classifyFile(relPath: string): {
  category: ProjectFile['category'];
  packageOrFolder: string;
} {
  if (
    relPath.startsWith('.github/') ||
    relPath.startsWith('scripts/') ||
    relPath === '.gitignore'
  ) {
    return {
      category: 'CI / GitHub',
      packageOrFolder: relPath.startsWith('.github/')
        ? '.github/workflows'
        : relPath.startsWith('scripts/')
          ? 'scripts'
          : 'git',
    };
  }
  if (relPath.startsWith('firebase/')) {
    return {category: 'Firebase Rules', packageOrFolder: 'firebase'};
  }
  if (relPath.startsWith('docs/') || relPath === 'README.md') {
    return {category: 'Documentation', packageOrFolder: 'docs'};
  }
  if (relPath.endsWith('.java')) {
    const match = relPath.match(/com\/ronremote\/([^/]+)\//);
    return {
      category: 'Java Source',
      packageOrFolder: match ? `com.ronremote.${match[1]}` : 'com.ronremote',
    };
  }
  if (relPath.endsWith('.xml')) {
    if (relPath.includes('/res/layout/')) {
      return {category: 'Manifest & XML', packageOrFolder: 'res/layout'};
    }
    if (relPath.includes('/res/values/')) {
      return {category: 'Manifest & XML', packageOrFolder: 'res/values'};
    }
    if (relPath.includes('/res/drawable/')) {
      return {category: 'Manifest & XML', packageOrFolder: 'res/drawable'};
    }
    if (relPath.includes('/res/xml/')) {
      return {category: 'Manifest & XML', packageOrFolder: 'res/xml'};
    }
    return {category: 'Manifest & XML', packageOrFolder: 'manifest'};
  }
  return {category: 'Gradle & Config', packageOrFolder: 'gradle'};
}

export const ANDROID_PROJECT_FILES: ProjectFile[] = Object.entries(rawModules)
  .map(([fullPath, content]) => {
    const relPath = fullPath.replace(/^\/android\/RonRemote\//, '');
    const segments = relPath.split('/');
    const name = segments[segments.length - 1];
    const dotIdx = name.lastIndexOf('.');
    const extension = dotIdx >= 0 ? name.slice(dotIdx + 1) : 'txt';
    const {category, packageOrFolder} = classifyFile(relPath);
    return {
      path: relPath,
      name,
      extension,
      category,
      packageOrFolder,
      content,
      lines: content.split('\n').length,
    };
  })
  .sort((a, b) => a.path.localeCompare(b.path));

export function getProjectFile(relPath: string): ProjectFile | undefined {
  return ANDROID_PROJECT_FILES.find((f) => f.path === relPath);
}

export const PROJECT_STATS = {
  totalFiles: ANDROID_PROJECT_FILES.length,
  javaFiles: ANDROID_PROJECT_FILES.filter((f) => f.extension === 'java').length,
  xmlFiles: ANDROID_PROJECT_FILES.filter((f) => f.extension === 'xml').length,
  totalLines: ANDROID_PROJECT_FILES.reduce((acc, f) => acc + f.lines, 0),
  javaPackages: new Set(
    ANDROID_PROJECT_FILES.filter((f) => f.category === 'Java Source').map(
      (f) => f.packageOrFolder
    )
  ).size,
};

export const ANDROID_SCREENS: AndroidScreenSpec[] = [
  {
    id: 'login',
    index: 1,
    title: 'Login',
    shortLabel: '01. Login',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/LoginActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_login.xml',
    summary:
      'Username + Password authentication mapped to Firebase Auth with local credential validation and automatic redirect on valid session.',
    apiNote: 'API 23–35 AppCompatActivity + CyberGridBackgroundView',
  },
  {
    id: 'register',
    index: 2,
    title: 'Registration',
    shortLabel: '02. Registration',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/RegisterActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_register.xml',
    summary:
      'Enforces globally unique lowercase usernames via atomic Firebase Realtime Database /usernames/{username} rules.',
    apiNote: 'Rolls back auth user automatically if username reservation conflicts',
  },
  {
    id: 'dashboard',
    index: 3,
    title: 'Dashboard',
    shortLabel: '03. Dashboard',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/DashboardActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_dashboard.xml',
    summary:
      'Displays live Global Unicast IPv6 state, AccessibilityService readiness, incoming consent approval prompts, and MediaProjection host launch.',
    apiNote: 'Requests POST_NOTIFICATIONS on API 33+ and fresh MediaProjection on API 34+',
  },
  {
    id: 'device_list',
    index: 4,
    title: 'Device List',
    shortLabel: '04. Device List',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/DeviceListActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_device_list.xml',
    summary:
      'Observes Firebase owner devices in real time, caches metadata in Room SQLite, and classifies Global IPv6 vs LAN-only reachability.',
    apiNote: 'RecyclerView + Room offline cache + Firebase presence onDisconnect',
  },
  {
    id: 'add_device',
    index: 5,
    title: 'Add Device',
    shortLabel: '05. Add Device',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/AddDeviceActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_add_device.xml',
    summary:
      'Binds this Android handset to the authenticated owner with its hardware-backed Android Keystore ECDSA P-256 SHA-256 fingerprint.',
    apiNote: 'KeyGenParameterSpec secp256r1 available natively from Android 6.0 (API 23)',
  },
  {
    id: 'connection',
    index: 6,
    title: 'Connection & IPv6 Diagnostics',
    shortLabel: '06. Connection',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/ConnectionActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_connection.xml',
    summary:
      'Performs direct IPv6 mutual HMAC-SHA256 handshake, AES-256-GCM session derivation, explicit ISP firewall diagnostics, and zero-relay WebRTC IPv6 ICE.',
    apiNote: 'Never falls back silently to a relay server; surfaces exact diagnostic codes',
  },
  {
    id: 'remote_viewer',
    index: 7,
    title: 'Remote Screen Viewer',
    shortLabel: '07. Screen Viewer',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/RemoteViewerActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_remote_viewer.xml',
    summary:
      'Hardware H.264 MediaCodec SurfaceView decoding with normalized touch/swipe/drag forwarding, RTT/FPS/dropped-frame telemetry, and rotation handling.',
    apiNote: 'Handles orientation changes without dropping the encrypted IPv6 socket',
  },
  {
    id: 'touch_controls',
    index: 8,
    title: 'Touch Controls Overlay',
    shortLabel: '08. Touch Controls',
    javaPath:
      'app/src/main/java/com/ronremote/user_interface/TouchControlsPanelController.java',
    xmlPath: 'app/src/main/res/layout/view_touch_controls_overlay.xml',
    summary:
      'Dispatches Back, Home, Recents, Drag mode, directional scroll, and focused-field remote text injection through RonRemoteAccessibilityService.',
    apiNote: 'API 24+ GestureDescription; graceful API 23 AccessibilityNodeInfo fallback',
  },
  {
    id: 'file_manager',
    index: 9,
    title: 'File Manager (SAF)',
    shortLabel: '09. File Manager',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/FileManagerActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_file_manager.xml',
    summary:
      'Browses user-approved Storage Access Framework folders and runs encrypted 48 KB chunked multi-file transfers with live speed, pause, resume, and cancel.',
    apiNote: 'Uses ACTION_OPEN_DOCUMENT_TREE persistent URI grants for API 29–35 Scoped Storage',
  },
  {
    id: 'audio_controls',
    index: 10,
    title: 'Audio & Clipboard Controls',
    shortLabel: '10. Audio Controls',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/AudioControlsActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_audio_controls.xml',
    summary:
      'Full-duplex 16 kHz PCM two-way audio with AcousticEchoCanceler, mic mute, volume slider, and user-consented clipboard sharing.',
    apiNote: 'Runtime RECORD_AUDIO check + FOREGROUND_SERVICE_TYPE_MICROPHONE on API 30+',
  },
  {
    id: 'quality_settings',
    index: 11,
    title: 'Quality Settings',
    shortLabel: '11. Quality Settings',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/QualitySettingsActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_quality_settings.xml',
    summary:
      'Configures Low (480p/15fps), Balanced (720p/30fps), High (1080p/30fps), and Ultra (Device Max/60fps) presets, ABR toggle, bitrate slider, and BandwidthGraphView.',
    apiNote: 'Updates MediaCodec runtime bitrate dynamically via PARAMETER_KEY_VIDEO_BITRATE',
  },
  {
    id: 'security_settings',
    index: 12,
    title: 'Security Settings',
    shortLabel: '12. Security Settings',
    javaPath:
      'app/src/main/java/com/ronremote/user_interface/SecuritySettingsActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_security_settings.xml',
    summary:
      'Inspects Keystore ECDSA fingerprint, enforces explicit per-session approval prompts, sets session token expiration TTL (5–240 min), and opens Accessibility settings.',
    apiNote: 'Keys stored in AndroidKeyStore; excluded from cloud backups via data_extraction_rules.xml',
  },
  {
    id: 'session_history',
    index: 13,
    title: 'Session History',
    shortLabel: '13. Session History',
    javaPath: 'app/src/main/java/com/ronremote/user_interface/SessionHistoryActivity.java',
    xmlPath: 'app/src/main/res/layout/activity_session_history.xml',
    summary:
      'Local Room SQLite audit log of completed Controller and Host sessions showing peer IPv6, duration, average RTT, FPS, transferred MB, and disconnect reason.',
    apiNote: 'All Room queries execute off the main thread via RonRemoteApplication ioExecutor',
  },
];

export async function downloadAndroidProjectZip(): Promise<void> {
  const zip = new JSZip();
  const root = zip.folder('RonRemote');
  if (!root) return;

  for (const file of ANDROID_PROJECT_FILES) {
    root.file(file.path, file.content);
  }

  const blob = await zip.generateAsync({type: 'blob'});
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = 'RonRemote-AndroidStudio.zip';
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  URL.revokeObjectURL(url);
}
