import {
  ArrowLeft,
  ChevronRight,
  Mic,
  MicOff,
  Pause,
  Play,
  RotateCw,
  ShieldCheck,
  Smartphone,
  Upload,
  Volume2,
  X,
} from 'lucide-react';
import {useEffect, useState, type MouseEvent} from 'react';
import {
  ANDROID_SCREENS,
  getProjectFile,
  type AndroidScreenSpec,
} from '../data/androidProjectFiles';
import {CodeViewer} from './CodeViewer';

interface SimTransfer {
  id: string;
  name: string;
  direction: 'UPLOAD' | 'DOWNLOAD';
  sizeMb: number;
  progress: number;
  speedMbps: number;
  state: 'RUNNING' | 'PAUSED' | 'COMPLETED' | 'CANCELLED';
}

const QUALITY_PRESETS = [
  {id: 'LOW', label: 'Low', res: '480p', fps: 15, mbps: 1.2},
  {id: 'BALANCED', label: 'Balanced', res: '720p', fps: 30, mbps: 3.0},
  {id: 'HIGH', label: 'High', res: '1080p', fps: 30, mbps: 6.0},
  {id: 'ULTRA', label: 'Ultra', res: 'Device Max', fps: 60, mbps: 12.0},
] as const;

export function AndroidDeviceSimulator() {
  const [activeScreenId, setActiveScreenId] = useState<string>('dashboard');
  const [codeTab, setCodeTab] = useState<'java' | 'xml'>('java');

  // Interactive Android Simulator States
  const [username, setUsername] = useState('ops_ron');
  const [loginFeedback, setLoginFeedback] = useState('');
  const [hostSharingActive, setHostSharingActive] = useState(true);
  const [selectedPeer, setSelectedPeer] = useState({
    name: 'Pixel 8 Pro (Host)',
    ipv6: '2405:201:300a:8812::9f1',
    port: 48620,
    api: 35,
  });
  const [connMode, setConnMode] = useState<'direct' | 'firewall' | 'webrtc'>('direct');
  const [qualityId, setQualityId] = useState<'LOW' | 'BALANCED' | 'HIGH' | 'ULTRA'>('BALANCED');
  const [adaptiveAbr, setAdaptiveAbr] = useState(true);
  const [targetBitrate, setTargetBitrate] = useState(3.0);
  const [requireConsent, setRequireConsent] = useState(true);
  const [sessionTtl, setSessionTtl] = useState(60);

  // Remote Screen Viewer & Touch Controls
  const [showTouchOverlay, setShowTouchOverlay] = useState(true);
  const [dragMode, setDragMode] = useState(false);
  const [landscape, setLandscape] = useState(false);
  const [remoteTextInput, setRemoteTextInput] = useState('');
  const [lastGestureLog, setLastGestureLog] = useState('Ready — tap or interact with remote screen');
  const [touchRipple, setTouchRipple] = useState<{x: number; y: number; key: number} | null>(null);

  // Audio & Clipboard
  const [audioActive, setAudioActive] = useState(true);
  const [micMuted, setMicMuted] = useState(false);
  const [remoteVolume, setRemoteVolume] = useState(85);
  const [clipboardNotice, setClipboardNotice] = useState('');

  // File Manager Transfers
  const [safGranted, setSafGranted] = useState(true);
  const [transfers, setTransfers] = useState<SimTransfer[]>([
    {
      id: 'tx_1',
      name: 'network_capture_v6.pcap',
      direction: 'UPLOAD',
      sizeMb: 24.8,
      progress: 64,
      speedMbps: 14.2,
      state: 'RUNNING',
    },
    {
      id: 'tx_2',
      name: 'device_diagnostics.pdf',
      direction: 'DOWNLOAD',
      sizeMb: 6.4,
      progress: 100,
      speedMbps: 0,
      state: 'COMPLETED',
    },
  ]);

  // Animate active simulated file transfer progress cleanly
  useEffect(() => {
    const timer = window.setInterval(() => {
      setTransfers((prev) =>
        prev.map((t) => {
          if (t.state !== 'RUNNING') return t;
          const next = Math.min(100, t.progress + 3);
          return {
            ...t,
            progress: next,
            state: next >= 100 ? 'COMPLETED' : 'RUNNING',
            speedMbps: next >= 100 ? 0 : t.speedMbps,
          };
        })
      );
    }, 900);
    return () => window.clearInterval(timer);
  }, []);

  const currentScreen: AndroidScreenSpec =
    ANDROID_SCREENS.find((s) => s.id === activeScreenId) ?? ANDROID_SCREENS[0];
  const javaFile = getProjectFile(currentScreen.javaPath);
  const xmlFile = getProjectFile(currentScreen.xmlPath);
  const currentPreset =
    QUALITY_PRESETS.find((p) => p.id === qualityId) ?? QUALITY_PRESETS[1];

  const handleRemoteSurfaceClick = (e: MouseEvent<HTMLDivElement>) => {
    const rect = e.currentTarget.getBoundingClientRect();
    const nx = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    const ny = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height));
    const px = Math.round(nx * (landscape ? 1280 : 720));
    const py = Math.round(ny * (landscape ? 720 : 1280));
    setTouchRipple({x: nx * 100, y: ny * 100, key: Date.now()});
    setLastGestureLog(
      `${dragMode ? 'DRAG' : 'TAP'} norm(${nx.toFixed(2)}, ${ny.toFixed(2)}) -> host(${px}px, ${py}px)`
    );
  };

  const handleEnqueueSimUpload = () => {
    const id = `tx_${Date.now().toString().slice(-4)}`;
    setTransfers((prev) => [
      {
        id,
        name: `field_report_${prev.length + 1}.zip`,
        direction: 'UPLOAD',
        sizeMb: 18.2,
        progress: 8,
        speedMbps: 16.5,
        state: 'RUNNING',
      },
      ...prev,
    ]);
  };

  const renderAndroidScreenContent = () => {
    switch (activeScreenId) {
      case 'login':
        return (
          <div className="p-4 flex flex-col justify-center h-full space-y-4">
            <div>
              <h3 className="text-xl font-bold text-[#EDF2FA]">RonRemote</h3>
              <p className="text-[11px] text-[#94A3C0] mt-0.5">
                Encrypted IPv6 Android-to-Android Remote Access
              </p>
            </div>
            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3.5 space-y-2.5">
              <p className="text-sm font-semibold text-[#EDF2FA]">Sign In</p>
              <input
                type="text"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                placeholder="Unique username"
                className="w-full px-3 py-2 text-xs bg-[#080C17] border border-[#253052] rounded-md text-[#EDF2FA]"
              />
              <input
                type="password"
                defaultValue="••••••••••"
                placeholder="Password"
                className="w-full px-3 py-2 text-xs bg-[#080C17] border border-[#253052] rounded-md text-[#EDF2FA]"
              />
              {loginFeedback && (
                <p className="text-[11px] text-[#22C55E]">{loginFeedback}</p>
              )}
              <button
                type="button"
                onClick={() => {
                  setLoginFeedback(`Signed in as @${username}`);
                  setActiveScreenId('dashboard');
                }}
                className="w-full py-2 text-xs font-semibold text-white bg-[#9D4EDD] hover:bg-[#B56BFF] rounded-md cursor-pointer"
              >
                Sign In
              </button>
              <button
                type="button"
                onClick={() => setActiveScreenId('register')}
                className="w-full py-2 text-xs font-medium text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded-md cursor-pointer"
              >
                Create Account
              </button>
            </div>
          </div>
        );

      case 'register':
        return (
          <div className="p-4 flex flex-col justify-center h-full space-y-3">
            <div>
              <h3 className="text-lg font-bold text-[#EDF2FA]">Create Account</h3>
              <p className="text-[11px] text-[#94A3C0] mt-0.5">
                Unique usernames bound to Android Keystore identities.
              </p>
            </div>
            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3.5 space-y-2.5">
              <input
                type="text"
                defaultValue="netops_android"
                placeholder="Username (3-24 lowercase)"
                className="w-full px-3 py-2 text-xs bg-[#080C17] border border-[#253052] rounded-md text-[#EDF2FA]"
              />
              <input
                type="password"
                defaultValue="StrongPass2026!"
                placeholder="Password (min 8 chars)"
                className="w-full px-3 py-2 text-xs bg-[#080C17] border border-[#253052] rounded-md text-[#EDF2FA]"
              />
              <input
                type="password"
                defaultValue="StrongPass2026!"
                placeholder="Confirm password"
                className="w-full px-3 py-2 text-xs bg-[#080C17] border border-[#253052] rounded-md text-[#EDF2FA]"
              />
              <button
                type="button"
                onClick={() => setActiveScreenId('dashboard')}
                className="w-full py-2 text-xs font-semibold text-white bg-[#9D4EDD] hover:bg-[#B56BFF] rounded-md cursor-pointer"
              >
                Register Account
              </button>
              <button
                type="button"
                onClick={() => setActiveScreenId('login')}
                className="w-full py-2 text-xs text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded-md cursor-pointer"
              >
                Back to Sign In
              </button>
            </div>
          </div>
        );

      case 'dashboard':
        return (
          <div className="p-3.5 space-y-3">
            <div className="flex items-center justify-between">
              <h3 className="text-base font-bold text-[#EDF2FA]">RonRemote</h3>
              <button
                type="button"
                onClick={() => setActiveScreenId('login')}
                className="px-2.5 py-1 text-[11px] text-[#C6D2E8] bg-[#101627] border border-[#253052] rounded-md cursor-pointer"
              >
                Sign Out
              </button>
            </div>

            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-1.5">
              <p className="text-[11px] font-semibold text-[#B56BFF]">
                This Device Identity &amp; IPv6
              </p>
              <p className="text-xs font-semibold text-[#EDF2FA]">
                Google Pixel 9 Pro (API 35)
              </p>
              <p className="text-[11px] font-mono text-[#94A3C0] break-all">
                Global IPv6 (Wi-Fi): 2600:1700:4a90:1c20::42b
              </p>
              <p className="text-[11px] text-[#22C55E]">
                Accessibility Control: Enabled (session-guarded)
              </p>
              <button
                type="button"
                onClick={() => setHostSharingActive((v) => !v)}
                className="w-full mt-2 py-2 text-xs font-semibold text-white bg-[#9D4EDD] hover:bg-[#B56BFF] rounded-md cursor-pointer"
              >
                {hostSharingActive
                  ? 'Host Screen Sharing Active (Tap to Stop)'
                  : 'Enable Host Screen Sharing'}
              </button>
            </div>

            <div className="space-y-1.5">
              {[
                {id: 'device_list', label: 'Device List & Connect'},
                {id: 'add_device', label: 'Register / Authorize This Device'},
                {id: 'file_manager', label: 'File Manager (SAF)'},
                {id: 'audio_controls', label: 'Audio & Clipboard Controls'},
                {id: 'quality_settings', label: 'Video Quality Settings'},
                {id: 'security_settings', label: 'Security & Keystore Settings'},
                {id: 'session_history', label: 'Session History'},
              ].map((nav) => (
                <button
                  key={nav.id}
                  type="button"
                  onClick={() => setActiveScreenId(nav.id)}
                  className="w-full px-3 py-2 text-xs text-left text-[#EDF2FA] bg-[#101627] hover:bg-[#172038] border border-[#253052] rounded-md flex items-center justify-between cursor-pointer"
                >
                  <span>{nav.label}</span>
                  <ChevronRight className="w-3.5 h-3.5 text-[#637394]" />
                </button>
              ))}
            </div>
          </div>
        );

      case 'device_list':
        return (
          <div className="p-3.5 space-y-3">
            <div className="flex items-center justify-between">
              <h3 className="text-sm font-bold text-[#EDF2FA]">Authorized Devices</h3>
              <button
                type="button"
                onClick={() => setActiveScreenId('add_device')}
                className="px-2.5 py-1 text-[11px] font-semibold text-white bg-[#9D4EDD] rounded-md cursor-pointer"
              >
                Add Device
              </button>
            </div>

            {[
              {
                name: 'Pixel 8 Pro (Host)',
                ipv6: '2405:201:300a:8812::9f1',
                port: 48620,
                status: 'Global IPv6 ready',
                online: true,
                api: 35,
              },
              {
                name: 'Galaxy S23 Field Unit',
                ipv6: '2607:fb90:8a11:200::14e',
                port: 48620,
                status: 'Global IPv6 ready',
                online: true,
                api: 34,
              },
              {
                name: 'Legacy Nexus 6P (Lab)',
                ipv6: 'fe80::1a2b:3cff:fe4d:5e6f',
                port: 48620,
                status: 'Non-global IPv6 (LAN only)',
                online: false,
                api: 23,
              },
            ].map((dev) => (
              <div
                key={dev.name}
                className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-1.5"
              >
                <div className="flex items-center justify-between gap-2">
                  <span className="text-xs font-semibold text-[#EDF2FA] truncate">
                    {dev.name}
                  </span>
                  <span
                    className={`text-[10px] shrink-0 ${
                      dev.online ? 'text-[#22C55E]' : 'text-[#F59E0B]'
                    }`}
                  >
                    {dev.status}
                  </span>
                </div>
                <p className="text-[10.5px] font-mono text-[#94A3C0] break-all">
                  [{dev.ipv6}]:{dev.port} · API {dev.api}
                </p>
                <button
                  type="button"
                  disabled={!dev.online}
                  onClick={() => {
                    setSelectedPeer(dev);
                    setConnMode('direct');
                    setActiveScreenId('connection');
                  }}
                  className="w-full mt-1 py-1.5 text-xs font-semibold text-white bg-[#9D4EDD] disabled:bg-[#3C1E5C] disabled:text-[#8595B5] rounded-md cursor-pointer"
                >
                  {dev.online ? 'Connect Direct IPv6' : 'Offline / LAN Only'}
                </button>
              </div>
            ))}
          </div>
        );

      case 'add_device':
        return (
          <div className="p-3.5 space-y-3">
            <h3 className="text-sm font-bold text-[#EDF2FA]">Register Android Device</h3>
            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-2.5">
              <label className="block text-[11px] text-[#94A3C0]">Device Alias</label>
              <input
                type="text"
                defaultValue="Google Pixel 9 Pro"
                className="w-full px-3 py-1.5 text-xs bg-[#080C17] border border-[#253052] rounded-md text-[#EDF2FA]"
              />
              <p className="text-[11px] text-[#94A3C0] pt-1">
                Android Keystore ECDSA P-256 Fingerprint
              </p>
              <p className="text-[10.5px] font-mono text-[#B56BFF] break-all bg-[#080C17] p-2 rounded border border-[#1E2844]">
                8F:3C:9A:11:E4:20:7B:D2:55:09:C1:44:9E:A0:3F:18
              </p>
              <p className="text-[10.5px] font-mono text-[#94A3C0] break-all">
                Detected Global IPv6: 2600:1700:4a90:1c20::42b
              </p>
              <button
                type="button"
                onClick={() => setActiveScreenId('device_list')}
                className="w-full py-2 text-xs font-semibold text-white bg-[#9D4EDD] rounded-md cursor-pointer"
              >
                Publish Verified Device to Firebase
              </button>
            </div>
          </div>
        );

      case 'connection':
        return (
          <div className="p-3.5 space-y-3">
            <h3 className="text-sm font-bold text-[#EDF2FA]">Direct IPv6 Connection</h3>
            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-2.5">
              <p className="text-sm font-semibold text-[#EDF2FA]">{selectedPeer.name}</p>
              <p className="text-[10.5px] font-mono text-[#94A3C0] break-all">
                [{selectedPeer.ipv6}]:{selectedPeer.port}
              </p>

              <div className="flex gap-1 pt-1">
                {(
                  [
                    {id: 'direct', label: 'Direct OK'},
                    {id: 'firewall', label: 'ISP Block'},
                    {id: 'webrtc', label: 'WebRTC v6'},
                  ] as const
                ).map((m) => (
                  <button
                    key={m.id}
                    type="button"
                    onClick={() => setConnMode(m.id)}
                    className={`flex-1 py-1 text-[10px] rounded border cursor-pointer ${
                      connMode === m.id
                        ? 'bg-[#9D4EDD]/25 border-[#B56BFF] text-white'
                        : 'bg-[#080C17] border-[#253052] text-[#94A3C0]'
                    }`}
                  >
                    {m.label}
                  </button>
                ))}
              </div>

              <div className="pt-1">
                <p
                  className={`text-xs font-semibold ${
                    connMode === 'firewall' ? 'text-[#EF4444]' : 'text-[#22C55E]'
                  }`}
                >
                  {connMode === 'direct' && 'Connected (Direct IPv6 AES-256-GCM)'}
                  {connMode === 'firewall' && 'Direct IPv6 Blocked: ISP_FIREWALL_OR_TIMEOUT'}
                  {connMode === 'webrtc' && 'Connected (WebRTC IPv6 ICE — No Relay)'}
                </p>
                <p className="text-[11px] text-[#94A3C0] mt-1 leading-relaxed">
                  {connMode === 'direct' &&
                    'Mutual HMAC-SHA256 peer auth verified. RTT: 21 ms. Zero relay servers used.'}
                  {connMode === 'firewall' &&
                    'Inbound TCP 48620 timed out after 8000 ms. Carrier stateful firewall detected. RonRemote will not silently fall back to a relay.'}
                  {connMode === 'webrtc' &&
                    'Direct IPv6 UDP hole punching succeeded using srflx IPv6 ICE candidates via Firebase.'}
                </p>
              </div>

              <button
                type="button"
                onClick={() => setConnMode('webrtc')}
                className="w-full py-1.5 text-[11px] text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded-md cursor-pointer"
              >
                Attempt Direct WebRTC IPv6 ICE (No Relay)
              </button>

              <button
                type="button"
                disabled={connMode === 'firewall'}
                onClick={() => setActiveScreenId('remote_viewer')}
                className="w-full py-2 text-xs font-semibold text-white bg-[#9D4EDD] disabled:bg-[#3C1E5C] disabled:text-[#8595B5] rounded-md cursor-pointer"
              >
                Open Remote Screen Viewer
              </button>

              <button
                type="button"
                onClick={() => setActiveScreenId('device_list')}
                className="w-full py-1.5 text-xs text-[#C6D2E8] bg-[#101627] border border-[#253052] rounded-md cursor-pointer"
              >
                Cancel / Disconnect
              </button>
            </div>
          </div>
        );

      case 'remote_viewer':
      case 'touch_controls':
        return (
          <div className="flex flex-col h-full bg-[#060912]">
            {/* Top Telemetry Strip */}
            <div className="flex items-center justify-between gap-2 px-2.5 py-2 bg-[#080C17]/95 border-b border-[#1E2844]">
              <span className="text-[10px] font-mono text-[#EDF2FA] truncate tabular-nums">
                {currentPreset.res} · {currentPreset.fps}fps · 21ms · 0 drop
              </span>
              <div className="flex items-center gap-1 shrink-0">
                <button
                  type="button"
                  onClick={() => setLandscape((v) => !v)}
                  title="Toggle remote orientation"
                  className="p-1 text-[#C6D2E8] bg-[#172038] rounded cursor-pointer"
                >
                  <RotateCw className="w-3 h-3" />
                </button>
                <button
                  type="button"
                  onClick={() => setShowTouchOverlay((v) => !v)}
                  className="px-2 py-1 text-[10px] text-[#EDF2FA] bg-[#172038] rounded cursor-pointer"
                >
                  Controls
                </button>
                <button
                  type="button"
                  onClick={() => setActiveScreenId('session_history')}
                  className="px-2 py-1 text-[10px] font-semibold text-white bg-[#9D4EDD] rounded cursor-pointer"
                >
                  End
                </button>
              </div>
            </div>

            {/* Interactive Remote Android Surface */}
            <div
              onClick={handleRemoteSurfaceClick}
              className="relative flex-1 m-2 rounded-lg border border-[#2A375D] bg-gradient-to-b from-[#0E1529] to-[#0A0F1F] overflow-hidden cursor-crosshair select-none flex flex-col justify-between p-3"
            >
              <div className="flex items-center justify-between text-[10px] font-mono text-[#94A3C0]">
                <span>{selectedPeer.name}</span>
                <span>{landscape ? 'Landscape 90°' : 'Portrait 0°'}</span>
              </div>

              {/* Simulated Remote Android App Grid */}
              <div className="grid grid-cols-3 gap-2 my-auto py-3">
                {['Settings', 'Files', 'Terminal', 'Browser', 'Notes', 'Camera'].map(
                  (appLabel) => (
                    <div
                      key={appLabel}
                      className="p-2 rounded bg-[#141D36] border border-[#243259] text-center"
                    >
                      <div className="w-6 h-6 mx-auto rounded bg-[#9D4EDD]/25 border border-[#9D4EDD]/50 mb-1" />
                      <span className="text-[10px] text-[#D6E0F5]">{appLabel}</span>
                    </div>
                  )
                )}
              </div>

              <div className="text-[10px] font-mono text-[#B56BFF] bg-[#080C17]/85 px-2 py-1 rounded border border-[#232E4D] truncate">
                {lastGestureLog}
              </div>

              {touchRipple && (
                <span
                  key={touchRipple.key}
                  style={{left: `${touchRipple.x}%`, top: `${touchRipple.y}%`}}
                  className="pointer-events-none absolute -translate-x-1/2 -translate-y-1/2 w-7 h-7 rounded-full border-2 border-[#B56BFF] bg-[#9D4EDD]/30"
                />
              )}
            </div>

            {/* Screen 8: Touch Controls Overlay */}
            {(showTouchOverlay || activeScreenId === 'touch_controls') && (
              <div className="p-2.5 bg-[#101627] border-t border-[#232E4D] space-y-2">
                <div className="grid grid-cols-4 gap-1">
                  <button
                    type="button"
                    onClick={() => setLastGestureLog('GLOBAL_ACTION_BACK dispatched')}
                    className="py-1.5 text-[10px] text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded cursor-pointer"
                  >
                    Back
                  </button>
                  <button
                    type="button"
                    onClick={() => setLastGestureLog('GLOBAL_ACTION_HOME dispatched')}
                    className="py-1.5 text-[10px] text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded cursor-pointer"
                  >
                    Home
                  </button>
                  <button
                    type="button"
                    onClick={() => setLastGestureLog('GLOBAL_ACTION_RECENTS dispatched')}
                    className="py-1.5 text-[10px] text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded cursor-pointer"
                  >
                    Recents
                  </button>
                  <button
                    type="button"
                    onClick={() => setDragMode((v) => !v)}
                    className={`py-1.5 text-[10px] rounded border cursor-pointer ${
                      dragMode
                        ? 'bg-[#9D4EDD] border-[#B56BFF] text-white font-semibold'
                        : 'bg-[#172038] border-[#253052] text-[#EDF2FA]'
                    }`}
                  >
                    {dragMode ? 'Drag: On' : 'Drag: Off'}
                  </button>
                </div>

                <div className="flex gap-1.5">
                  <input
                    type="text"
                    value={remoteTextInput}
                    onChange={(e) => setRemoteTextInput(e.target.value)}
                    placeholder="Remote keyboard text..."
                    className="flex-1 px-2.5 py-1 text-[11px] bg-[#080C17] border border-[#253052] rounded text-[#EDF2FA]"
                  />
                  <button
                    type="button"
                    onClick={() => {
                      if (!remoteTextInput.trim()) return;
                      setLastGestureLog(`ACTION_SET_TEXT: "${remoteTextInput}"`);
                      setRemoteTextInput('');
                    }}
                    className="px-3 py-1 text-[11px] font-semibold text-white bg-[#9D4EDD] rounded cursor-pointer"
                  >
                    Send
                  </button>
                </div>

                <div className="grid grid-cols-4 gap-1">
                  <button
                    type="button"
                    onClick={() => setLastGestureLog('SCROLL_UP (0.5,0.35 -> 0.5,0.75)')}
                    className="py-1 text-[10px] text-[#C6D2E8] bg-[#172038] rounded cursor-pointer"
                  >
                    Scroll Up
                  </button>
                  <button
                    type="button"
                    onClick={() => setLastGestureLog('SCROLL_DOWN (0.5,0.75 -> 0.5,0.35)')}
                    className="py-1 text-[10px] text-[#C6D2E8] bg-[#172038] rounded cursor-pointer"
                  >
                    Scroll Dn
                  </button>
                  <button
                    type="button"
                    onClick={() => setActiveScreenId('file_manager')}
                    className="py-1 text-[10px] text-[#C6D2E8] bg-[#172038] rounded cursor-pointer"
                  >
                    Files
                  </button>
                  <button
                    type="button"
                    onClick={() => setActiveScreenId('audio_controls')}
                    className="py-1 text-[10px] text-[#C6D2E8] bg-[#172038] rounded cursor-pointer"
                  >
                    Audio
                  </button>
                </div>
              </div>
            )}
          </div>
        );

      case 'file_manager':
        return (
          <div className="p-3.5 space-y-2.5">
            <h3 className="text-sm font-bold text-[#EDF2FA]">File Manager (SAF)</h3>
            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                onClick={() => setSafGranted(true)}
                className="py-1.5 text-[11px] text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded-md cursor-pointer"
              >
                Approve Folder
              </button>
              <button
                type="button"
                onClick={handleEnqueueSimUpload}
                className="py-1.5 text-[11px] font-semibold text-white bg-[#9D4EDD] rounded-md inline-flex items-center justify-center gap-1 cursor-pointer"
              >
                <Upload className="w-3 h-3" />
                Upload File
              </button>
            </div>

            <p className="text-[10px] font-mono text-[#94A3C0] truncate">
              {safGranted
                ? 'SAF Root: /tree/primary:Documents/RonRemote'
                : 'No SAF folder granted yet'}
            </p>

            <div className="space-y-2">
              <p className="text-[11px] font-semibold text-[#B56BFF]">Active Transfers</p>
              {transfers.map((t) => (
                <div
                  key={t.id}
                  className="bg-[#101627] border border-[#253052] rounded-lg p-2.5 space-y-1.5"
                >
                  <div className="flex items-center justify-between gap-2 text-[11px]">
                    <span className="font-medium text-[#EDF2FA] truncate">
                      {t.direction} · {t.name}
                    </span>
                    <span className="font-mono text-[#B56BFF] shrink-0 tabular-nums">
                      {t.state} {t.progress}%
                    </span>
                  </div>
                  <div className="w-full h-1.5 bg-[#080C17] rounded overflow-hidden">
                    <div
                      className="h-full bg-[#9D4EDD] transition-all"
                      style={{width: `${t.progress}%`}}
                    />
                  </div>
                  <div className="flex items-center justify-between text-[10px] font-mono text-[#8595B5]">
                    <span className="tabular-nums">
                      {t.sizeMb} MB · {t.speedMbps > 0 ? `${t.speedMbps} MB/s` : 'Idle'}
                    </span>
                    {t.state !== 'COMPLETED' && t.state !== 'CANCELLED' && (
                      <div className="flex gap-1">
                        <button
                          type="button"
                          onClick={() =>
                            setTransfers((prev) =>
                              prev.map((x) =>
                                x.id === t.id
                                  ? {
                                      ...x,
                                      state: x.state === 'PAUSED' ? 'RUNNING' : 'PAUSED',
                                    }
                                  : x
                              )
                            )
                          }
                          className="p-1 bg-[#172038] text-[#EDF2FA] rounded cursor-pointer"
                          title={t.state === 'PAUSED' ? 'Resume' : 'Pause'}
                        >
                          {t.state === 'PAUSED' ? (
                            <Play className="w-3 h-3" />
                          ) : (
                            <Pause className="w-3 h-3" />
                          )}
                        </button>
                        <button
                          type="button"
                          onClick={() =>
                            setTransfers((prev) =>
                              prev.map((x) =>
                                x.id === t.id ? {...x, state: 'CANCELLED', speedMbps: 0} : x
                              )
                            )
                          }
                          className="p-1 bg-[#172038] text-[#EF4444] rounded cursor-pointer"
                          title="Cancel"
                        >
                          <X className="w-3 h-3" />
                        </button>
                      </div>
                    )}
                  </div>
                </div>
              ))}
            </div>
          </div>
        );

      case 'audio_controls':
        return (
          <div className="p-3.5 space-y-3">
            <h3 className="text-sm font-bold text-[#EDF2FA]">Audio &amp; Clipboard</h3>
            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-2.5">
              <p className="text-[11px] font-semibold text-[#B56BFF]">
                Two-Way Voice (16 kHz PCM + AEC)
              </p>
              <button
                type="button"
                onClick={() => setAudioActive((v) => !v)}
                className="w-full py-2 text-xs font-semibold text-white bg-[#9D4EDD] rounded-md cursor-pointer"
              >
                {audioActive ? 'Stop Two-Way Audio' : 'Start Two-Way Audio'}
              </button>
              <button
                type="button"
                onClick={() => setMicMuted((v) => !v)}
                className="w-full py-2 text-xs text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded-md inline-flex items-center justify-center gap-1.5 cursor-pointer"
              >
                {micMuted ? <MicOff className="w-3.5 h-3.5 text-[#EF4444]" /> : <Mic className="w-3.5 h-3.5 text-[#22C55E]" />}
                {micMuted ? 'Unmute Microphone' : 'Mute Microphone'}
              </button>
              <div className="pt-1">
                <div className="flex items-center justify-between text-[11px] text-[#94A3C0]">
                  <span className="inline-flex items-center gap-1">
                    <Volume2 className="w-3.5 h-3.5" /> Remote Volume
                  </span>
                  <span className="font-mono tabular-nums">{remoteVolume}%</span>
                </div>
                <input
                  type="range"
                  min={0}
                  max={100}
                  value={remoteVolume}
                  onChange={(e) => setRemoteVolume(Number(e.target.value))}
                  className="w-full accent-[#9D4EDD] mt-1"
                />
              </div>
            </div>

            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-2">
              <p className="text-[11px] font-semibold text-[#B56BFF]">
                Clipboard Sharing (Explicit Consent)
              </p>
              <p className="text-[11px] text-[#94A3C0]">
                Peer receives an approval dialog before any remote text is written to clipboard.
              </p>
              <button
                type="button"
                onClick={() =>
                  setClipboardNotice('Consent clipboard offer sent over AES-256-GCM channel.')
                }
                className="w-full py-2 text-xs text-[#EDF2FA] bg-[#172038] border border-[#253052] rounded-md cursor-pointer"
              >
                Send Clipboard Text to Peer
              </button>
              {clipboardNotice && (
                <p className="text-[10.5px] text-[#22C55E]">{clipboardNotice}</p>
              )}
            </div>
          </div>
        );

      case 'quality_settings':
        return (
          <div className="p-3.5 space-y-3">
            <h3 className="text-sm font-bold text-[#EDF2FA]">Video Quality Settings</h3>
            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-2.5">
              <p className="text-[11px] font-semibold text-[#B56BFF]">H.264 Presets</p>
              <div className="space-y-1.5">
                {QUALITY_PRESETS.map((p) => (
                  <button
                    key={p.id}
                    type="button"
                    onClick={() => {
                      setQualityId(p.id);
                      setTargetBitrate(p.mbps);
                    }}
                    className={`w-full px-2.5 py-2 rounded text-left text-xs border flex items-center justify-between cursor-pointer ${
                      qualityId === p.id
                        ? 'bg-[#9D4EDD]/20 border-[#B56BFF] text-white font-semibold'
                        : 'bg-[#080C17] border-[#253052] text-[#C6D2E8]'
                    }`}
                  >
                    <span>
                      {p.label} — {p.res}
                    </span>
                    <span className="font-mono text-[11px] tabular-nums">
                      {p.fps} FPS · {p.mbps} Mbps
                    </span>
                  </button>
                ))}
              </div>

              <label className="flex items-center justify-between pt-2 text-xs text-[#EDF2FA] cursor-pointer">
                <span>Adaptive Bitrate (ABR)</span>
                <input
                  type="checkbox"
                  checked={adaptiveAbr}
                  onChange={(e) => setAdaptiveAbr(e.target.checked)}
                  className="accent-[#9D4EDD]"
                />
              </label>

              <div>
                <div className="flex justify-between text-[11px] font-mono text-[#94A3C0]">
                  <span>Target Bitrate</span>
                  <span className="tabular-nums">{targetBitrate.toFixed(1)} Mbps</span>
                </div>
                <input
                  type="range"
                  min={0.5}
                  max={12}
                  step={0.5}
                  value={targetBitrate}
                  onChange={(e) => setTargetBitrate(Number(e.target.value))}
                  className="w-full accent-[#9D4EDD] mt-1"
                />
              </div>

              <button
                type="button"
                onClick={() => setActiveScreenId('remote_viewer')}
                className="w-full py-2 text-xs font-semibold text-white bg-[#9D4EDD] rounded-md cursor-pointer"
              >
                Apply Video Quality Settings
              </button>
            </div>
          </div>
        );

      case 'security_settings':
        return (
          <div className="p-3.5 space-y-3">
            <h3 className="text-sm font-bold text-[#EDF2FA]">Security &amp; Keystore</h3>
            <div className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-2.5">
              <div className="flex items-center gap-1.5 text-[11px] font-semibold text-[#B56BFF]">
                <ShieldCheck className="w-3.5 h-3.5" />
                Android Keystore Hardware Identity
              </div>
              <p className="text-[10px] font-mono text-[#94A3C0] break-all bg-[#080C17] p-2 rounded border border-[#1E2844]">
                8F:3C:9A:11:E4:20:7B:D2:55:09:C1:44:9E:A0:3F:18
              </p>

              <label className="flex items-center justify-between text-xs text-[#EDF2FA] pt-1 cursor-pointer">
                <span>Require Approval Per Session</span>
                <input
                  type="checkbox"
                  checked={requireConsent}
                  onChange={(e) => setRequireConsent(e.target.checked)}
                  className="accent-[#9D4EDD]"
                />
              </label>

              <div>
                <div className="flex justify-between text-[11px] font-mono text-[#94A3C0]">
                  <span>Session Token TTL</span>
                  <span className="tabular-nums">{sessionTtl} min</span>
                </div>
                <input
                  type="range"
                  min={5}
                  max={240}
                  step={5}
                  value={sessionTtl}
                  onChange={(e) => setSessionTtl(Number(e.target.value))}
                  className="w-full accent-[#9D4EDD] mt-1"
                />
              </div>

              <button
                type="button"
                onClick={() => setActiveScreenId('dashboard')}
                className="w-full py-2 text-xs font-semibold text-white bg-[#9D4EDD] rounded-md cursor-pointer"
              >
                Save Security Policy
              </button>
            </div>
          </div>
        );

      case 'session_history':
        return (
          <div className="p-3.5 space-y-2.5">
            <h3 className="text-sm font-bold text-[#EDF2FA]">Session History (Room SQLite)</h3>
            {[
              {
                peer: 'Pixel 8 Pro (Host)',
                role: 'CONTROLLER',
                metrics: '18m 14s · 21 ms · 30 fps · 412.4 MB',
                reason: 'IPv6: 2405:201:300a:8812::9f1 · User disconnected',
              },
              {
                peer: 'Galaxy S23 Field Unit',
                role: 'HOST',
                metrics: '06m 42s · 34 ms · 30 fps · 128.9 MB',
                reason: 'IPv6: 2607:fb90:8a11:200::14e · Token expired (60m)',
              },
            ].map((row) => (
              <div
                key={row.peer}
                className="bg-[#101627] border border-[#253052] rounded-lg p-3 space-y-1"
              >
                <div className="flex items-center justify-between text-xs">
                  <span className="font-semibold text-[#EDF2FA]">{row.peer}</span>
                  <span className="font-mono text-[10px] text-[#B56BFF]">{row.role}</span>
                </div>
                <p className="text-[10.5px] font-mono text-[#94A3C0] tabular-nums">
                  {row.metrics}
                </p>
                <p className="text-[10px] text-[#637394]">{row.reason}</p>
              </div>
            ))}
          </div>
        );

      default:
        return null;
    }
  };

  return (
    <div className="space-y-6">
      {/* Screen Selector Bar */}
      <div className="flex flex-col gap-3 border-b border-[#1E2844] pb-5">
        <div className="flex flex-col md:flex-row md:items-end justify-between gap-3">
          <div>
            <h2 className="text-2xl font-semibold text-[#EDF2FA] tracking-tight">
              Interactive 13-Screen Native Android Preview
            </h2>
            <p className="text-sm text-[#94A3C0] mt-1">
              Operate all 13 RonRemote XML screens directly on the Android handset and inspect the matching Java Activity and XML layout source side by side.
            </p>
          </div>
          <p className="text-xs font-mono text-[#8595B5] shrink-0">
            minSdk 23 · targetSdk 35 · Java + XML + AppCompat
          </p>
        </div>

        <div className="flex flex-wrap gap-1.5">
          {ANDROID_SCREENS.map((screen) => (
            <button
              key={screen.id}
              type="button"
              onClick={() => setActiveScreenId(screen.id)}
              className={`px-3 py-1.5 text-xs rounded-md border transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                activeScreenId === screen.id
                  ? 'bg-[#9D4EDD] border-[#B56BFF] text-white font-medium'
                  : 'bg-[#101627] border-[#232E4D] text-[#A5B4CF] hover:text-white hover:bg-[#172038]'
              }`}
            >
              {screen.shortLabel}
            </button>
          ))}
        </div>
      </div>

      {/* Main Split: Android Device Frame (Left) + Actual Java/XML Source (Right) */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
        {/* Android Handset Frame */}
        <div className="lg:col-span-5 xl:col-span-4 flex flex-col items-center">
          <div className="w-full max-w-[356px] rounded-[28px] border-2 border-[#2A375D] bg-[#050811] p-2.5 shadow-2xl">
            {/* Android Status Bar */}
            <div className="flex items-center justify-between px-4 py-1.5 text-[10.5px] font-mono text-[#94A3C0]">
              <span>12:40</span>
              <span className="inline-flex items-center gap-1.5">
                <Smartphone className="w-3 h-3 text-[#B56BFF]" />
                IPv6 · 5G
              </span>
            </div>

            {/* Screen Viewport */}
            <div className="h-[560px] rounded-[18px] bg-[#080C17] border border-[#1B243E] overflow-y-auto flex flex-col">
              {activeScreenId !== 'login' &&
                activeScreenId !== 'register' &&
                activeScreenId !== 'dashboard' &&
                activeScreenId !== 'remote_viewer' &&
                activeScreenId !== 'touch_controls' && (
                  <div className="px-3 pt-2.5">
                    <button
                      type="button"
                      onClick={() => setActiveScreenId('dashboard')}
                      className="inline-flex items-center gap-1 text-[11px] text-[#94A3C0] hover:text-white cursor-pointer"
                    >
                      <ArrowLeft className="w-3 h-3" />
                      Dashboard
                    </button>
                  </div>
                )}
              <div className="flex-1">{renderAndroidScreenContent()}</div>
            </div>

            {/* Android Gesture Pill */}
            <div className="flex justify-center pt-2 pb-1">
              <div className="w-24 h-1 rounded-full bg-[#2A375D]" />
            </div>
          </div>

          <p className="text-xs text-[#8595B5] mt-3 text-center max-w-[356px]">
            {currentScreen.apiNote}
          </p>
        </div>

        {/* Matching Real Java / XML Source Panel */}
        <div className="lg:col-span-7 xl:col-span-8 space-y-4 min-w-0">
          <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 p-4 border border-[#232E4D] bg-[#101627] rounded-lg">
            <div>
              <h3 className="text-base font-semibold text-[#EDF2FA]">
                Screen {currentScreen.index}: {currentScreen.title}
              </h3>
              <p className="text-xs text-[#94A3C0] mt-1 leading-relaxed">
                {currentScreen.summary}
              </p>
            </div>

            <div className="flex items-center gap-1 p-1 bg-[#080C17] border border-[#232E4D] rounded-md shrink-0">
              <button
                type="button"
                onClick={() => setCodeTab('java')}
                className={`px-3 py-1.5 text-xs font-medium rounded transition-colors whitespace-nowrap cursor-pointer ${
                  codeTab === 'java'
                    ? 'bg-[#9D4EDD] text-white'
                    : 'text-[#94A3C0] hover:text-white'
                }`}
              >
                Java Activity
              </button>
              <button
                type="button"
                onClick={() => setCodeTab('xml')}
                className={`px-3 py-1.5 text-xs font-medium rounded transition-colors whitespace-nowrap cursor-pointer ${
                  codeTab === 'xml'
                    ? 'bg-[#9D4EDD] text-white'
                    : 'text-[#94A3C0] hover:text-white'
                }`}
              >
                XML Layout
              </button>
            </div>
          </div>

          {codeTab === 'java' && javaFile && (
            <CodeViewer
              filename={javaFile.name}
              path={`RonRemote/${javaFile.path}`}
              content={javaFile.content}
              maxHeightClass="max-h-[540px]"
            />
          )}

          {codeTab === 'xml' && xmlFile && (
            <CodeViewer
              filename={xmlFile.name}
              path={`RonRemote/${xmlFile.path}`}
              content={xmlFile.content}
              maxHeightClass="max-h-[540px]"
            />
          )}
        </div>
      </div>
    </div>
  );
}
