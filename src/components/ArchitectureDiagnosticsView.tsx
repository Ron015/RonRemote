import {ArrowUpRight} from 'lucide-react';
import {useState} from 'react';
import {ANDROID_PROJECT_FILES} from '../data/androidProjectFiles';

interface ArchitectureDiagnosticsViewProps {
  onOpenFileInExplorer: (path: string) => void;
}

type DiagnosticScenarioId =
  | 'direct_gua'
  | 'link_local_only'
  | 'isp_firewall'
  | 'webrtc_holepunch'
  | 'peer_auth_fail';

interface DiagnosticScenario {
  id: DiagnosticScenarioId;
  label: string;
  code: string;
  statusText: string;
  statusColor: string;
  localIpv6: string;
  remoteIpv6: string;
  iceCandidates: string[];
  relayUsed: boolean;
  summary: string;
  remediation: string;
  javaRef: string;
}

const DIAGNOSTIC_SCENARIOS: DiagnosticScenario[] = [
  {
    id: 'direct_gua',
    label: 'Global IPv6 Direct',
    code: 'DIRECT_CONNECTED',
    statusText: 'Nominal — Direct AES-256-GCM Tunnel',
    statusColor: 'text-[#22C55E]',
    localIpv6: '2600:1700:4a90:1c20::42b (Wi-Fi GUA)',
    remoteIpv6: '2405:201:300a:8812::9f1:48620 (5G GUA)',
    iceCandidates: [
      'candidate:1 1 tcp 2122260223 2600:1700:4a90:1c20::42b 48620 typ host',
      'candidate:2 1 udp 2122194687 2405:201:300a:8812::9f1 53114 typ host',
    ],
    relayUsed: false,
    summary:
      'Both Android peers hold routable Global Unicast IPv6 (2000::/3). Mutual HMAC-SHA256 handshake succeeded and AES-256-GCM session key was derived.',
    remediation: 'No action required. Keepalive RTT probes drive H.264 adaptive bitrate automatically.',
    javaRef: 'app/src/main/java/com/ronremote/ipv6_network/Ipv6DirectTransport.java',
  },
  {
    id: 'link_local_only',
    label: 'Link-Local Only (fe80::)',
    code: 'LINK_LOCAL_ONLY',
    statusText: 'Blocked — No Global IPv6 Prefix',
    statusColor: 'text-[#F59E0B]',
    localIpv6: 'fe80::a8bb:ccff:fe11:2233 (Non-routable)',
    remoteIpv6: '2405:201:300a:8812::9f1:48620',
    iceCandidates: ['(All fe80:: candidates filtered by WebRtcIpv6Manager.isIpv6IceCandidate)'],
    relayUsed: false,
    summary:
      'Ipv6AddressDetector found only link-local fe80:: addresses. Direct WAN IPv6 connection cannot traverse routers, and RonRemote intentionally refuses silent relay fallback.',
    remediation:
      'Enable DHCPv6/SLAAC on the Wi-Fi router or switch the Controller handset to an IPv6-capable cellular APN (IPv4/IPv6).',
    javaRef: 'app/src/main/java/com/ronremote/ipv6_network/Ipv6AddressDetector.java',
  },
  {
    id: 'isp_firewall',
    label: 'ISP Stateful Firewall Drop',
    code: 'ISP_FIREWALL_OR_TIMEOUT',
    statusText: 'Timeout — Inbound TCP 48620 Dropped',
    statusColor: 'text-[#EF4444]',
    localIpv6: '2600:1700:4a90:1c20::42b',
    remoteIpv6: '2a02:c7c:6012:1100::7c:48620',
    iceCandidates: [
      'TCP connect timed out after 8000 ms (CONNECT_TIMEOUT_MS)',
      'Relay candidates strictly blocked by database.rules.json & WebRtcIpv6Manager',
    ],
    relayUsed: false,
    summary:
      'Target device has a valid Global Unicast IPv6 address, but its carrier/CPE stateful IPv6 firewall silently drops unsolicited inbound TCP SYN packets on port 48620.',
    remediation:
      'Trigger Direct WebRTC IPv6 UDP hole punching via ConnectionActivity, or permit inbound TCP 48620 for the Host device in router IPv6 firewall settings.',
    javaRef: 'app/src/main/java/com/ronremote/ipv6_network/Ipv6DirectTransport.java',
  },
  {
    id: 'webrtc_holepunch',
    label: 'WebRTC IPv6 ICE P2P',
    code: 'ICE_CONNECTED',
    statusText: 'Nominal — Direct IPv6 UDP Hole Punch',
    statusColor: 'text-[#22C55E]',
    localIpv6: '2600:1700:4a90:1c20::42b',
    remoteIpv6: '2a02:c7c:6012:1100::7c',
    iceCandidates: [
      'candidate:4 1 udp 1686052607 2600:1700:4a90:1c20::42b 51822 typ srflx',
      'candidate:7 1 udp 1686052607 2a02:c7c:6012:1100::7c 49210 typ srflx',
      'DROPPED: candidate:* typ relay (prohibited)',
    ],
    relayUsed: false,
    summary:
      'Simultaneous outbound IPv6 UDP packets opened stateful firewall pinholes on both peers using Firebase SDP + IPv6 ICE candidate exchange. Zero TURN servers configured.',
    remediation: 'Direct WebRTC DataChannel active with DTLS-SRTP encryption.',
    javaRef: 'app/src/main/java/com/ronremote/ipv6_network/WebRtcIpv6Manager.java',
  },
  {
    id: 'peer_auth_fail',
    label: 'Peer Auth Mismatch',
    code: 'PEER_AUTH_FAILED',
    statusText: 'Rejected — Cryptographic MAC Failure',
    statusColor: 'text-[#EF4444]',
    localIpv6: '2600:1700:4a90:1c20::42b',
    remoteIpv6: '2405:201:300a:8812::9f1:48620',
    iceCandidates: ['Socket closed immediately during performControllerHandshake()'],
    relayUsed: false,
    summary:
      'Remote endpoint failed constant-time HMAC-SHA256 verification against the Firebase-authenticated sessionToken and expected deviceId.',
    remediation:
      'Abort connection, verify the Host device Keystore ECDSA SHA-256 fingerprint in Security Settings, and issue a fresh session token.',
    javaRef: 'app/src/main/java/com/ronremote/security/KeystoreManager.java',
  },
];

