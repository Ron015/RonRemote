import {Download} from 'lucide-react';
import {useState} from 'react';
import {AndroidDeviceSimulator} from './components/AndroidDeviceSimulator';
import {ArchitectureDiagnosticsView} from './components/ArchitectureDiagnosticsView';
import {DocsAndRulesView} from './components/DocsAndRulesView';
import {SourceExplorerView} from './components/SourceExplorerView';
import {
  downloadAndroidProjectZip,
  PROJECT_STATS,
} from './data/androidProjectFiles';

type WorkspaceTab = 'preview' | 'explorer' | 'architecture' | 'docs';

const NAV_ITEMS: {id: WorkspaceTab; label: string}[] = [
  {id: 'preview', label: 'Android Preview'},
  {id: 'explorer', label: 'Source Explorer'},
  {id: 'architecture', label: 'IPv6 & Architecture'},
  {id: 'docs', label: 'Setup & Rules'},
];

export default function App() {
  const [activeTab, setActiveTab] = useState<WorkspaceTab>('preview');
  const [explorerFilePath, setExplorerFilePath] = useState<string | undefined>(
    undefined
  );
  const [downloading, setDownloading] = useState(false);

  const handleDownloadZip = async () => {
    setDownloading(true);
    try {
      await downloadAndroidProjectZip();
    } finally {
      setDownloading(false);
    }
  };

  const handleOpenFileInExplorer = (path: string) => {
    setExplorerFilePath(path);
    setActiveTab('explorer');
  };

  return (
    <div className="min-h-screen bg-[#080C17] text-[#EDF2FA] flex flex-col">
      {/* Strict 3-Zone Top Bar Contract */}
      <header className="sticky top-0 z-30 bg-[#080C17]/95 backdrop-blur border-b border-[#1E2844]">
        <div className="max-w-[1440px] mx-auto px-6 h-16 flex items-center justify-between gap-8">
          {/* Zone 1: Single-element brand wordmark */}
          <button
            type="button"
            onClick={() => setActiveTab('preview')}
            className="text-lg font-bold tracking-tight text-[#EDF2FA] whitespace-nowrap shrink-0 cursor-pointer"
          >
            RonRemote
          </button>

          {/* Zone 2: 4 clean single-line text nav links */}
          <nav className="hidden md:flex items-center gap-7 text-sm font-medium">
            {NAV_ITEMS.map((item) => (
              <button
                key={item.id}
                type="button"
                onClick={() => setActiveTab(item.id)}
                className={`py-1 transition-colors whitespace-nowrap shrink-0 cursor-pointer border-b-2 ${
                  activeTab === item.id
                    ? 'text-white border-[#9D4EDD]'
                    : 'text-[#94A3C0] border-transparent hover:text-white'
                }`}
              >
                {item.label}
              </button>
            ))}
          </nav>

          {/* Zone 3: 1 primary CTA action */}
          <div className="shrink-0">
            <button
              type="button"
              disabled={downloading}
              onClick={handleDownloadZip}
              className="inline-flex items-center gap-2 px-4 py-2 text-xs font-semibold text-white bg-[#9D4EDD] hover:bg-[#B56BFF] disabled:opacity-60 rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Download className="w-3.5 h-3.5" />
              {downloading ? 'Packaging...' : 'Download Project (.zip)'}
            </button>
          </div>
        </div>

        {/* Mobile Nav Strip */}
        <div className="md:hidden border-t border-[#1A233D] px-4 py-2 flex items-center gap-2 overflow-x-auto">
          {NAV_ITEMS.map((item) => (
            <button
              key={item.id}
              type="button"
              onClick={() => setActiveTab(item.id)}
              className={`px-3 py-1.5 text-xs font-medium rounded-md whitespace-nowrap shrink-0 cursor-pointer ${
                activeTab === item.id
                  ? 'bg-[#9D4EDD] text-white'
                  : 'text-[#94A3C0] bg-[#101627]'
              }`}
            >
              {item.label}
            </button>
          ))}
        </div>
      </header>

      {/* Main Content Container */}
      <main className="flex-1 max-w-[1440px] w-full mx-auto px-6 py-7">
        {/* Compact Project Summary Strip */}
        <div className="mb-7 pb-5 border-b border-[#1A233D] flex flex-col lg:flex-row lg:items-center justify-between gap-4">
          <div className="space-y-1">
            <h1 className="text-xl sm:text-2xl font-semibold text-[#EDF2FA] tracking-tight text-balance">
              Native Android Java Remote-Control Application
            </h1>
            <p className="text-xs sm:text-sm text-[#94A3C0]">
              Java ONLY · Native Android SDK &amp; XML · API 23–35 · Direct IPv6 &amp; WebRTC · MediaProjection H.264 · AccessibilityService · SAF File Transfer · Firebase Discovery
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-6 text-xs shrink-0 tabular-nums">
            <div>
              <p className="text-[#7888A8]">Java Classes</p>
              <p className="text-base font-mono font-semibold text-[#EDF2FA]">
                {PROJECT_STATS.javaFiles}
              </p>
            </div>
            <div>
              <p className="text-[#7888A8]">XML Layouts &amp; Res</p>
              <p className="text-base font-mono font-semibold text-[#EDF2FA]">
                {PROJECT_STATS.xmlFiles}
              </p>
            </div>
            <div>
              <p className="text-[#7888A8]">Java Packages</p>
              <p className="text-base font-mono font-semibold text-[#EDF2FA]">
                {PROJECT_STATS.javaPackages}
              </p>
            </div>
            <div>
              <p className="text-[#7888A8]">Source Lines</p>
              <p className="text-base font-mono font-semibold text-[#B56BFF]">
                {PROJECT_STATS.totalLines.toLocaleString()}
              </p>
            </div>
          </div>
        </div>

        {activeTab === 'preview' && <AndroidDeviceSimulator />}
        {activeTab === 'explorer' && (
          <SourceExplorerView
            key={explorerFilePath || 'default'}
            initialFilePath={explorerFilePath}
          />
        )}
        {activeTab === 'architecture' && (
          <ArchitectureDiagnosticsView
            onOpenFileInExplorer={handleOpenFileInExplorer}
          />
        )}
        {activeTab === 'docs' && <DocsAndRulesView />}
      </main>

      {/* Clean Quiet Footer */}
      <footer className="border-t border-[#1A233D] py-4 px-6 mt-8">
        <div className="max-w-[1440px] mx-auto flex flex-col sm:flex-row items-center justify-between gap-2 text-xs text-[#6E7FA3]">
          <span>RonRemote Android Studio Project · Package com.ronremote</span>
          <span>No Kotlin · No Jetpack Compose · No Material 3 · Zero Silent Relays</span>
        </div>
      </footer>
    </div>
  );
}
