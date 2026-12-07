/**
 * Windows Unicode paths: the Windows `java` launcher decodes its command line
 * with the ANSI code page, so Vietnamese file names would reach the JVM as
 * '?'. Non-ASCII arguments must instead travel in a UTF-8 JSON file named by
 * OPENDATALOADER_PDF_ARGS_FILE, with nothing on the command line.
 */

import { describe, it, expect, afterEach, vi } from 'vitest';
import { EventEmitter } from 'events';
import * as realFs from 'fs';

vi.mock('child_process', () => ({ spawn: vi.fn() }));
vi.mock('fs', async (importOriginal) => {
  const actual = await importOriginal<typeof import('fs')>();
  return { ...actual, existsSync: vi.fn().mockReturnValue(true) };
});

import { spawn } from 'child_process';
import { convert, _needsArgsFile } from '../src/index';

class FakeProcess extends EventEmitter {
  stdout = new EventEmitter();
  stderr = new EventEmitter();
}

const originalPlatform = process.platform;
function setPlatform(value: string) {
  Object.defineProperty(process, 'platform', { value, configurable: true });
}

describe('_needsArgsFile', () => {
  it('is needed only on Windows with a non-ASCII argument', () => {
    expect(_needsArgsFile(['Báo cáo.pdf'], 'win32')).toBe(true);
    expect(_needsArgsFile(['report.pdf', '-o', 'out'], 'win32')).toBe(false);
    expect(_needsArgsFile(['Báo cáo.pdf'], 'linux')).toBe(false);
    expect(_needsArgsFile(['Báo cáo.pdf'], 'darwin')).toBe(false);
  });
});

describe('executeJar on Windows', () => {
  afterEach(() => {
    setPlatform(originalPlatform);
    vi.clearAllMocks();
  });

  it('passes Vietnamese arguments through a UTF-8 file and removes it afterwards', async () => {
    setPlatform('win32');
    const proc = new FakeProcess();
    const spawnMock = spawn as unknown as ReturnType<typeof vi.fn>;
    let fileArgs: unknown;
    let argsFile = '';
    spawnMock.mockImplementation((_cmd: string, cmdArgs: string[], opts: { env: Record<string, string> }) => {
      argsFile = opts.env.OPENDATALOADER_PDF_ARGS_FILE;
      fileArgs = JSON.parse(realFs.readFileSync(argsFile, 'utf8'));
      expect(cmdArgs[cmdArgs.length - 1]).toMatch(/\.jar$/);
      expect(cmdArgs).toContain('-Dstdout.encoding=UTF-8');
      return proc;
    });

    const result = convert('Báo cáo tài chính.pdf', { outputDir: 'C:\\Kết quả' });
    await new Promise<void>((r) => setImmediate(r));
    proc.emit('close', 0);
    await result;

    expect(fileArgs).toEqual(expect.arrayContaining(['Báo cáo tài chính.pdf', 'C:\\Kết quả']));
    // existsSync is mocked; statSync is real
    expect(() => realFs.statSync(argsFile)).toThrow();
  });

  it('keeps ASCII arguments on the command line', async () => {
    setPlatform('win32');
    const proc = new FakeProcess();
    const spawnMock = spawn as unknown as ReturnType<typeof vi.fn>;
    spawnMock.mockReturnValue(proc);

    const result = convert('report.pdf');
    await new Promise<void>((r) => setImmediate(r));
    proc.emit('close', 0);
    await result;

    const cmdArgs = spawnMock.mock.calls[0][1] as string[];
    expect(cmdArgs).toContain('report.pdf');
  });
});