const ARCHITECTURE_PACKAGES = [
  {pkg: 'authentication', desc: 'Unique username + password auth via Firebase Auth & atomic /usernames reservation', entry: 'app/src/main/java/com/ronremote/authentication/AuthRepository.java'},
  {pkg: 'device_management', desc: 'Room SQLite Entities, DAOs, RonRemoteDatabase, and DeviceRepository ownership sync', entry: 'app/src/main/java/com/ronremote/device_management/DeviceRepository.java'},
  {pkg: 'device_discovery', desc: 'Firebase owner-device observer with Global Unicast IPv6 reachability classification', entry: 'app/src/main/java/com/ronremote/device_discovery/DeviceDiscoveryManager.java'},
  {pkg: 'ipv6_network', desc: 'Global IPv6 detection, NetworkCallback rotation tracking, encrypted TCP & zero-relay WebRTC ICE', entry: 'app/src/main/java/com/ronremote/ipv6_network/Ipv6DirectTransport.java'},
  {pkg: 'firebase', desc: 'Device discovery, IPv6 exchange, consent session requests, and WebRTC SDP/ICE signaling', entry: 'app/src/main/java/com/ronremote/firebase/FirebaseSignalingRepository.java'},
  {pkg: 'screen_capture', desc: 'API 23–35 ForegroundService, MediaProjection, VirtualDisplay, rotation rebuild, Disconnect notification', entry: 'app/src/main/java/com/ronremote/screen_capture/ScreenCaptureService.java'},
  {pkg: 'video_encoder', desc: 'Hardware MediaCodec H.264 encoder, 4 presets (Low/Balanced/High/Ultra), dynamic bitrate ABR', entry: 'app/src/main/java/com/ronremote/video_encoder/H264VideoEncoder.java'},
  {pkg: 'video_decoder', desc: 'Hardware MediaCodec H.264 SurfaceView decoder with rendered FPS & dropped-frame stats', entry: 'app/src/main/java/com/ronremote/video_decoder/H264VideoDecoder.java'},
  {pkg: 'remote_input', desc: 'Typed gesture/nav/text/clipboard protocol + letterboxing & rotation CoordinateTransformer', entry: 'app/src/main/java/com/ronremote/remote_input/CoordinateTransformer.java'},
  {pkg: 'accessibility', desc: 'Session-guarded AccessibilityService with API 24+ GestureDescription & API 23 node fallback', entry: 'app/src/main/java/com/ronremote/accessibility/RonRemoteAccessibilityService.java'},
  {pkg: 'file_transfer', desc: 'Storage Access Framework browser, 48 KB encrypted chunks, multi-file queue, pause/resume/cancel', entry: 'app/src/main/java/com/ronremote/file_transfer/FileTransferManager.java'},
  {pkg: 'audio_communication', desc: 'Full-duplex 16 kHz PCM AudioRecord/AudioTrack with hardware AEC, mute, gain, consent clipboard', entry: 'app/src/main/java/com/ronremote/audio_communication/AudioCommunicationManager.java'},
  {pkg: 'security', desc: 'AndroidKeyStore AES-256-GCM + ECDSA P-256 identity, AEAD replay protection, API 23–35 CompatUtils', entry: 'app/src/main/java/com/ronremote/security/KeystoreManager.java'},
  {pkg: 'session_management', desc: 'End-to-end session coordinator enforcing token TTL expiration, consent, and Room audit history', entry: 'app/src/main/java/com/ronremote/session_management/SessionManager.java'},
  {pkg: 'user_interface', desc: 'All 13 native XML AppCompat Activities + CyberGridBackgroundView, RemoteSurfaceTouchView, BandwidthGraphView', entry: 'app/src/main/java/com/ronremote/user_interface/RemoteViewerActivity.java'},
];

