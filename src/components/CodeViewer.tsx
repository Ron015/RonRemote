import {Check, Copy, Download} from 'lucide-react';
import {useState} from 'react';

interface CodeViewerProps {
  filename: string;
  path: string;
  content: string;
  maxHeightClass?: string;
}

export function CodeViewer({
  filename,
  path,
  content,
  maxHeightClass = 'max-h-[680px]',
}: CodeViewerProps) {
  const [copied, setCopied] = useState(false);
  const lines = content.split('\n');

  const handleCopy = async () => {
    try {
      await navigator.clipboard.writeText(content);
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    } catch {
      // Fallback silent
    }
  };

  const handleDownloadFile = () => {
    const blob = new Blob([content], {type: 'text/plain;charset=utf-8'});
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  };

  return (
    <div className="flex flex-col border border-[#232E4D] bg-[#0B1020] rounded-lg overflow-hidden">
      <div className="flex items-center justify-between gap-4 px-4 py-2.5 bg-[#101627] border-b border-[#232E4D]">
        <div className="min-w-0">
          <p className="text-xs font-mono text-[#E6ECF8] truncate">{path}</p>
          <p className="text-[11px] text-[#8595B5] mt-0.5 tabular-nums">
            {lines.length} lines · {new Blob([content]).size.toLocaleString()} bytes
          </p>
        </div>
        <div className="flex items-center gap-2 shrink-0">
          <button
            type="button"
            onClick={handleCopy}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-[#E6ECF8] bg-[#172038] hover:bg-[#1E2A4A] border border-[#2A375D] rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            {copied ? <Check className="w-3.5 h-3.5 text-[#22C55E]" /> : <Copy className="w-3.5 h-3.5" />}
            {copied ? 'Copied' : 'Copy'}
          </button>
          <button
            type="button"
            onClick={handleDownloadFile}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-[#E6ECF8] bg-[#172038] hover:bg-[#1E2A4A] border border-[#2A375D] rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <Download className="w-3.5 h-3.5" />
            Save File
          </button>
        </div>
      </div>

      <div className={`overflow-auto ${maxHeightClass} p-4 text-[12.5px] leading-[1.6] font-mono`}>
        <table className="w-full border-collapse">
          <tbody>
            {lines.map((line, idx) => (
              <tr key={idx} className="hover:bg-[#131B30]/70">
                <td className="select-none pr-4 text-right text-[#4E5F84] align-top w-10 tabular-nums">
                  {idx + 1}
                </td>
                <td className="whitespace-pre text-[#D6E0F5] align-top">
                  {line || ' '}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
