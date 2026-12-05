import { useMemo, useState } from 'react';
import JSZip from 'jszip';
import {
  Check,
  Copy,
  Download,
  FileCode2,
  FolderGit2,
  Search,
} from 'lucide-react';

interface RepoFile {
  path: string;
  content: string;
  category: 'kotlin' | 'config' | 'resources';
  layer: string;
}

const rawModules = import.meta.glob(
  [
    '/build.gradle.kts',
    '/settings.gradle.kts',
    '/gradle.properties',
    '/.github/workflows/*.yml',
    '/app/build.gradle.kts',
    '/app/proguard-rules.pro',
    '/app/src/main/AndroidManifest.xml',
    '/app/src/main/java/**/*.kt',
    '/app/src/main/res/**/*.xml',
  ],
  { query: '?raw', import: 'default', eager: true }
) as Record<string, string>;

function classifyFile(cleanPath: string): {
  category: RepoFile['category'];
  layer: string;
} {
  if (cleanPath.endsWith('.kt')) {
    if (cleanPath.includes('/domain/')) return { category: 'kotlin', layer: 'Domain' };
    if (cleanPath.includes('/data/')) return { category: 'kotlin', layer: 'Data' };
    if (cleanPath.includes('/presentation/')) return { category: 'kotlin', layer: 'Presentation' };
    if (cleanPath.includes('/di/')) return { category: 'kotlin', layer: 'DI (Hilt)' };
    return { category: 'kotlin', layer: 'Service & Resilience' };
  }
  if (cleanPath.includes('/res/')) {
    return { category: 'resources', layer: 'Resources' };
  }
  return { category: 'config', layer: 'Build & CI' };
}