const API_COMPAT_ROWS = [
  {api: 'API 23 (Android 6.0)', subsystem: 'AccessibilityService & Keystore', handling: 'KeyGenParameterSpec AES-256-GCM & ECDSA supported natively. Remote taps/scrolls use AccessibilityNodeInfo fallback because dispatchGesture arrived in API 24.'},
  {api: 'API 24+ (Android 7.0+)', subsystem: 'GestureDescription & NetworkCallback', handling: 'Full arbitrary-coordinate tap, double tap, long press, swipe, scroll, and drag via GestureDescription.Builder; registerDefaultNetworkCallback tracks IPv6 changes.'},
  {api: 'API 26+ (Android 8.0+)', subsystem: 'Foreground Services & Channels', handling: 'CompatUtils.startForegroundServiceCompat + high-importance NotificationChannel for visible active sessions.'},
  {api: 'API 29+ (Android 10+)', subsystem: 'Scoped Storage & FGS Types', handling: 'Storage Access Framework (ACTION_OPEN_DOCUMENT_TREE + persistable URI) used exclusively; MediaCodec.isHardwareAccelerated() probed.'},
  {api: 'API 33+ (Android 13+)', subsystem: 'Runtime Notification Permission', handling: 'DashboardActivity requests POST_NOTIFICATIONS before starting visible session notifications.'},
  {api: 'API 34–35 (Android 14–15)', subsystem: 'MediaProjection & Typed FGS', handling: 'Mandatory MediaProjection.Callback registered; single-use projection consent requested per session; foregroundServiceType="mediaProjection|microphone|dataSync".'},
];

