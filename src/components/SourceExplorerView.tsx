import {Search} from 'lucide-react';
import {useMemo, useState} from 'react';
import {
  ANDROID_PROJECT_FILES,
  PROJECT_STATS,
  type ProjectFile,
} from '../data/androidProjectFiles';
import {CodeViewer} from './CodeViewer';

interface SourceExplorerViewProps {
  initialFilePath?: string;
}

const CATEGORIES: ('All' | ProjectFile['category'])[] = [
  'All',
  'Java Source',
  'Manifest & XML',
  'Gradle & Config',
  'CI / GitHub',
  'Firebase Rules',
  'Documentation',
];

export function SourceExplorerView({initialFilePath}: SourceExplorerViewProps) {
  const [selectedCategory, setSelectedCategory] = useState<
    'All' | ProjectFile['category']
  >('All');
  const [query, setQuery] = useState('');
  const [selectedPath, setSelectedPath] = useState<string>(
    initialFilePath ||
      'app/src/main/java/com/ronremote/ipv6_network/Ipv6DirectTransport.java'
  );

  const filteredFiles = useMemo(() => {
    const q = query.trim().toLowerCase();
    return ANDROID_PROJECT_FILES.filter((file) => {
      if (selectedCategory !== 'All' && file.category !== selectedCategory) {
        return false;
      }
      if (!q) return true;
      return (
        file.path.toLowerCase().includes(q) ||
        file.packageOrFolder.toLowerCase().includes(q) ||
        file.content.toLowerCase().includes(q)
      );
    });
  }, [selectedCategory, query]);

  const groupedFiles = useMemo(() => {
    const groups = new Map<string, ProjectFile[]>();
    for (const f of filteredFiles) {
      const existing = groups.get(f.packageOrFolder) || [];
      existing.push(f);
      groups.set(f.packageOrFolder, existing);
    }
    return Array.from(groups.entries()).sort((a, b) => a[0].localeCompare(b[0]));
  }, [filteredFiles]);

  const activeFile =
    ANDROID_PROJECT_FILES.find((f) => f.path === selectedPath) ||
    filteredFiles[0] ||
    ANDROID_PROJECT_FILES[0];

  return (
    <div className="space-y-5">
      <div className="flex flex-col lg:flex-row lg:items-end justify-between gap-4 border-b border-[#1E2844] pb-5">
        <div>
          <h2 className="text-2xl font-semibold text-[#EDF2FA] tracking-tight">
            Android Studio Project Source Explorer
          </h2>
          <p className="text-sm text-[#94A3C0] mt-1 tabular-nums">
            {PROJECT_STATS.totalFiles} files · {PROJECT_STATS.javaFiles} Java classes ·{' '}
            {PROJECT_STATS.xmlFiles} XML layouts &amp; manifests ·{' '}
            {PROJECT_STATS.totalLines.toLocaleString()} total lines
          </p>
        </div>

        <div className="flex items-center gap-1 p-1 bg-[#101627] border border-[#232E4D] rounded-lg overflow-x-auto">
          {CATEGORIES.map((cat) => (
            <button
              key={cat}
              type="button"
              onClick={() => setSelectedCategory(cat)}
              className={`px-3 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                selectedCategory === cat
                  ? 'bg-[#9D4EDD] text-white'
                  : 'text-[#94A3C0] hover:text-white hover:bg-[#172038]'
              }`}
            >
              {cat}
            </button>
          ))}
        </div>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
        {/* Left File Tree Sidebar */}
        <aside className="lg:col-span-4 xl:col-span-3 border border-[#232E4D] bg-[#101627] rounded-lg overflow-hidden flex flex-col max-h-[720px]">
          <div className="p-3 border-b border-[#232E4D]">
            <div className="relative">
              <Search className="w-4 h-4 text-[#637394] absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
              <input
                type="text"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Search Java classes, XML, symbols..."
                className="w-full pl-9 pr-3 py-2 text-xs bg-[#080C17] border border-[#253052] rounded-md text-[#EDF2FA] placeholder:text-[#637394] focus:outline-none focus:border-[#B56BFF]"
              />
            </div>
            <p className="text-[11px] text-[#7888A8] mt-2 tabular-nums">
              Showing {filteredFiles.length} of {ANDROID_PROJECT_FILES.length} project files
            </p>
          </div>

          <div className="overflow-y-auto flex-1 divide-y divide-[#1A233D]">
            {groupedFiles.length === 0 ? (
              <div className="p-5 text-xs text-[#8595B5]">
                No files match &ldquo;{query}&rdquo;. Clear search or change category filter.
              </div>
            ) : (
              groupedFiles.map(([groupName, files]) => (
                <div key={groupName} className="py-2">
                  <div className="px-3.5 py-1 text-[11px] font-mono text-[#B56BFF] truncate">
                    {groupName}
                  </div>
                  <div>
                    {files.map((file) => {
                      const isSelected = activeFile?.path === file.path;
                      return (
                        <button
                          key={file.path}
                          type="button"
                          onClick={() => setSelectedPath(file.path)}
                          className={`w-full text-left px-3.5 py-1.5 text-xs flex items-center justify-between gap-2 transition-colors cursor-pointer ${
                            isSelected
                              ? 'bg-[#9D4EDD]/20 text-white font-medium'
                              : 'text-[#C6D2E8] hover:bg-[#161F36]'
                          }`}
                        >
                          <span className="truncate font-mono">{file.name}</span>
                          <span className="text-[11px] text-[#6E7FA3] tabular-nums shrink-0">
                            {file.lines}L
                          </span>
                        </button>
                      );
                    })}
                  </div>
                </div>
              ))
            )}
          </div>
        </aside>

        {/* Right Code Viewer */}
        <div className="lg:col-span-8 xl:col-span-9 min-w-0">
          {activeFile && (
            <CodeViewer
              filename={activeFile.name}
              path={`RonRemote/${activeFile.path}`}
              content={activeFile.content}
              maxHeightClass="max-h-[670px]"
            />
          )}
        </div>
      </div>
    </div>
  );
}