const REPO_FILES: RepoFile[] = Object.entries(rawModules)
  .map(([fullPath, content]) => {
    const path = fullPath.replace(/^\//, '');
    const { category, layer } = classifyFile(path);
    return { path, content, category, layer };
  })
  .sort((a, b) => a.path.localeCompare(b.path));

type FilterTab = 'all' | 'kotlin' | 'config' | 'resources';

export default function App() {
  const [filter, setFilter] = useState<FilterTab>('all');
  const [search, setSearch] = useState('');
  const [selectedPath, setSelectedPath] = useState<string>(
    () =>
      REPO_FILES.find((f) => f.path === '.github/workflows/build-apk.yml')?.path ??
      REPO_FILES[0]?.path ??
      ''
  );
  const [copied, setCopied] = useState(false);
  const [exporting, setExporting] = useState(false);

  const filteredFiles = useMemo(() => {
    const q = search.trim().toLowerCase();
    return REPO_FILES.filter((file) => {
      if (filter !== 'all' && file.category !== filter) return false;
      if (!q) return true;
      return (
        file.path.toLowerCase().includes(q) ||
        file.layer.toLowerCase().includes(q)
      );
    });
  }, [filter, search]);

  const activeFile = useMemo(
    () =>
      REPO_FILES.find((f) => f.path === selectedPath) ??
      filteredFiles[0] ??
      null,
    [selectedPath, filteredFiles]
  );

  const totalLines = useMemo(
    () =>
      REPO_FILES.reduce(
        (sum, f) => sum + f.content.split('\n').length,
        0
      ),
    []
  );

  async function handleCopy() {
    if (!activeFile) return;
    await navigator.clipboard.writeText(activeFile.content);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1800);
  }

  async function handleDownloadZip() {
    setExporting(true);
    try {
      const zip = new JSZip();
      for (const file of REPO_FILES) {
        zip.file(file.path, file.content);
      }
      const blob = await zip.generateAsync({ type: 'blob' });
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = 'SafePath-Android.zip';
      document.body.appendChild(anchor);
      anchor.click();
      anchor.remove();
      URL.revokeObjectURL(url);
    } finally {
      setExporting(false);
    }
  }

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900 flex flex-col">
      {/* Three-zone Top Navigation Bar */}
      <header className="bg-white border-b border-slate-200 px-4 lg:px-8 py-3.5">
        <div className="max-w-[1440px] mx-auto flex items-center justify-between gap-8">
          <a
            href="#top"
            className="text-lg font-bold tracking-tight text-slate-900 whitespace-nowrap shrink-0"
          >
            SafePath
          </a>

          <nav className="hidden md:flex items-center gap-6 text-sm font-medium text-slate-600">
            <a
              href="#workflow"
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0"
            >
              APK Workflow
            </a>
            <a
              href="#explorer"
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0"
            >
              Source Files
            </a>
            <button
              type="button"
              onClick={() => {
                setFilter('config');
                setSelectedPath('.github/workflows/build-apk.yml');
              }}
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              GitHub CI
            </button>
            <button
              type="button"
              onClick={() => {
                setFilter('kotlin');
                setSelectedPath(
                  'app/src/main/java/com/safepath/app/data/location/GeoFallbackEngine.kt'
                );
              }}
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              Geo-Fallback
            </button>
          </nav>

          <button
            type="button"
            onClick={handleDownloadZip}
            disabled={exporting || REPO_FILES.length === 0}
            className="inline-flex items-center gap-2 px-4 py-2 text-xs font-semibold text-white bg-teal-700 hover:bg-teal-800 disabled:opacity-50 rounded-lg transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <Download className="w-4 h-4" />
            <span>{exporting ? 'Packaging...' : 'Download SafePath.zip'}</span>
          </button>
        </div>
      </header>

      <main className="flex-1 max-w-[1440px] w-full mx-auto px-4 lg:px-8 py-6 space-y-6">
        {/* Deployment Readiness Summary */}
        <section
          id="workflow"
          className="bg-white border border-slate-200 rounded-xl p-5 lg:p-6"
        >
          <div className="flex flex-col lg:flex-row lg:items-center lg:justify-between gap-4">
            <div className="space-y-1.5 max-w-2xl">
              <h1 className="text-xl lg:text-2xl font-bold tracking-tight text-slate-900 text-balance">
                SafePath Android Project Ready for GitHub Push
              </h1>
              <div className="flex flex-wrap items-center gap-2 text-xs text-slate-500 tabular-nums">
                <span>{REPO_FILES.length} Android &amp; CI files</span>
                <span aria-hidden="true">·</span>
                <span>{totalLines.toLocaleString()} lines</span>
                <span aria-hidden="true">·</span>
                <span>Min SDK 24 / Target SDK 34</span>
                <span aria-hidden="true">·</span>
                <span>GitHub Actions APK Builder Included</span>
              </div>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-3 gap-4 text-xs text-slate-600 lg:max-w-2xl">
              <div className="border border-slate-200 rounded-lg p-3 bg-slate-50/60">
                <p className="font-semibold text-slate-900">1. Push from AI Studio</p>
                <p className="mt-1">
                  Use the GitHub push action here to send all Gradle, Kotlin, and workflow files to your repo.
                </p>
              </div>
              <div className="border border-slate-200 rounded-lg p-3 bg-slate-50/60">
                <p className="font-semibold text-slate-900">2. Actions Auto-Builds</p>
                <p className="mt-1">
                  <span className="font-mono">.github/workflows/build-apk.yml</span> compiles <span className="font-mono">app-debug.apk</span> on GitHub.
                </p>
              </div>
              <div className="border border-slate-200 rounded-lg p-3 bg-slate-50/60">
                <p className="font-semibold text-slate-900">3. Download APK</p>
                <p className="mt-1">
                  Open GitHub Actions on your phone and download <span className="font-mono">SafePath-debug-apk</span>.
                </p>
              </div>
            </div>
          </div>
        </section>

        {/* Source Tree & Code Inspector */}
        <section
          id="explorer"
          className="bg-white border border-slate-200 rounded-xl overflow-hidden grid grid-cols-1 lg:grid-cols-[300px_1fr] min-h-[560px]"
        >
          {/* Sidebar */}
          <aside className="border-b lg:border-b-0 lg:border-r border-slate-200 flex flex-col">
            <div className="p-3 border-b border-slate-200 space-y-2.5">
              <div className="relative">
                <Search className="w-4 h-4 text-slate-400 absolute left-3 top-1/2 -translate-y-1/2" />
                <input
                  type="text"
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  placeholder="Filter files..."
                  aria-label="Filter repository files"
                  className="w-full pl-9 pr-3 py-2 text-xs bg-slate-50 border border-slate-200 rounded-lg focus:outline-none focus:ring-2 focus:ring-teal-600/30 focus:border-teal-700"
                />
              </div>

              <div className="flex items-center gap-1 p-1 bg-slate-100 rounded-lg">
                {(
                  [
                    ['all', 'All'],
                    ['kotlin', 'Kotlin'],
                    ['config', 'Gradle & CI'],
                    ['resources', 'Res'],
                  ] as const
                ).map(([key, label]) => (
                  <button
                    key={key}
                    type="button"
                    onClick={() => setFilter(key)}
                    className={`flex-1 px-2 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                      filter === key
                        ? 'bg-white text-slate-900 shadow-sm'
                        : 'text-slate-600 hover:text-slate-900'
                    }`}
                  >
                    {label}
                  </button>
                ))}
              </div>
            </div>

            <div className="flex-1 overflow-y-auto max-h-[300px] lg:max-h-[600px] divide-y divide-slate-100">
              {filteredFiles.length === 0 ? (
                <div className="p-6 text-center space-y-2">
                  <p className="text-xs text-slate-500">No files match &ldquo;{search}&rdquo;.</p>
                  <button
                    type="button"
                    onClick={() => {
                      setSearch('');
                      setFilter('all');
                    }}
                    className="text-xs font-medium text-teal-700 hover:underline cursor-pointer"
                  >
                    Reset filters
                  </button>
                </div>
              ) : (
                filteredFiles.map((file) => {
                  const isSelected = activeFile?.path === file.path;
                  const fileName = file.path.split('/').pop() ?? file.path;
                  return (
                    <button
                      key={file.path}
                      type="button"
                      onClick={() => setSelectedPath(file.path)}
                      className={`w-full text-left px-3.5 py-2.5 transition-colors flex items-start gap-2.5 cursor-pointer ${
                        isSelected
                          ? 'bg-teal-50/70 text-teal-950'
                          : 'hover:bg-slate-50 text-slate-700'
                      }`}
                    >
                      <FileCode2
                        className={`w-4 h-4 mt-0.5 shrink-0 ${
                          isSelected ? 'text-teal-700' : 'text-slate-400'
                        }`}
                      />
                      <div className="min-w-0 flex-1">
                        <div className="text-xs font-semibold truncate">{fileName}</div>
                        <div className="text-[11px] text-slate-500 font-mono truncate">
                          {file.path}
                        </div>
                      </div>
                    </button>
                  );
                })
              )}
            </div>
          </aside>

          {/* Code Viewer */}
          <div className="flex flex-col min-w-0">
            {activeFile ? (
              <>
                <div className="px-4 py-3 border-b border-slate-200 flex items-center justify-between gap-4 bg-slate-50/50">
                  <div className="min-w-0">
                    <div className="flex items-center gap-2 text-xs font-mono font-medium text-slate-900 truncate">
                      <FolderGit2 className="w-4 h-4 text-teal-700 shrink-0" />
                      <span className="truncate">{activeFile.path}</span>
                    </div>
                    <div className="text-[11px] text-slate-500 mt-0.5 tabular-nums">
                      {activeFile.layer} · {activeFile.content.split('\n').length} lines
                    </div>
                  </div>

                  <button
                    type="button"
                    onClick={handleCopy}
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-slate-700 bg-white border border-slate-200 rounded-lg hover:bg-slate-50 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
                  >
                    {copied ? (
                      <>
                        <Check className="w-3.5 h-3.5 text-teal-700" />
                        <span>Copied</span>
                      </>
                    ) : (
                      <>
                        <Copy className="w-3.5 h-3.5" />
                        <span>Copy File</span>
                      </>
                    )}
                  </button>
                </div>

                <pre className="flex-1 p-4 lg:p-5 overflow-auto text-xs leading-relaxed font-mono text-slate-800 bg-white max-h-[600px] tabular-nums">
                  <code>{activeFile.content}</code>
                </pre>
              </>
            ) : (
              <div className="flex-1 flex items-center justify-center p-8 text-sm text-slate-500">
                Select a file from the project tree to inspect its source code.
              </div>
            )}
          </div>
        </section>
      </main>
    </div>
  );
}