export function ArchitectureDiagnosticsView({
  onOpenFileInExplorer,
}: ArchitectureDiagnosticsViewProps) {
  const [scenarioId, setScenarioId] = useState<DiagnosticScenarioId>('direct_gua');
  const scenario =
    DIAGNOSTIC_SCENARIOS.find((s) => s.id === scenarioId) ?? DIAGNOSTIC_SCENARIOS[0];

  return (
    <div className="space-y-8">
      {/* Interactive IPv6 & WebRTC Diagnostic Verifier */}
      <section className="space-y-4">
        <div className="flex flex-col md:flex-row md:items-end justify-between gap-4 border-b border-[#1E2844] pb-4">
          <div>
            <h2 className="text-2xl font-semibold text-[#EDF2FA] tracking-tight">
              IPv6 Direct Transport &amp; WebRTC Diagnostics
            </h2>
            <p className="text-sm text-[#94A3C0] mt-1">
              Test every connectivity and firewall diagnostic path implemented in{' '}
              <span className="font-mono text-[#C6D2E8]">Ipv6DirectTransport.java</span> and{' '}
              <span className="font-mono text-[#C6D2E8]">WebRtcIpv6Manager.java</span>. Silent relays are strictly prohibited.
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-1.5 p-1.5 bg-[#101627] border border-[#232E4D] rounded-lg">
          {DIAGNOSTIC_SCENARIOS.map((s) => (
            <button
              key={s.id}
              type="button"
              onClick={() => setScenarioId(s.id)}
              className={`px-3 py-2 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                scenarioId === s.id
                  ? 'bg-[#9D4EDD] text-white'
                  : 'text-[#94A3C0] hover:text-white hover:bg-[#172038]'
              }`}
            >
              {s.label}
            </button>
          ))}
        </div>

        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 border border-[#232E4D] bg-[#101627] rounded-lg p-5">
          <div className="lg:col-span-7 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-2 pb-3 border-b border-[#1D2742]">
              <div>
                <p className="text-xs font-mono text-[#8595B5]">Diagnostic Code</p>
                <p className="text-base font-mono font-semibold text-[#EDF2FA] mt-0.5">
                  {scenario.code}
                </p>
              </div>
              <div className="text-right">
                <p className="text-xs text-[#8595B5]">Tunnel State</p>
                <p className={`text-sm font-medium mt-0.5 ${scenario.statusColor}`}>
                  {scenario.statusText}
                </p>
              </div>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 text-xs">
              <div>
                <p className="text-[#8595B5]">Local Interface Snapshot</p>
                <p className="font-mono text-[#EDF2FA] mt-1 break-all">{scenario.localIpv6}</p>
              </div>
              <div>
                <p className="text-[#8595B5]">Remote Firebase Endpoint</p>
                <p className="font-mono text-[#EDF2FA] mt-1 break-all">{scenario.remoteIpv6}</p>
              </div>
            </div>

            <div className="space-y-2 pt-1">
              <p className="text-xs text-[#8595B5]">Diagnostic Analysis</p>
              <p className="text-sm text-[#D6E0F5] leading-relaxed">{scenario.summary}</p>
              <p className="text-xs text-[#A5B4CF] pt-1">
                <span className="text-[#B56BFF] font-medium">Remediation: </span>
                {scenario.remediation}
              </p>
            </div>
          </div>

          <div className="lg:col-span-5 flex flex-col justify-between gap-4 border-t lg:border-t-0 lg:border-l border-[#1D2742] pt-4 lg:pt-0 lg:pl-6">
            <div className="space-y-2">
              <div className="flex items-center justify-between text-xs">
                <span className="text-[#8595B5]">ICE / Socket Trace</span>
                <span className="font-mono text-[#22C55E]">
                  Relay Fallback: {scenario.relayUsed ? 'Enabled' : 'Disabled'}
                </span>
              </div>
              <div className="p-3 bg-[#080C17] border border-[#1E2844] rounded-md font-mono text-[11.5px] text-[#C6D2E8] space-y-1.5 overflow-x-auto">
                {scenario.iceCandidates.map((line, i) => (
                  <div key={i} className="whitespace-pre-wrap break-all">
                    {line}
                  </div>
                ))}
              </div>
            </div>

            <button
              type="button"
              onClick={() => onOpenFileInExplorer(scenario.javaRef)}
              className="inline-flex items-center justify-center gap-2 px-4 py-2 text-xs font-medium text-[#EDF2FA] bg-[#172038] hover:bg-[#1E2B4A] border border-[#2A375D] rounded-md transition-colors whitespace-nowrap cursor-pointer"
            >
              Inspect Java Implementation
              <ArrowUpRight className="w-3.5 h-3.5" />
            </button>
          </div>
        </div>
      </section>

      {/* 15 Modular Java Packages Matrix */}
      <section className="space-y-3">
        <div className="flex items-baseline justify-between gap-4">
          <h3 className="text-lg font-semibold text-[#EDF2FA]">
            15 Modular Java Packages (com.ronremote.*)
          </h3>
          <span className="text-xs text-[#8595B5] tabular-nums">
            Java 17 · Zero Kotlin · Zero Compose · Zero Material 3
          </span>
        </div>

        <div className="border border-[#232E4D] bg-[#101627] rounded-lg overflow-hidden">
          <div className="overflow-x-auto">
            <table className="w-full text-left border-collapse text-xs">
              <thead>
                <tr className="border-b border-[#232E4D] bg-[#0C1222] text-[#8595B5]">
                  <th className="py-2.5 px-4 font-medium">Package</th>
                  <th className="py-2.5 px-4 font-medium">Responsibilities</th>
                  <th className="py-2.5 px-4 font-medium text-right">Files</th>
                  <th className="py-2.5 px-4 font-medium text-right">Entry Class</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-[#1A233D]">
                {ARCHITECTURE_PACKAGES.map((row) => {
                  const fileCount = ANDROID_PROJECT_FILES.filter(
                    (f) => f.packageOrFolder === `com.ronremote.${row.pkg}`
                  ).length;
                  return (
                    <tr key={row.pkg} className="hover:bg-[#151E35] transition-colors">
                      <td className="py-2.5 px-4 font-mono text-[#B56BFF] whitespace-nowrap">
                        com.ronremote.{row.pkg}
                      </td>
                      <td className="py-2.5 px-4 text-[#C6D2E8]">{row.desc}</td>
                      <td className="py-2.5 px-4 font-mono text-[#8595B5] text-right tabular-nums">
                        {fileCount}
                      </td>
                      <td className="py-2.5 px-4 text-right whitespace-nowrap">
                        <button
                          type="button"
                          onClick={() => onOpenFileInExplorer(row.entry)}
                          className="text-[#EDF2FA] hover:text-[#B56BFF] underline underline-offset-4 cursor-pointer"
                        >
                          Open Java
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>
      </section>

      {/* Android 6.0 (API 23) to Android 15 (API 35) Compatibility Table */}
      <section className="space-y-3">
        <h3 className="text-lg font-semibold text-[#EDF2FA]">
          Android 6.0 (API 23) to Android 15 (API 35) Compatibility Matrix
        </h3>

        <div className="border border-[#232E4D] bg-[#101627] rounded-lg overflow-hidden">
          <div className="overflow-x-auto">
            <table className="w-full text-left border-collapse text-xs">
              <thead>
                <tr className="border-b border-[#232E4D] bg-[#0C1222] text-[#8595B5]">
                  <th className="py-2.5 px-4 font-medium whitespace-nowrap">Android Version</th>
                  <th className="py-2.5 px-4 font-medium whitespace-nowrap">Subsystem</th>
                  <th className="py-2.5 px-4 font-medium">Production Handling in RonRemote</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-[#1A233D]">
                {API_COMPAT_ROWS.map((r) => (
                  <tr key={r.api} className="hover:bg-[#151E35] transition-colors">
                    <td className="py-2.5 px-4 font-mono text-[#EDF2FA] whitespace-nowrap">
                      {r.api}
                    </td>
                    <td className="py-2.5 px-4 text-[#B56BFF] whitespace-nowrap">
                      {r.subsystem}
                    </td>
                    <td className="py-2.5 px-4 text-[#C6D2E8] leading-relaxed">{r.handling}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </section>
    </div>
  );
}
