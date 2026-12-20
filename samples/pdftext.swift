// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

// Writes the text of all PDFs below a folder to stdout, for measure: for
// each file a state (0 text, 1 no text, 2 locked, 3 unreadable), its size
// and the pages. Nothing goes to the disk, and no file name goes anywhere.
import Foundation
import PDFKit

setvbuf(stdout, nil, _IOFBF, 1 << 20)
let root = URL(fileURLWithPath: CommandLine.arguments[1])
let keys: [URLResourceKey] = [.isRegularFileKey, .fileSizeKey]
var files: [(URL, Int)] = []
var options: FileManager.DirectoryEnumerationOptions = [.skipsHiddenFiles, .skipsPackageDescendants]
// A second argument "flat": without the subfolders.
if CommandLine.arguments.dropFirst(2).first == "flat" { options.insert(.skipsSubdirectoryDescendants) }
let walk = FileManager.default.enumerator(at: root, includingPropertiesForKeys: keys, options: options)!
for case let url as URL in walk {
    if ["#recycle", "@eaDir"].contains(url.lastPathComponent) { walk.skipDescendants(); continue }
    guard url.pathExtension.lowercased() == "pdf", let v = try? url.resourceValues(forKeys: Set(keys)), v.isRegularFile == true else { continue }
    files.append((url, v.fileSize ?? 0))
}
FileHandle.standardError.write("\(files.count) PDFs\n".data(using: .utf8)!)

func int(_ n: Int) -> Data { withUnsafeBytes(of: Int32(clamping: n).bigEndian) { Data($0) } }
let lock = NSLock()
var done = 0
let queue = OperationQueue()
queue.maxConcurrentOperationCount = 6
for (url, size) in files {
    queue.addOperation {
        autoreleasepool {
            var out = Data()
            var pages: [Data] = []
            var state = 3
            if size > 0, size < 500_000_000, let data = try? Data(contentsOf: url), let pdf = PDFDocument(data: data) {
                if pdf.isLocked { state = 2 } else {
                    for i in 0..<min(pdf.pageCount, 2000) {
                        autoreleasepool { pages.append((pdf.page(at: i)?.string ?? "").data(using: .utf8) ?? Data()) }
                    }
                    state = pages.allSatisfy { $0.count < 3 } ? 1 : 0
                }
            }
            out += int(state); out += int(size); out += int(pages.count)
            for page in pages { out += int(page.count); out += page }
            lock.lock()
            out.withUnsafeBytes { _ = fwrite($0.baseAddress, 1, out.count, stdout) }
            done += 1
            if done % 500 == 0 { FileHandle.standardError.write("\(done) read\n".data(using: .utf8)!) }
            lock.unlock()
        }
    }
}
queue.waitUntilAllOperationsAreFinished()
fflush(stdout)
