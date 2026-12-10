/**
 * OPENDATALOADER_PDF_NATIVE names a native executable of the CLI (from a
 * GitHub release archive). When set, it must run instead of `java -jar`, with
 * the conversion arguments and nothing else.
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
import * as fs from 'fs';
import { convert, _nativeExecutable } from '../src/index';

class FakeProcess extends EventEmitter {
  stdout = new EventEmitter();
  stderr = new EventEmitter();
}

const NATIVE = '/opt/opendataloader-pdf/opendataloader-pdf';
const originalPlatform = process.platform;
function setPlatform(value: string) {
  Object.defineProperty(process, 'platform', { value, configurable: true });
}

async function runConvert(input: string, outputDir?: string) {
  const proc = new FakeProcess();
  const spawnMock = spawn as unknown as ReturnType<typeof vi.fn>;
  const calls: { command: string; args: string[]; env?: Record<string, string>; fileArgs?: unknown }[] = [];
  spawnMock.mockImplementation(
    (command: string, args: string[], opts?: { env: Record<string, string> }) => {
      const argsFile = opts?.env?.OPENDATALOADER_PDF_ARGS_FILE;
      calls.push({
        command,
        args,
        env: opts?.env,
        fileArgs: argsFile ? JSON.parse(realFs.readFileSync(argsFile, 'utf8')) : undefined,
      });
      return proc;
    },
  );
  const result = convert(input, outputDir ? { outputDir } : {});
  await new Promise<void>((r) => setImmediate(r));
  proc.emit('close', 0);
  await result;
  return calls[0];
}

describe('native executable', () => {
  afterEach(() => {
    delete process.env.OPENDATALOADER_PDF_NATIVE;
    setPlatform(originalPlatform);
    vi.clearAllMocks();
  });

  it('runs instead of java, with only the conversion arguments', async () => {
    setPlatform('linux');
    process.env.OPENDATALOADER_PDF_NATIVE = NATIVE;

    const call = await runConvert('report.pdf');

    expect(call.command).toBe(NATIVE);
    expect(call.args).toContain('report.pdf');
    expect(call.args.some((arg) => arg.startsWith('-D') || arg === '-jar')).toBe(false);
    // built with UTF-8 file-name encoding, so no C.UTF-8 override
    expect(call.env).toBeUndefined();
  });

  it('gets Vietnamese arguments through the UTF-8 file on Windows', async () => {
    setPlatform('win32');
    process.env.OPENDATALOADER_PDF_NATIVE = NATIVE;

    const call = await runConvert('Báo cáo tài chính.pdf', 'C:\\Kết quả');

    expect(call.command).toBe(NATIVE);
    expect(call.args).toEqual([]);
    expect(call.fileArgs).toEqual(expect.arrayContaining(['Báo cáo tài chính.pdf', 'C:\\Kết quả']));
  });

  it('is not used when the variable is unset', async () => {
    const call = await runConvert('report.pdf');
    expect(call.command).toBe('java');
  });

  it('reports a path that does not exist', () => {
    (fs.existsSync as unknown as ReturnType<typeof vi.fn>).mockReturnValueOnce(false);
    expect(() => _nativeExecutable({ OPENDATALOADER_PDF_NATIVE: '/nowhere/opendataloader-pdf' })).toThrow(
      /OPENDATALOADER_PDF_NATIVE/,
    );
    expect(_nativeExecutable({})).toBeUndefined();
  });
});
