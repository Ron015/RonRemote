import {useState} from 'react';
import {getProjectFile} from '../data/androidProjectFiles';
import {CodeViewer} from './CodeViewer';

type DocTab = 'workflow' | 'publish' | 'firebase' | 'rules' | 'build' | 'testing';

const DOC_TABS: {id: DocTab; label: string; path: string; description: string}[] = [
  {
    id: 'workflow',
    label: 'APK Release Workflow',
    path: '.github/workflows/android-apk-release.yml',
    description:
      'GitHub Actions workflow that assembles Debug and Release APKs with JDK 17 + Gradle 8.10.2, optionally signs with keystore secrets, generates SHA-256 checksums, and publishes GitHub Releases on v* tags or manual dispatch.',
  },
  {
    id: 'publish',
    label: 'Create GitHub Repo Script',
    path: 'scripts/push-to-github.sh',
    description:
      'One-command shell script to initialize git, create the GitHub repository via GitHub CLI (gh), push main, and tag v1.0.0 to trigger the first automated APK Release.',
  },
  {
    id: 'firebase',
    label: 'Firebase Setup',
    path: 'docs/FIREBASE_SETUP.md',
    description:
      'Step-by-step Firebase project, Auth, Realtime Database, and google-services.json provisioning guide.',
  },
  {
    id: 'rules',
    label: 'Database Security Rules',
    path: 'firebase/database.rules.json',
    description:
      'Production Firebase Realtime Database rules enforcing owner isolation, unique usernames, session expiry, and zero relay ICE candidates.',
  },
  {
    id: 'build',
    label: 'Build & Install (API 23–35)',
    path: 'docs/BUILD_AND_INSTALL.md',
    description:
      'Android Studio Gradle setup, ADB installation commands, and Android 6.0 through Android 15 platform limitation handling.',
  },
  {
    id: 'testing',
    label: 'Staged Testing Plan',
    path: 'docs/TESTING_GUIDE.md',
    description:
      'Six-stage physical dual-device verification protocol covering IPv6 diagnostics, H.264 ABR, AccessibilityService, SAF transfers, and Keystore security.',
  },
];

export function DocsAndRulesView() {
  const [activeTab, setActiveTab] = useState<DocTab>('workflow');
  const currentTab = DOC_TABS.find((t) => t.id === activeTab) ?? DOC_TABS[0];
  const file = getProjectFile(currentTab.path);

  return (
    <div className="space-y-6">
      <div className="flex flex-col md:flex-row md:items-end justify-between gap-4 border-b border-[#1E2844] pb-5">
        <div>
          <h2 className="text-2xl font-semibold text-[#EDF2FA] tracking-tight">
            Setup, Security Rules &amp; Verification Guides
          </h2>
          <p className="text-sm text-[#94A3C0] mt-1 max-w-2xl">
            Every guide and security ruleset below is packaged verbatim inside the downloadable Android Studio project.
          </p>
        </div>

        <div className="flex items-center gap-1 p-1 bg-[#101627] border border-[#232E4D] rounded-lg overflow-x-auto">
          {DOC_TABS.map((tab) => (
            <button
              key={tab.id}
              type="button"
              onClick={() => setActiveTab(tab.id)}
              className={`px-3.5 py-2 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                activeTab === tab.id
                  ? 'bg-[#9D4EDD] text-white'
                  : 'text-[#94A3C0] hover:text-white hover:bg-[#172038]'
              }`}
            >
              {tab.label}
            </button>
          ))}
        </div>
      </div>

      <p className="text-sm text-[#A5B4CF]">{currentTab.description}</p>

      {file ? (
        <CodeViewer
          filename={file.name}
          path={`RonRemote/${file.path}`}
          content={file.content}
          maxHeightClass="max-h-[700px]"
        />
      ) : (
        <div className="p-6 border border-[#232E4D] bg-[#101627] rounded-lg text-sm text-[#94A3C0]">
          Document not found in bundle.
        </div>
      )}
    </div>
  );
}
